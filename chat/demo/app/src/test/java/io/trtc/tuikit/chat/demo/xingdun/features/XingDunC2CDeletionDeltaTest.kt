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
        { _, cursor, _ -> calls.add(cursor); read(cursor) },
        { account, changes, _ ->
            assertEquals(current, account)
            changes.forEach { (peer, ids) -> deleted[peer] = deleted[peer].orEmpty() + ids }
        }, { time },
    )

    @Test fun coldPagesThenOrdinaryReadsAreLocalUntilTenMinutes() = runBlocking {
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
        time += 599_999
        assertTrue(delta.ready(first))
        time++
        assertFalse(delta.ready(first))
        assertTrue(delta.sync(first))
        assertEquals(listOf("", "a", "b"), calls)
        assertEquals(3, deleted["bob"]?.size)
    }

    @Test fun sdkConnectionSatisfiesTheFirstScreenButNotTheNextResumeOrAccountChange() = runBlocking {
        val delta = create { page("v1") }
        delta.enterForeground()
        assertFalse(delta.ready(first))
        assertTrue(delta.sync(first, force = true)) // SDK connection during startup.
        repeat(4) { assertTrue(delta.sync(first)) } // First content screen and later UI navigation.
        assertEquals(1, calls.size)
        assertTrue(delta.sync(first, force = true)) // Genuine reconnect in foreground.
        assertEquals(2, calls.size)
        delta.enterForeground()
        assertFalse(delta.ready(first))
        assertEquals(600_000L, delta.nextDelay(first))
        assertTrue(delta.sync(first)) // Existing transport, no SDK connection event.
        assertEquals(3, calls.size)
        current = first.copy(generation = 2)
        assertFalse(delta.ready(current))
        assertTrue(delta.sync(current))
        assertEquals(4, calls.size)
    }

    @Test fun backgroundResponseDoesNotReleaseNewForegroundVisibility() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        val delta = create { if (calls.size == 1) pending.await(); page("v1") }
        val old = async(start = CoroutineStart.UNDISPATCHED) { delta.sync(first) }
        delta.enterForeground()
        pending.complete(Unit)
        assertFalse(old.await())
        assertFalse(delta.ready(first))
        assertTrue(delta.sync(first))
        assertEquals(listOf("", "v1"), calls)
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
            { _, cursor, _ -> assertEquals("", cursor); page("v1", ids = "\"M1\"") },
            { _, _, _ -> error("disk full") }, { time })
        repeat(2) {
            assertFalse(delta.sync(first))
            assertFalse(delta.ready(first))
            time += 16_000
        }
    }

    @Test fun eventAndReconnectShareBackoffAfterTransportErrors() = runBlocking {
        val delta = create { if (calls.size <= 2) error("offline") else page("v1") }
        assertFalse(delta.sync(first))
        for (interval in listOf(2_000L, 10_000L)) {
            val before = calls.size
            time += interval - 1L
            assertFalse(delta.sync(first, force = true))
            assertFalse(delta.sync(first, event = true))
            assertEquals(before, calls.size)
            time++
            delta.sync(first)
        }
        assertTrue(delta.ready(first))
        assertEquals(3, calls.size)
    }

    @Test fun visibleFallbackRequiresLegacyOrRepeatedNetworkFailureAndHasBoundedRetry() = runBlocking {
        for (error in listOf(java.io.IOException("offline"), XingDunApiException(403, 200, "denied"),
            IllegalStateException("invalid page"))) {
            val delta = create { throw error }
            for ((index, wait) in listOf(2_000L, 10_000L, 30_000L, 60_000L, 60_000L).withIndex()) {
                assertFalse(delta.sync(first))
                assertEquals(wait, delta.nextDelay(first))
                assertEquals(index > 0 && error is java.io.IOException, delta.allowVisibleCheck(first))
                time += wait
            }
        }
    }

    @Test fun missingRouteUsesLegacyUntilReprobeAndNeverMarksAsVerified() = runBlocking {
        val delta = create {
            if (calls.size == 1) throw XingDunApiException(null, 404, "version")
            page("now-ready")
        }
        repeat(10) { assertFalse(delta.sync(first, force = true)) }
        assertTrue(delta.unsupported(first))
        assertTrue(delta.allowVisibleCheck(first))
        assertFalse(delta.ready(first))
        assertEquals(1, calls.size)
        time += 300_000
        assertTrue(delta.sync(first))
        assertFalse(delta.unsupported(first))
        assertFalse(delta.allowVisibleCheck(first))
        assertEquals(600_000L, delta.nextDelay(first))
        assertEquals(listOf("", ""), calls)
    }

    @Test fun pageRetentionHasNoSmallSetCutoffAndMissingIndexRestartsAtEmptyCursor() = runBlocking {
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

    @Test fun persistedCursorNeverGrantsVisibilityWithoutReverification() = runBlocking {
        val disk = mutableMapOf<String, String>()
        val triggers = mutableListOf<String>()
        fun process() = XingDunC2CDeletionDelta({ current },
            { owner, cursor, reason ->
                assertEquals(owner, current)
                triggers += reason
                calls += cursor
                if (calls.size == 2) error("offline")
                when (cursor) {
                    "" -> page("snapshot", ids = "\"original\"")
                    "snapshot" -> page("recent", ids = "\"offline\"")
                    else -> page("recent")
                }
            }, { owner, changes, cursor ->
                changes.forEach { (peer, ids) -> deleted[peer] = deleted[peer].orEmpty() + ids }
                disk[owner.account] = cursor
            }, { time }, restore = { disk[it.account].orEmpty() })
        assertTrue(process().sync(first))
        val next = process()
        assertFalse(next.ready(first))
        assertFalse(next.sync(first))
        assertFalse(next.ready(first))
        assertFalse(next.allowVisibleCheck(first))
        time += 2_000
        assertTrue(next.sync(first))
        assertEquals(setOf("original", "offline"), deleted["bob"])
        assertTrue(next.sync(first, event = true))
        assertTrue(next.sync(first, force = true))
        time += 600_000
        assertTrue(next.sync(first))
        current = first.copy(account = "other")
        assertTrue(next.sync(current))
        assertEquals(listOf("", "snapshot", "snapshot", "recent", "recent", "recent", ""), calls)
        assertEquals(listOf("init", "init", "retry", "event", "resume", "timer", "init"), triggers)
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
