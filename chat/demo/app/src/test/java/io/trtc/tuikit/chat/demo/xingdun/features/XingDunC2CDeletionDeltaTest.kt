package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageQuoteInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class XingDunC2CDeletionDeltaTest {
    private val first = XingDunMessageDisplayScope("tenant:app:one", 1, "one")
    private var current = first
    private var time = 10L
    private val calls = mutableListOf<String>()
    private val deleted = mutableMapOf<String, Set<String>>()
    private fun page(cursor: String, more: Boolean = false, ids: String = ""): JsonObject {
        val rows = if (ids.isEmpty()) "" else """{"peer_user_id":"bob","message_ids":[$ids]}"""
        return JsonParser.parseString("""{"cursor":"$cursor","has_more":$more,"items":[$rows]}""").asJsonObject
    }
    private fun create(read: suspend (String) -> JsonObject) = XingDunC2CDeletionDelta(
        { current },
        { _, cursor -> calls.add(cursor); read(cursor) },
        { account, changes ->
            assertEquals(current, account)
            changes.forEach { (peer, ids) -> deleted[peer] = deleted[peer].orEmpty() + ids }
        }, { time },
    )

    @Test fun coldPagesThenOrdinaryReadsAreLocalUntilFiveMinutes() = runBlocking {
        val delta = create { cursor ->
            when (cursor) {
                "" -> page("a", true, "\"M1\",\"M2\"")
                "a" -> page("b", false, "\"M2\",\"M3\"")
                else -> page("b")
            }
        }
        repeat(200) { assertTrue(delta.sync(first)) }
        assertEquals(listOf("", "a"), calls)
        assertEquals(setOf("M1", "M2", "M3"), deleted["bob"])
        time += 299_999
        assertTrue(delta.ready(first))
        time++
        assertFalse(delta.ready(first))
        assertTrue(delta.sync(first))
        assertEquals(listOf("", "a", "b"), calls)
        assertEquals(3, deleted["bob"]?.size)
    }

    @Test fun reconnectBurstAndEventsDuringAReadAreCoalescedWithoutLosingTheLastChange() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val delta = create { cursor ->
            if (cursor.isEmpty()) {
                started.complete(Unit)
                finish.await()
                page("v1")
            } else page("v2", ids = "\"late\"")
        }
        val reconnects = List(20) { async { delta.sync(first, force = true) } }
        started.await()
        val hints = List(15) { async(start = CoroutineStart.UNDISPATCHED) { delta.sync(first, event = true) } }
        finish.complete(Unit)
        assertTrue((reconnects + hints).awaitAll().all { it })
        assertEquals(listOf("", "v1"), calls)
        assertEquals(setOf("late"), deleted["bob"])
    }

    @Test fun accountOrSessionChangeNeverPublishesOldPageOrCursor() = runBlocking {
        val delta = create {
            if (calls.size == 1) current = first.copy(generation = 2)
            page("b", ids = "\"old\"")
        }
        assertTrue(runCatching { delta.sync(first) }.isFailure)
        assertTrue(deleted.isEmpty())
        assertFalse(delta.ready(current))
        assertTrue(delta.sync(current))
        current = first.copy(account = "tenant2:app2:one", generation = 2)
        assertFalse(delta.ready(current))
        assertTrue(delta.sync(current))
        assertEquals(listOf("", "", ""), calls)
    }

    @Test fun malformedPageLoopNeverCompletesAndRetryKeepsTheLastGoodCursor() = runBlocking {
        val delta = create {
            when (calls.size) {
                1 -> page("v1", ids = "\"kept\"")
                2, 3 -> page("v2", true, "\"deleted\"")
                else -> page("v3")
            }
        }
        assertTrue(delta.sync(first))
        assertFalse(delta.sync(first, event = true))
        assertFalse(delta.ready(first))
        assertEquals(setOf("kept", "deleted"), deleted["bob"])
        time += 15_001
        assertTrue(delta.sync(first))
        assertEquals(listOf("", "v1", "v2", "v1"), calls)
    }

    @Test fun invalidPayloadAndFailedPersistenceNeverGrantVisibility() = runBlocking {
        val wrong = page("v1", ids = "\"M1\"").apply {
            getAsJsonArray("items")[0].asJsonObject.addProperty("peer_user_id", first.selfUserID)
        }
        for (response in listOf(wrong, page(""), page("x", true), page("x", ids = "1"),
            page("x", ids = (1..101).joinToString(",") { "\"M$it\"" }),
            page("v").apply { addProperty("has_more", "false") })) {
            val delta = create { response }
            assertFalse(delta.sync(first))
            assertFalse(delta.ready(first))
            assertTrue(deleted.isEmpty())
        }
        val delta = XingDunC2CDeletionDelta({ current },
            { _, cursor -> assertEquals("", cursor); page("v1", ids = "\"M1\"") },
            { _, _ -> error("disk full") }, { time })
        repeat(2) {
            assertFalse(delta.sync(first))
            assertFalse(delta.ready(first))
            time += 16_000
        }
    }

    @Test fun missingRouteUsesLegacyUntilReprobeAndNeverMarksAsVerified() = runBlocking {
        val delta = create {
            if (calls.size == 1) throw XingDunApiException(null, 404, "version")
            page("now-ready")
        }
        repeat(10) { assertFalse(delta.sync(first, force = true)) }
        assertTrue(delta.unsupported(first))
        assertFalse(delta.ready(first))
        assertEquals(1, calls.size)
        time += 300_000
        assertTrue(delta.sync(first))
        assertFalse(delta.unsupported(first))
        assertEquals(listOf("", ""), calls)
    }

    @Test fun pageRetentionHasNoSmallSetCutoffAndColdBootAlwaysRestartsAtEmptyCursor() = runBlocking {
        fun process() = create { cursor ->
            val index = cursor.toIntOrNull() ?: 0
            page((index + 1).toString(), index < 59,
                (1..100).joinToString(",") { "\"id${index * 100 + it}\"" })
        }
        repeat(2) {
            val delta = process()
            assertFalse(delta.ready(first))
            assertTrue(delta.sync(first))
            repeat(100) { assertTrue(delta.sync(first)) }
            assertEquals(6_000, deleted["bob"]?.size)
        }
        assertEquals(120, calls.size)
        assertEquals("", calls[60])
    }

    @Test fun verifiedAccountPageReleasesOnlyEarlierDirectHolds() {
        val visibility = XingDunGroupDeletionVisibilityState { time }
        val alice = first.groupKey("c2c_alice")
        val other = first.copy(generation = 2).groupKey("c2c_alice")
        val group = first.groupKey("group_1")
        listOf(alice, group, other).forEach { visibility.hold(it, setOf("old"), 0) }
        time++
        visibility.hold(alice, setOf("new"), 0)
        assertEquals(setOf("c2c_alice"), visibility.releaseDirect(first, time - 1))
        assertFalse(visibility.isPending(alice, "old"))
        assertTrue(visibility.isPending(alice, "new"))
        assertTrue(visibility.isPending(group, "old"))
        assertTrue(visibility.isPending(other, "old"))
    }

    @Test fun displayWaitsForProofAndRestoresOnlyLiveRowsWithDeletedQuotesRedacted() = runBlocking {
        val delta = create { page("ready", ids = "\"secret\"") }
        val state = XingDunGroupDeletionVisibilityState()
        val filter = XingDunMessageDisplayFilter({ current }, { _, _ -> deleted["bob"].orEmpty() }, state,
            { 0 }, delta::ready)
        val rows = listOf(MessageInfo(msgID = "secret"), MessageInfo(msgID = "ok", quoteInfo = MessageQuoteInfo(msgID = "secret")))
        fun visible() = filter.map("c2c_bob", rows) { it }
        assertTrue(visible().isEmpty())
        state.checked(first.groupKey("c2c_bob"), setOf("ok"))
        assertEquals(MessageStatus.DELETED, visible().single().quoteInfo?.status)
        assertTrue(delta.sync(first))
        assertEquals("ok", visible().single().msgID)
        assertEquals(MessageStatus.DELETED, visible().single().quoteInfo?.status)
        state.hold(first.groupKey("c2c_bob"), setOf("ok"))
        assertTrue(visible().isEmpty())
        current = first.copy(generation = 2)
        assertTrue(visible().isEmpty())
    }
}
