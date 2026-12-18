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

    @Test fun onlyAnExplicitActiveIntegerWindowIsReusable() = runBlocking {
        for (request in listOf(true, false)) {
            for (status in listOf("active", "deactivated", "unavailable")) {
                val answer = XingDunForwardPeerState.single("QA", request) { body ->
                    assertEquals(if (request) mapOf("peer_user_id" to "QA", "send_window" to 1)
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
