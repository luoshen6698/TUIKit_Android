package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.SendMessageOption
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.asFlow
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class PlainTextDeliveryTest {
    private fun row(id: String) = SavedText("c2c_peer", id, SendMessageOption(), id)

    private class Journal(val rows: List<SavedText> = emptyList()) : TextJournal {
        val saved = ConcurrentHashMap.newKeySet<String>()
        val claimed = ConcurrentHashMap.newKeySet<String>()
        val done = ConcurrentHashMap<String, Boolean>()
        var full = false
        override fun save(item: SavedText) { check(!full); saved.add(item.id) }
        var unavailable = false
        override fun pending() = if (unavailable) error("Read failed") else rows.asFlow()
        override fun claim(id: String) = claimed.add(id)
        override fun finish(id: String, success: Boolean) { done[id] = success }
        override suspend fun review(conversation: String) = rows.filter { it.conversation == conversation && it.id in claimed && done[it.id] != true }
        override fun close() {}
    }

    private class Callback : CompletionHandler {
        val result = CompletableDeferred<Int>()
        override fun onSuccess() { result.complete(0) }
        override fun onFailure(code: Int, desc: String) { result.complete(code) }
    }

    private fun scenario(body: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(5000) {
            val parent = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
            try { body(parent) } finally { parent.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test fun aFailedRecoveryCannotConfirmAnEmptyQueue() = scenario {
        val queue = IMSendQueue(this, { true }, {})
        var errors = 0
        val journal = Journal().apply { unavailable = true }
        val delivery = PlainTextDelivery(this, queue, journal, { true }, { errors++ })
        while (delivery.hasWork) delay(1)
        assertTrue(delivery.recoveryFailed)
        assertEquals(1, errors)
        assertEquals(0, queue.size)
    }

    @Test fun replayWaitsForConnectionAndClaimsOnceBeforeSdk() = scenario {
        val journal = Journal((1..32).map { row(it.toString()) })
        var online = false
        val queue = IMSendQueue(this, { online }, { error("auth") })
        val submitted = mutableListOf<String>()
        var errors = 0
        val delivery = PlainTextDelivery(this, queue, journal, { true }, { errors++ }) { item, callback ->
            assertTrue(item.id in journal.claimed)
            submitted.add(item.id)
            callback.onSuccess()
            callback.onFailure(-1, "duplicate")
        }
        assertTrue(delivery.hasWork)
        while (queue.size < journal.rows.size) delay(1)
        assertTrue(delivery.hasWork)
        assertTrue(submitted.isEmpty())
        assertTrue(journal.claimed.isEmpty())
        online = true
        repeat(3) { queue.resume() }
        while (journal.done.size < journal.rows.size) delay(1)
        while (delivery.hasWork) delay(1)
        assertFalse(delivery.recoveryFailed)
        assertEquals(journal.rows.map { it.id }, submitted)
        assertTrue(journal.done.values.all { it })
        assertEquals(0, errors)
    }

    @Test fun failedSaveDoesNotClearComposerOrCallSdk() = scenario {
        val journal = Journal().apply { full = true }
        val queue = IMSendQueue(this, { true }, {})
        val delivery = PlainTextDelivery(this, queue, journal, { true }, {})
        val callback = Callback()
        var cleared = false
        delivery.enqueue(row("a"), callback, { cleared = true }) { fail() }
        assertTrue(delivery.hasWork)
        assertEquals(-1, callback.result.await())
        while (delivery.hasWork) delay(1)
        assertFalse(cleared)
        assertTrue(journal.claimed.isEmpty())
    }

    @Test fun losingLoginBeforeOrDuringSaveReleasesComposerWithoutSending() = scenario {
        for (afterSave in listOf(false, true)) {
            val journal = Journal()
            val queue = IMSendQueue(this, { true }, {})
            var owner = true
            val delivery = PlainTextDelivery(this, queue, journal, { owner && journal.saved.isEmpty() }, { fail() })
            val released = CompletableDeferred<Unit>()
            val callback = Callback()
            assertTrue(delivery.enqueue(row("a"), callback, { fail() }, savingFinished = {
                assertTrue(released.complete(Unit))
            }) { fail() })
            if (!afterSave) owner = false
            released.await()
            assertFalse(callback.result.isCompleted)
            assertEquals(afterSave, "a" in journal.saved)
            assertEquals(if (afterSave) false else null, journal.done["a"])
            assertTrue(journal.claimed.isEmpty())
            assertEquals(0, queue.size)
        }
    }

    @Test fun recoveredTextChecksPermissionEvenWithoutForegroundGrant() = scenario {
        val journal = Journal(listOf(row("a")))
        val queue = IMSendQueue(this, { true }, {}, restriction = { IMSendQueue.PeerCheck("blocked") })
        var count = 0
        PlainTextDelivery(this, queue, journal, { true }, { count++ }) { _, _ -> fail() }
        while (journal.done.isEmpty()) delay(1)
        assertEquals(false, journal.done["a"])
        assertTrue(journal.claimed.isEmpty())
        assertEquals(1, count)
    }

    @Test fun alreadyDisplayedRefusalStillCompletesJournalOnce() = scenario {
        val journal = Journal(listOf(row("a")))
        val queue = IMSendQueue(this, { true }, {}, restriction = { IMSendQueue.PeerCheck("blocked", reasonShown = true) })
        var notices = 0
        PlainTextDelivery(this, queue, journal, { true }, { notices++ }) { _, _ -> fail() }
        while (journal.done.isEmpty()) delay(1)
        assertEquals(false, journal.done["a"])
        assertTrue(journal.claimed.isEmpty())
        assertEquals(0, notices)
    }

    @Test fun rejectedClaimCannotBeReplayedAndReviewIsScoped() = scenario {
        val journal = Journal(listOf(row("a"))).apply { claim("a") }
        val queue = IMSendQueue(this, { true }, {})
        var current = true
        val delivery = PlainTextDelivery(this, queue, journal, { current }, {}) { _, _ -> fail() }
        while (journal.done.isEmpty()) delay(1)
        assertEquals(false, journal.done["a"])
        delivery.review("c2c_other") { _, _ -> fail() }
        val notice = CompletableDeferred<String>()
        delivery.review("c2c_peer") { text, _ -> notice.complete(text) }
        assertEquals("a", notice.await())
        current = false
        val callback = Callback()
        assertFalse(delivery.enqueue(row("new"), callback, { fail() }) { fail() })
        assertEquals(-1, callback.result.await())
        assertTrue(journal.saved.isEmpty())
    }

    @Test fun offlineLimitKeepsOverflowInComposerAndDoesNotClaimAnyRow() = scenario {
        val journal = Journal()
        val queue = IMSendQueue(this, { false }, {})
        val delivery = PlainTextDelivery(this, queue, journal, { true }, {})
        val cleared = mutableListOf<Int>()
        repeat(100) { n ->
            assertTrue(delivery.enqueue(row(n.toString()), Callback(), { cleared.add(n) }) { fail() })
        }
        val overflow = Callback()
        assertFalse(delivery.enqueue(row("overflow"), overflow, { fail() }) { fail() })
        assertEquals(-1, overflow.result.await())
        while (cleared.size < 100) delay(1)
        assertEquals((0..99).toList(), cleared)
        assertEquals(100, journal.saved.size)
        assertFalse(journal.saved.contains("overflow"))
        assertTrue(journal.claimed.isEmpty())
    }

    @Test fun unknownSdkResultPersistsForReviewWithoutReplayAfterResume() = scenario {
        val journal = Journal(listOf(row("pending")))
        val queue = IMSendQueue(this, { true }, {}, timeoutMillis = 100)
        val callbacks = mutableListOf<CompletionHandler>()
        val delivery = PlainTextDelivery(this, queue, journal, { true }, {}) { _, cb -> callbacks.add(cb) }
        while (journal.done.isEmpty()) delay(1)
        assertEquals(false, journal.done["pending"])
        repeat(3) { queue.resume() }
        val notice = CompletableDeferred<String>()
        delivery.review("c2c_peer") { text, _ -> notice.complete(text) }
        assertEquals("pending", notice.await())
        repeat(2) { callbacks.single().onSuccess() }
        callbacks.single().onFailure(-1, "duplicate")
        while (journal.done["pending"] != true) delay(1)
        assertTrue(journal.review("c2c_peer").isEmpty())
        assertEquals(1, callbacks.size)
    }

    @Test fun persistedPreviewsSurviveOfflineLongerThanAckBudgetAndLeaveBeforeSubmission() = scenario {
        val rows = listOf(row("first"), row("second"))
        val journal = Journal(rows)
        var online = false
        val queue = IMSendQueue(this, { online }, {}, timeoutMillis = 65)
        val seen = mutableListOf<String>()
        lateinit var delivery: PlainTextDelivery
        delivery = PlainTextDelivery(this, queue, journal, { true }, {}) { item, callback ->
            assertFalse(delivery.queued.value.any { it.id == item.id })
            seen.add(item.id)
            callback.onSuccess()
        }
        while (delivery.queued.value.size < 2) delay(1)
        delay(170)
        assertEquals(rows, delivery.queued.value)
        assertTrue(journal.claimed.isEmpty())
        online = true
        repeat(2) { queue.resume() }
        while (journal.done.size != 2) delay(1)
        assertEquals(listOf("first", "second"), seen)
        assertTrue(delivery.queued.value.isEmpty())
    }

    @Test fun expiredAndFutureJournalItemsAreNeverSentOrDisplayedIndefinitely() = scenario {
        val now = System.currentTimeMillis()
        val journal = Journal(listOf(now + 60000, now - 86401000L).mapIndexed { index, timestamp ->
            SavedText("c2c_peer", "draft", SendMessageOption(), "id$index", timestamp)
        })
        val queue = IMSendQueue(this, { true }, {})
        val delivery = PlainTextDelivery(this, queue, journal, { true }, {}) { _, _ -> fail() }
        while (journal.done.size != 2) delay(1)
        assertTrue(journal.claimed.isEmpty())
        assertTrue(delivery.queued.value.isEmpty())
    }
}
