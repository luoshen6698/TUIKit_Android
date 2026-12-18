package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IMSendQueueTest {
    private class Callback : CompletionHandler {
        val results = mutableListOf<Int>()
        override fun onSuccess() { results += 0 }
        override fun onFailure(code: Int, desc: String) { results += code }
    }

    @Test fun textBurstChecksOnceOnlyForAlreadyQueuedMessages() = runBlocking {
        for (text in listOf(false, true)) {
            var checks = 0
            val queue = IMSendQueue(this, { true }, {}, restriction = { checks++; null })
            val callback = Callback()
            try {
                repeat(10) { queue.submit("c2c_qa", callback, textOnly = text) { it.onSuccess() } }
                withTimeout(2000) { while (callback.results.size < 10) yield() }
                assertEquals(List(10) { 0 }, callback.results)
                assertEquals(if (text) 1 else 10, checks)
            } finally { queue.close() }
        }
    }

    @Test fun forwardBatchesOnlyThisExplicitSelectionAndRechecksOnPeerChange() = runBlocking {
        val targets = (1..100).map { "c2c_$it" }
        val batches = mutableListOf<Int>()
        var groups = 0
        val queue = IMSendQueue(this, { true }, {}, groupRestriction = { groups++; null },
            forwardRestriction = { batch -> batches.add(batch.size); null })
        try {
            assertEquals(null, queue.checkForwardTargets(targets + "c2c_1" + "group_g"))
            assertEquals(listOf(32, 32, 32, 4), batches)
            assertEquals(1, groups)
            assertEquals(null, queue.checkForwardTargets(targets.take(2)))
            assertEquals(5, batches.size)
        } finally { queue.close() }
        lateinit var changed: IMSendQueue
        var calls = 0
        changed = IMSendQueue(this, { true }, {}, forwardRestriction = {
            if (++calls == 1) { changed.invalidatePeers(); null } else "blocked"
        })
        try {
            assertEquals("blocked", changed.checkForwardTargets(targets.take(2)))
            assertEquals(2, calls)
        } finally { changed.close() }
    }

    @Test fun disconnectedOrBlacklistedDuringCheckNeverDispatchesTheStaleGrant() = runBlocking {
        for (reconnect in listOf(false, true)) {
            var checks = 0
            val gate = CompletableDeferred<String?>()
            val queue = IMSendQueue(this, { true }, {}, restriction = {
                if (++checks == 1) gate.await() else "blocked"
            })
            val callback = Callback()
            var dispatched = false
            try {
                queue.submit("c2c_qa", callback, true) { dispatched = true; it.onSuccess() }
                yield()
                if (reconnect) queue.resume() else queue.invalidatePeers()
                gate.complete(null)
                withTimeout(2000) { while (callback.results.isEmpty()) yield() }
                assertEquals(2, checks)
                assertFalse(dispatched)
                assertTrue(callback.results.single() != 0)
            } finally { queue.close() }
        }
    }

    @Test fun arrivalsAfterTheCheckStartedAndUploadsCannotBorrowATextGrant() = runBlocking {
        for (late in listOf(true, false)) {
            var checks = 0
            val gate = CompletableDeferred<String?>()
            val queue = IMSendQueue(this, { true }, {}, restriction = {
                if (++checks == 1) gate.await() else "deactivated"
            })
            val callback = Callback()
            try {
                queue.submit("c2c_qa", callback, true) { it.onSuccess() }
                if (late) yield()
                queue.submit("c2c_qa", callback, textOnly = late) { it.onSuccess() }
                gate.complete(null)
                withTimeout(2000) { while (callback.results.size < 2) yield() }
                assertEquals(2, checks)
                assertEquals(0, callback.results.first())
                assertTrue(callback.results.last() != 0)
            } finally { queue.close() }
        }
    }

    @Test fun onlyFreshForegroundGrantsAreReusable() = runBlocking {
        val queue = IMSendQueue(this, { true }, {}, groupRestriction = { "denied" })
        try {
            queue.confirmOrdinaryGroup("group_a", System.nanoTime())
            assertEquals(null, queue.checkRestriction("group_a"))
            assertEquals("denied", queue.checkRestriction("group_b"))
            queue.invalidateGroup("group_a")
            assertEquals("denied", queue.checkRestriction("group_a"))
            queue.confirmOrdinaryGroup("group_a", System.nanoTime() - 5_000_000_000L)
            assertEquals("denied", queue.checkRestriction("group_a"))
            queue.confirmOrdinaryGroup("group_a", System.nanoTime())
            queue.resume()
            assertEquals("denied", queue.checkRestriction("group_a"))
        } finally { queue.close() }
    }

    @Test fun ordinaryGroupGrantCannotBypassMemberMuteOrReleaseTheNextQueuedMessage() = runBlocking {
        var muted = true
        var sent = 0
        var checks = 0
        val queue = IMSendQueue(this, { true }, {}, groupRestriction = { "muted".takeIf { muted } },
            cachedGroupMemberRestriction = { checks++; "muted".takeIf { muted } })
        val callback = Callback()
        try {
            queue.confirmOrdinaryGroup("group_a", System.nanoTime())
            repeat(2) { queue.submit("group_a", callback) { sent++; it.onSuccess() } }
            withTimeout(2_000) { while (callback.results.size < 2) yield() }
            assertEquals(listOf(-1, -1), callback.results)
            assertEquals(0, sent)
            assertEquals(1, checks)
            muted = false
            queue.invalidateGroup("group_a")
            queue.submit("group_a", callback) { sent++; it.onSuccess() }
            withTimeout(2_000) { while (callback.results.size < 3) yield() }
            assertEquals(listOf(-1, -1, 0), callback.results)
            assertEquals(1, sent)
        } finally { queue.close() }
    }

    @Test fun selfReadStartedBeforeMuteOrReconnectCannotUseTheOldGrant() = runBlocking {
        for (reconnect in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val queue = IMSendQueue(this, { true }, {}, groupRestriction = { "muted" },
                cachedGroupMemberRestriction = { started.complete(Unit); release.await(); null })
            val callback = Callback()
            var sent = false
            try {
                queue.confirmOrdinaryGroup("group_a", System.nanoTime())
                queue.submit("group_a", callback) { sent = true; it.onSuccess() }
                withTimeout(2_000) { started.await() }
                if (reconnect) queue.resume() else queue.invalidateGroup("group_a")
                release.complete(Unit)
                withTimeout(2_000) { while (callback.results.isEmpty()) yield() }
                assertEquals(listOf(-1), callback.results)
                assertFalse(sent)
            } finally { queue.close() }
        }
    }

    @Test fun staleGroupGrantIsCheckedAgainBeforeDispatch() = runBlocking {
        val pending = CompletableDeferred<String?>()
        var reads = 0
        val stages = mutableListOf<String>()
        val queue = IMSendQueue(this, { true }, {}, groupRestriction = {
            if (++reads == 1) pending.await() else "muted"
        }, timing = { name, _ -> stages += name })
        val callback = Callback()
        try {
            queue.submit("group_qa", callback) { error("stale grant") }
            withTimeout(2000) { while (reads == 0) yield() }
            queue.invalidateGroup("group_qa")
            pending.complete(null)
            withTimeout(2000) { while (callback.results.isEmpty()) yield() }
            assertEquals(listOf(-1), callback.results)
            assertEquals(2, reads)
            assertEquals(listOf("queue", "preflight"), stages)
        } finally { queue.close() }
    }

    @Test fun checkPeerAfterReconnectBeforeEverySubmission() = runBlocking {
        var online = false
        var retired = false
        val queue = IMSendQueue(this, { online }, {}, restriction = {
            if (retired) "deactivated" else null
        })
        val results = Callback()
        var sent = 0
        try {
            repeat(3) { queue.submit("c2c_bob", results) { sent++; it.onSuccess() } }
            yield()
            retired = true
            online = true
            queue.resume()
            withTimeout(2000) { while (results.results.size < 3) yield() }
            assertEquals(0, sent)
            assertEquals(listOf(-1, -1, -1), results.results)
            queue.submit("group_qa", results) { sent++; it.onSuccess() }
            withTimeout(2000) { while (results.results.size < 4) yield() }
            assertEquals(1, sent)
        } finally { queue.close() }
    }

    @Test fun offlineMessagesWaitForConfirmationThenDrainInOrderOnce() = runBlocking {
        var ready = false
        var notices = 0
        val queue = IMSendQueue(this, { ready }, { error("unexpected renewal") }, onWaiting = { notices++ })
        val calls = mutableListOf<Int>()
        val callback = Callback()
        val first = CompletableDeferred<CompletionHandler>()
        for (i in 1..10) queue.submit("same", callback) {
            calls += i
            if (i == 1) first.complete(it) else it.onSuccess()
        }
        yield()
        assertEquals(1, notices)
        queue.resume()
        yield()
        assertTrue(calls.isEmpty())
        ready = true
        queue.resume()
        val sdk = withTimeout(1000) { first.await() }
        queue.submit("other", callback) { calls += 11; it.onSuccess() }
        yield()
        assertEquals(listOf(1, 11), calls)
        sdk.onSuccess()
        sdk.onFailure(6014, "")
        withTimeout(1000) { while (callback.results.size < 11) yield() }
        assertEquals(listOf(1, 11) + (2..10), calls)
        assertEquals(List(11) { 0 }, callback.results)
        queue.close()
    }

    @Test fun onlyExplicitLoginRejectionsPermitOneReplay() = runBlocking {
        for (code in listOf(6014, 6206, 6026, 70001, 7501, 6208, 20007, 20009, 20010, 6012, -1)) {
            val callback = Callback()
            val renewals = mutableListOf<Int>()
            var attempts = 0
            lateinit var queue: IMSendQueue
            queue = IMSendQueue(this, { true }, { renewals += it; queue.resume() })
            queue.submit("chat", callback) { attempts++; it.onFailure(code, "") }
            withTimeout(1000) { while (callback.results.isEmpty()) yield() }
            val retry = code in listOf(6014, 6206, 6026, 70001, 7501)
            assertEquals(if (retry) 2 else 1, attempts)
            assertEquals(if (retry || code == 6208) List(attempts) { code } else emptyList(), renewals)
            assertEquals(listOf(code), callback.results)
            queue.close()
        }
    }

    @Test fun logoutDropsWaitingAndLateCallbacks() = runBlocking {
        val reply = CompletableDeferred<CompletionHandler>()
        val callback = Callback()
        var sends = 0
        val queue = IMSendQueue(this, { true }, { error("departed login") })
        queue.submit("chat", callback) { sends++; reply.complete(it) }
        queue.submit("chat", callback) { sends++ }
        val first = withTimeout(1000) { reply.await() }
        queue.close()
        first.onFailure(6014, "")
        queue.resume()
        yield()
        assertEquals(1, sends)
        assertTrue(callback.results.isEmpty())
        assertFalse(queue.submit("chat", callback) { sends++ })
        assertEquals(1, sends)
    }

    @Test fun lostAcknowledgementDoesNotReplay() = runBlocking {
        var sends = 0
        val callback = Callback()
        val queue = IMSendQueue(this, { true }, { error("unknown delivery") }, timeoutMillis = 25)
        queue.submit("chat", callback) { sends++ }
        withTimeout(1000) { while (callback.results.isEmpty()) yield() }
        assertEquals(1, sends)
        assertEquals(listOf(-1), callback.results)
        queue.close()
    }

    @Test fun authenticationFailureWaitsForVerifiedRecoveryBeforeNextSend() = runBlocking {
        var ready = true
        val calls = mutableListOf<Int>()
        val callback = Callback()
        val queue = IMSendQueue(this, { ready }, { ready = false })
        queue.submit("chat", callback) {
            calls += 1
            if (calls.size == 1) it.onFailure(6206, "") else it.onSuccess()
        }
        queue.submit("chat", callback) { calls += 2; it.onSuccess() }
        yield()
        queue.resume()
        yield()
        assertEquals(listOf(1), calls)
        ready = true
        queue.resume()
        withTimeout(1000) { while (callback.results.size < 2) yield() }
        assertEquals(listOf(1, 1, 2), calls)
        assertEquals(listOf(0, 0), callback.results)
        queue.close()
    }
}
