package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonParser
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunChatPolicy.Recall
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupDetail
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class XingDunChatPolicyTest {
    private fun json(raw: String) = JsonParser.parseString(raw).asJsonObject

    @Test fun recallWindowUsesStrictSecondsWithOldTenantFallback() {
        assertEquals(120, XingDunChatPolicy.recallWindow(null))
        for (invalid in listOf("0", "21601", "-1", "2.5", "false", "null", "[]", "\"500\"")) {
            assertEquals(120, XingDunChatPolicy.recallWindow(json("""{"recall_window_seconds":$invalid}""")))
        }
        for (seconds in listOf(1, 119, 120, 121, 21600)) {
            assertEquals(seconds, XingDunChatPolicy.recallWindow(json("""{"recall_window_seconds":$seconds}""")))
        }
    }

    @Test fun routesOnlyConfirmedLateRecallsToOwnEndpoint() {
        val p = XingDunChatPolicy
        assertEquals(Recall.SDK, p.route(100, 220, 21600))
        assertEquals(Recall.SERVER, p.route(100, 221, 21600))
        assertEquals(Recall.SERVER, p.route(100, 21700, 21600))
        assertEquals(Recall.EXPIRED, p.route(100, 21701, 21600))
        assertEquals(Recall.EXPIRED, p.route(100, 221, 120))
        assertEquals(Recall.EXPIRED, p.route(100, 102, 1))
        assertEquals(mapOf("message_server_id" to "m", "group_id" to "g", "peer_id" to ""), p.recallBody("group_g", "m"))
        assertEquals(mapOf("message_server_id" to "m", "group_id" to "", "peer_id" to "p"), p.recallBody("c2c_p", "m"))
        assertTrue(runCatching { p.recallBody("group_", "m") }.isFailure)
        assertFalse(p.recalled(json("""{"recalled":"true"}""")))
        assertTrue(p.recalled(json("""{"recalled":true}""")))
    }

    @Test fun invalidOrUnavailableCountsAreNeverRenderedAsZero() {
        assertNull(XingDunChatPolicy.onlineCount(null))
        assertNull(XingDunChatPolicy.onlineCount(json("{}")))
        for (invalid in listOf("-1", "null", "{}", "1.5", "\"1\"")) {
            assertNull(XingDunChatPolicy.onlineCount(json("""{"online_count":$invalid}""")))
        }
        assertEquals(0, XingDunChatPolicy.onlineCount(json("""{"online_count":0}""")))
        assertEquals(19, XingDunChatPolicy.onlineCount(json("""{"online_count":19}""")))
    }

    @Test fun groupCountUsesOnlyAuthorizedUniqueMembersAndOnlineProfiles() = runBlocking {
        val members = (0..212).map { "u$it" } + "u0"
        val data = json("""{"source":"sdk","member_user_ids":${com.google.gson.Gson().toJson(members)}}""")
        val lookedUp = mutableListOf<String>()
        val batchSizes = mutableListOf<Int>()
        val count = XingDunGroupOnlineCount.resolve(data, "u0", { true }, status = { batch ->
            batchSizes.add(batch.size)
            batch.associateWith { it != "u1" }
        }, visible = { batch ->
            lookedUp.addAll(batch)
            batch.associateWith { it != "u0" }
        })
        assertEquals(211, count)
        assertEquals(listOf(100, 100, 13), batchSizes)
        assertEquals(members.distinct().filter { it != "u1" }, lookedUp)
    }

    @Test fun groupCountRejectsMissingUnknownAndStaleData() = runBlocking {
        val policy = XingDunGroupOnlineCount
        val group = json("""{"source":"sdk","member_user_ids":["me","u"],"online_count":7}""")
        val legacy = json("""{"online_count":12}""")
        assertEquals(12, policy.resolve(legacy, "me", { true }))
        assertNull(policy.resolve(legacy, "me", { false }))
        assertNull(policy.resolve(group, "other", { true }))
        assertNull(policy.resolve(group, "me", { true }, status = { null }))
        assertNull(policy.resolve(group, "me", { true }, status = { mapOf("me" to true) }))
        assertNull(policy.resolve(group, "me", { true }, status = { it.associateWith { null } }))
        assertNull(policy.resolve(group, "me", { true }, status = { it.associateWith { true } },
            visible = { mapOf("me" to true, "u" to null) }))
        assertEquals(0, policy.resolve(group, "me", { true }, status = { it.associateWith { false } },
            visible = { error("no users online") }))
        var current = true
        assertNull(policy.resolve(group, "me", { current }, status = { it.associateWith { true } },
            visible = { current = false; it.associateWith { true } }))
        assertNull(policy.resolve(json("""{"source":"sdk","member_user_ids":["me",null]}"""), "me", { true }))
    }

    @Test fun roleAndIndependentMemberCardChatAndAtAllModes() {
        val policy = XingDunGroupMemberPolicy
        val assigned = XingDunGroupDetail(currentUserRole = "member", currentUserIsAssignedCs = true,
            viewMemberCardMode = 2, memberPrivateChat = 2)
        assertFalse(policy.canStartChatFromCard(assigned))
        assertTrue(policy.canStartChatFromCard(assigned.copy(memberPrivateChat = 1)))
        assertFalse(policy.canStartChatFromCard(assigned.copy(currentUserRole = "owner", memberPrivateChat = null)))
        for (role in listOf("owner", "administrator", "member", "unknown")) {
            for (card in listOf(1, 2)) for (chat in listOf(1, 2)) {
                val detail = XingDunGroupDetail(currentUserRole = role, memberPrivateChat = chat,
                    viewMemberCardMode = card, atAllMode = chat)
                val manager = role == "owner" || role == "administrator"
                val view = manager || (role == "member" && card == 1)
                assertEquals(view, policy.canViewCard(detail, XingDunGroupMember(userId = "peer"), "me"))
                assertEquals(manager || (view && chat == 1), policy.canStartChatFromCard(detail))
                assertEquals(manager || (role == "member" && chat == 1), detail.canMentionAll)
            }
        }
    }

    @Test fun exactIdsIntersectCurrentFriendsAndNeverExposePhoneOrUnrelatedIds() {
        val search = XingDunExactFriendSearch
        assertTrue(search.accepts("+8613800000000"))
        assertTrue(search.accepts("abc123"))
        assertFalse(search.accepts("chat text with spaces"))
        assertFalse(search.accepts("聊天内容"))
        val ids = search.ids(json("""{"tim_user_ids":["peer","","stranger","peer",123,{},false]}"""))
        assertEquals(setOf("peer", "stranger"), ids)
        val peer = ContactInfo(userID = "peer", nickname = "name", friendRemark = "alias", isFriend = true)
        val results = search.matching(listOf(peer, peer, ContactInfo(userID = "other")), ids)
        assertEquals("peer", results.single().userID)
        assertEquals("name", results.single().userInfo?.nickname)
        assertEquals("alias", results.single().friendRemark)
    }
}
