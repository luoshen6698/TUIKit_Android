package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import com.google.gson.Gson
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class XingDunForwardPeerStateTest {
    private fun state(id: String, value: String = "active") = JsonObject().apply {
        addProperty("peer_user_id", id)
        addProperty("state", value)
    }

    @Test fun reasonsCannotGrantAccessOrInventDeactivation() = runBlocking {
        for (reason in listOf("self_blocked", "recipient_rejected", "deactivated", "unknown")) {
            for (status in listOf("unavailable", "active")) {
                val result = XingDunForwardPeerState.single("QA", true) {
                    state("QA", status).apply { addProperty("reason", reason); addProperty("send_window_ms", 4000) }
                }
                assertEquals(if (status == "unavailable" && reason in listOf("self_blocked", "recipient_rejected"))
                    reason else "unavailable", result.state)
                assertNull(result.windowMillis)
            }
        }
    }

    @Test fun onlyAnExplicitActiveIntegerWindowIsReusable() = runBlocking {
        for (request in listOf(true, false)) {
            for (status in listOf("active", "deactivated", "unavailable")) {
                val answer = XingDunForwardPeerState.single("QA", request) { body ->
                    assertEquals(if (request) mapOf("peer_user_id" to "QA", "send_window" to 1, "revoke_version" to 1)
                        else mapOf("peer_user_id" to "QA"), body)
                    state("QA", status).apply { addProperty("send_window_ms", 5000) }
                }
                assertEquals(status, answer.state)
                assertEquals(if (request && status == "active") 5000L else null, answer.windowMillis)
            }
        }
        assertNull(XingDunForwardPeerState.single("QA", true) { state("QA") }.windowMillis)
        for (raw in listOf("0", "-1", "1.0", "1e3", "5001", "99999999999999999999", "null", "true", "\"1\"", "[1]")) {
            assertTrue(runCatching {
                XingDunForwardPeerState.single("QA", true) {
                    state("QA").apply { add("send_window_ms", com.google.gson.JsonParser.parseString(raw)) }
                }
            }.isFailure)
        }
        assertTrue(runCatching { XingDunForwardPeerState.single("QA", true) { state("other") } }.isFailure)
    }

    @Test fun longerWindowsRequireBothExactCredentialsAndNeverPrintTheKey() = runBlocking {
        val id = "a7".repeat(16)
        val key = "b9".repeat(32)
        suspend fun read(duration: Int, grant: String = id, secret: String = key) =
            XingDunForwardPeerState.single("QA", true) {
                state("QA").apply {
                    addProperty("send_window_ms", duration)
                    addProperty("send_grant_id", grant)
                    addProperty("send_grant_key", secret)
                }
            }
        for (duration in listOf(5001, 60_000)) {
            val result = read(duration)
            assertEquals(duration.toLong(), result.windowMillis)
            assertEquals(id, result.proof?.id)
            assertEquals(key, result.proof?.key)
            assertFalse(result.toString().contains(key))
        }
        assertTrue(runCatching { read(60_001) }.isFailure)
        for (invalid in listOf("", id.uppercase(), id.drop(1), "g".repeat(32))) {
            assertTrue(runCatching { read(60_000, invalid) }.isFailure)
        }
        for (invalid in listOf("", key.uppercase(), key.drop(1), "z".repeat(64))) {
            assertTrue(runCatching { read(60_000, secret = invalid) }.isFailure)
        }
    }

    @Test fun onlyStrictRevocationsAreActionableAndNeverVisibleInHistory() {
        val id = "ab".repeat(16)
        val control = """{"xd_type":"config_refresh","xd_version":1,"trace_id":"6b2c0d5f-af81-4d8b-b159-f231cfe66102","payload":{"scope":"c2c_revoke","grant_id":"$id"}}"""
        assertEquals(id, XingDunForwardPeerState.revokedId(control))
        val parsed = requireNotNull(XingDunCustomMessageParser.parse(control))
        assertTrue(parsed.isControl)
        assertTrue(XingDunConversationPreviewPolicy.shouldSkipInConversationList(parsed))
        for (bad in listOf(control.replace("c2c_revoke", "group"), control.replace(id, id.uppercase()),
            control.replace("config_refresh", "auto_delete_config"), control.replace("version\":1", "version\":2"),
            control.replace("grant_id", "grant_key"), control.take(42))) {
            assertNull(XingDunForwardPeerState.revokedId(bad))
        }
    }

    @Test fun oneExplicitSelectionOneReadAndNoReusableGrant() = runBlocking {
        val targets = (1..32).map { "QA$it" }
        var calls = 0
        val read: suspend (Map<String, Any>) -> JsonObject = { body ->
            calls++
            assertEquals(mapOf("peer_user_ids" to targets), body)
            JsonObject().apply {
                add("results", Gson().toJsonTree(targets.map {
                    if (it == "QA32" && calls == 2) null else state(it)
                }))
            }
        }
        assertEquals("active", XingDunForwardPeerState.check(targets, read))
        assertEquals("unavailable", XingDunForwardPeerState.check(targets, read))
        assertEquals(2, calls)
    }

    @Test fun invalidResponseAndBlockedAccountDoNotFallback() = runBlocking {
        val ids = listOf("a", "b")
        for (result in listOf(listOf(state("a")), listOf(state("b"), state("a")), listOf(state("a"), state("a")))) {
            var calls = 0
            val failed = runCatching {
                XingDunForwardPeerState.check(ids) {
                    calls++
                    JsonObject().apply { add("results", Gson().toJsonTree(result)) }
                }
            }
            assertTrue(failed.isFailure)
            assertEquals(1, calls)
        }
        assertEquals("deactivated", XingDunForwardPeerState.check(ids) {
            JsonObject().apply { add("results", Gson().toJsonTree(listOf(state("a"), state("b","deactivated")))) }
        })
    }

    @Test fun onlyLegacyMissingSinglePeerErrorAllowsSingleTargetFallback() = runBlocking {
        for (message in listOf("单聊目标无效", "无法确认单聊账号状态")) {
            var calls = 0
            val result = runCatching {
                XingDunForwardPeerState.check(listOf("a", "b")) {
                    calls++
                    val id = it["peer_user_id"] as? String ?: throw XingDunApiException(400, 200, message)
                    state(id, if (id == "b") "unavailable" else "active")
                }
            }
            assertEquals(if (message == "单聊目标无效") 3 else 1, calls)
            assertNotEquals("active", result.getOrNull())
        }
    }
}
