package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunVerificationEvents
import io.trtc.tuikit.chat.demo.xingdun.features.directoryLocalIDs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class XingDunClientLoadTest {
    private val raw = """{"v":1,"r":1766000000001,"m":0,"i":2,"a":2,"p":2,"h":1,"d":2,"c":2,"n":1,"q":3,"f":2,"u":2,"b":1}"""
    private fun parsed(json: String, muted: Boolean = false, role: String = "member") =
        XingDunGroupPolicy.parse(json.toByteArray(), "team", role, muted)

    @Test fun ordinaryAndAdvancedMuteAreNeverInterchangeable() {
        val open = requireNotNull(parsed(raw))
        assertEquals(3, open.detail.groupReceiptVisibility)
        assertTrue(open.detail.canSendMessages)
        val standard = raw.replace("\"m\":0", "\"m\":1")
        assertFalse(requireNotNull(parsed(standard, true)).detail.canSendMessages)
        assertTrue(requireNotNull(parsed(standard, true, "administrator")).detail.canSendMessages)
        val advanced = raw.replace("\"m\":0", "\"m\":2")
        for (role in listOf("owner", "administrator", "member")) {
            val parsed = requireNotNull(parsed(advanced, true, role))
            assertFalse(parsed.detail.canSendMessages)
            assertFalse(parsed.detail.currentUserIsAssignedCs)
        }
    }

    @Test fun malformedPartialOrInconsistentPoliciesRequireCalibration() {
        assertNull(parsed(raw, true))
        assertNull(parsed(raw, role = "unknown"))
        assertNull(XingDunGroupPolicy.parse(null, "team", "member", false))
        val malformed = listOf(
            raw.replace("\"v\":1", "\"v\":2"), raw.replace("\"i\":2", "\"i\":3"),
            raw.replace("\"i\":2", "\"i\":0"), raw.replace("\"m\":0", "\"m\":1"),
            raw.replace("\"i\":2,", ""), raw.replace("\"q\":3", "\"q\":4"),
            raw.replace("\"m\":0", "\"m\":1,\"m\":0"), raw.replace("1766000000001", "0"),
            raw.replace("\"m\":0", "\"m\":\"0\""), raw.replace("1766000000001", "9007199254740992"),
            raw + "{}", raw.replace("{", "{\"extra\":0,")
        )
        for (payload in malformed) assertNull(payload, parsed(payload))
    }

    @Test fun blacklistRemovalNeverAssumesFriendship() {
        val data = JsonObject()
        assertNull(blacklistRelationship(data, false))
        data.addProperty("relationship_status", "none")
        assertEquals("none", blacklistRelationship(data, false))
        assertNull(blacklistRelationship(data, true))
        data.addProperty("relationship_status", "friend")
        assertEquals("friend", blacklistRelationship(data, false))
        data.addProperty("relationship_status", "blocked")
        assertEquals("blocked", blacklistRelationship(data, true))
        assertNull(blacklistRelationship(data, false))
    }

    @Test fun directoryBatchIsCanonicalTenantBoundAndLimited() {
        val users = listOf("xd_other_1", "xd_xyf01_01", "10", "xd_xyf01_-1", "xd_xyf01_0")
        assertTrue(directoryLocalIDs("xyf01", users).isEmpty())
        val rows = (1..150).map { "xd_xyf01_" + it }
        assertEquals(100, directoryLocalIDs("XYF01", users + rows + rows).size)
        assertEquals(1, directoryLocalIDs("xyf01", listOf(rows.first(), rows.first())).size)
    }

    @Test fun invitationOnlyMatchesBothPiecesOfTheNotice() {
        assertFalse(XingDunVerificationEvents.isInvitation("邀请你加入群聊“QA”"))
        assertTrue(XingDunVerificationEvents.isInvitation("A邀请你加入群聊“QA”，前往“群通知”确认或拒绝。"))
        assertTrue(XingDunVerificationEvents.isInvitation("A invited you to join “QA”. See Group notifications to accept or decline."))
    }

    @Test fun sharedReadsOnlyMergeConcurrentIdenticalRequests() = runBlocking {
        val reads = XingDunRequestCoalescer<String, Int>()
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val tasks = List(20) { id ->
            async { reads.run(if (id == 0) "sessionB" else "sessionA") {
                val value = ++calls
                gate.await()
                value
            } }
        }
        yield()
        gate.complete(Unit)
        assertEquals(2, tasks.awaitAll().distinct().size)
        assertEquals(2, calls)
        assertTrue(runCatching { reads.run("sessionA") { error("failed") } }.isFailure)
        assertEquals(3, reads.run("sessionA") { ++calls })
    }
}
