package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IMSendQueueTest {
    @Test fun groupDenialShowsOnlyTheLocalRestrictionAndDoesNotSubmit() = runBlocking {
        val notices = mutableListOf<String>()
        val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 10L },
            groupRestriction = { "local notice" }, onGroupDenied = { notices += it })
        try {
            val callback = Callback()
            queue.submit("group_test", callback, failureOnlyShowsNotice = true) { error("must not send") }
            withTimeout(2_000) { while (queue.hasOutgoingWork) yield() }
            assertEquals(listOf("local notice"), notices)
            assertTrue(callback.results.isEmpty())
        } finally { queue.close() }
    }

    @Test fun queueWaitAndLostAcknowledgementNeedDifferentAdviceAndNeverReplay() = runBlocking {
        for (ready in listOf(false, true)) {
            val queue = IMSendQueue(this, { ready }, {}, timeoutMillis = 150, elapsedMillis = { 1L })
            val notices = mutableListOf<String>()
            var attempts = 0
            try {
                queue.submit("group_test", object : CompletionHandler {
                    override fun onSuccess() = error("unacknowledged")
                    override fun onFailure(code: Int, desc: String) { notices += desc }
                }) { attempts++ }
                withTimeout(2_000) { while (queue.hasOutgoingWork) delay(5) }
                assertEquals(if (ready) 1 else 0, attempts)
                assertEquals(listOf(if (ready) "Send result unconfirmed" else "Send timed out"), notices)
            } finally { queue.close() }
        }
    }

    private class Callback : CompletionHandler {
        val results = mutableListOf<Int>()
        override fun onSuccess() { results += 0 }
        override fun onFailure(code: Int, desc: String) { results += code }
    }

    @Test fun updateGuardCoversFilePreparationOfflineQueueAndSdkAcknowledgement() = runBlocking {
        var online = false
        val queue = IMSendQueue(this, { online }, {}, elapsedMillis = { 1L })
        val preparation = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val callback = Callback()
        val sdk = CompletableDeferred<CompletionHandler>()
        try {
            assertFalse(queue.hasOutgoingWork)
            queue.trackPreparation(preparation)
            queue.trackPreparation(cancelled)
            cancelled.cancel()
            assertTrue(queue.hasOutgoingWork)
            assertEquals(0, queue.size)
            queue.submit("group_test", callback) { sdk.complete(it) }
            preparation.complete(Unit)
            yield()
            assertTrue(queue.hasOutgoingWork)
            assertFalse(sdk.isCompleted)
            online = true
            queue.resume()
            withTimeout(1000) {
                val reply = sdk.await()
                assertTrue(queue.hasOutgoingWork)
                reply.onSuccess()
                while (queue.hasOutgoingWork) yield()
            }
            assertEquals(listOf(0), callback.results)
            queue.trackPreparation(cancelled)
            assertFalse(queue.hasOutgoingWork)
        } finally { queue.close() }
    }

    @Test fun peerDenialShowsOneExplanationAndStillCompletesBusinessCallbacks() = runBlocking {
        val notices = mutableListOf<String>()
        fun denied(): IMSendQueue.PeerCheck {
            notices += "deactivated"
            return IMSendQueue.PeerCheck("deactivated", reasonShown = true)
        }
        val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 20L }, eligiblePeer = { true },
            restriction = { denied() }, textRestriction = { denied() })
        val input = object : CompletionHandler {
            override fun onSuccess() = error("denied")
            override fun onFailure(code: Int, desc: String) { notices += "generic" }
        }
        try {
            queue.enterPeer("c2c_qa")
            for (text in listOf(true, false)) {
                notices.clear()
                queue.submit("c2c_qa", input, text, failureOnlyShowsNotice = true) { error("must not send") }
                yield()
                assertEquals(listOf("deactivated"), notices)
            }
            assertEquals(-1, queue.direct())
        } finally { queue.close() }
    }

    @Test fun inputStillGetsUnreportedFailuresAndSdkErrors() = runBlocking {
        var denied = true
        val queue = IMSendQueue(this, { true }, {}, restriction = {
            IMSendQueue.PeerCheck(if (denied) "unavailable" else null)
        })
        val callback = Callback()
        try {
            queue.submit("c2c_qa", callback, failureOnlyShowsNotice = true) { error("must not send") }
            yield()
            denied = false
            for (code in listOf(-1, 20007, 6012)) {
                queue.submit("c2c_qa", callback, failureOnlyShowsNotice = true) { it.onFailure(code, "unavailable") }
            }
            withTimeout(1500) { while (callback.results.size < 4) yield() }
            assertEquals(listOf(-1, -1, 20007, 6012), callback.results)
        } finally { queue.close() }
    }

    private suspend fun IMSendQueue.direct(peer: String = "c2c_qa", text: Boolean = true, code: Int = 0): Int {
        val callback = Callback()
        submit(peer, callback, text) { if (code == 0) it.onSuccess() else it.onFailure(code, "") }
        withTimeout(1500) { while (callback.results.isEmpty()) yield() }
        return callback.results.single()
    }

    private fun proof(char: Char = 'a') = IMSendQueue.Proof(char.toString().repeat(32), "d".repeat(64))

    @Test fun onlyMatchingLiveGrantIsRevokedAndAcknowledgedOnceAfterLeavingTheChat() = runBlocking {
        var now = 10L
        var reads = 0
        val grants = listOf(proof(), proof('b'), proof('c'))
        val acks = mutableListOf<IMSendQueue.Proof>()
        val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { now }, eligiblePeer = { true },
            textRestriction = { IMSendQueue.PeerCheck(null, 60_000L, proof = grants[reads++]) },
            acknowledge = { acks += it })
        try {
            queue.enterPeer("c2c_qa")
            assertEquals(0, queue.direct())
            now += 40_000
            assertEquals(0, queue.direct())
            assertEquals(1, reads)
            queue.leavePeer("c2c_qa")
            queue.enterPeer("c2c_qa")
            assertEquals(0, queue.direct())
            assertTrue(acks.isEmpty())
            repeat(2) { queue.revoke(grants[0].id) }
            assertEquals(0, queue.direct())
            assertEquals(2, reads)
            assertEquals(listOf(grants[0]), acks)
            queue.revoke(grants[1].id)
            assertEquals(0, queue.direct())
            assertEquals(3, reads)
            assertEquals(grants.take(2), acks)
            now += 60_000
            queue.revoke(grants[2].id)
            yield()
            assertEquals(2, acks.size)
        } finally { queue.close() }
    }

    @Test fun aRevocationBeatsALateGrantAndCannotReplayTheQueuedText() = runBlocking {
        var sends = 0
        var reads = 0
        val gate = CompletableDeferred<IMSendQueue.PeerCheck>()
        val acks = mutableListOf<IMSendQueue.Proof>()
        val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 10L }, eligiblePeer = { true },
            textRestriction = { reads++; gate.await() }, acknowledge = { acks += it })
        try {
            queue.enterPeer("c2c_qa")
            val callback = Callback()
            repeat(2) { queue.submit("c2c_qa", callback, true) { sends++; it.onSuccess() } }
            yield()
            val token = proof()
            queue.revoke(token.id)
            gate.complete(IMSendQueue.PeerCheck(null, 55_000L, proof = token))
            withTimeout(1500) { while (callback.results.size < 2) yield() }
            assertEquals(1, reads)
            assertEquals(0, sends)
            assertEquals(listOf(token), acks)
            assertFalse(callback.results.contains(0))
        } finally { queue.close() }
    }

    @Test fun revocationDuringSdkWaitOnlyAcknowledgesAfterTheSdkReturns() = runBlocking {
        val proof = proof()
        val events = mutableListOf<String>()
        val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 10L }, eligiblePeer = { true },
            textRestriction = { IMSendQueue.PeerCheck(null, 60_000L, proof = proof) },
            acknowledge = { events += "ack" })
        try {
            queue.enterPeer("c2c_qa")
            val callback = Callback()
            lateinit var sdk: CompletionHandler
            queue.submit("c2c_qa", callback, true) { events += "submit"; sdk = it }
            yield()
            repeat(2) { queue.revoke(proof.id) }
            yield()
            assertEquals(listOf("submit"), events)
            events += "finish"
            sdk.onSuccess()
            withTimeout(1500) { while (callback.results.isEmpty()) yield() }
            yield()
            assertEquals(listOf("submit","finish","ack"), events)
        } finally { queue.close() }
    }

    @Test fun revocationWaitsForBothSubmissionsAndStopsTheThird() = runBlocking {
        val proof = proof()
        var acks = 0
        val calls = mutableListOf<CompletionHandler>()
        val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 10L }, eligiblePeer = { true },
            textRestriction = { IMSendQueue.PeerCheck(null, 60_000L, proof = proof) },
            acknowledge = { acks++ })
        try {
            queue.enterPeer("c2c_qa")
            val callback = Callback()
            repeat(3) { queue.submit("c2c_qa", callback, true) { calls.add(it) } }
            withTimeout(1500) { while (calls.size < 2) yield() }
            repeat(2) { queue.revoke(proof.id) }
            calls[1].onSuccess()
            withTimeout(1500) { while (callback.results.size < 2) yield() }
            assertEquals(0, acks)
            assertEquals(2, calls.size)
            calls[0].onSuccess()
            withTimeout(1500) { while (acks == 0) yield() }
            assertEquals(1, acks)
            assertEquals(listOf(-1, 0, 0), callback.results.sorted())
        } finally { queue.close() }
    }

    @Test fun revokeAtTheLastCheckCancelsDispatchAndClosingErasesCredentials() = runBlocking {
        val proof = proof()
        var sends = 0
        var acks = 0
        lateinit var queue: IMSendQueue
        queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 10L }, eligiblePeer = { true },
            textRestriction = { IMSendQueue.PeerCheck(null, 60_000L, proof = proof) },
            timing = { step, _ -> if (step == "preflight") queue.revoke(proof.id) },
            acknowledge = { acks++ })
        try {
            queue.enterPeer("c2c_qa")
            val callback = Callback()
            queue.submit("c2c_qa", callback, true) { sends++; it.onSuccess() }
            withTimeout(1500) { while (callback.results.isEmpty()) yield() }
            yield()
            assertEquals(0, sends)
            assertEquals(1, acks)
        } finally { queue.close() }
        queue.revoke(proof.id)
        yield()
        assertEquals(1, acks)
    }

    @Test fun restrictiveProfileCancelsWaitingTextWhileAnActiveProfileNeverReauthorizes() = runBlocking {
        for (id in listOf(null, "qa")) {
            var reads = 0
            var sends = 0
            val gate = CompletableDeferred<IMSendQueue.PeerCheck>()
            val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 80L }, eligiblePeer = { true },
                textRestriction = { if (++reads == 1) gate.await() else IMSendQueue.PeerCheck("unavailable") })
            try {
                queue.enterPeer("c2c_qa")
                val callback = Callback()
                queue.submit("c2c_qa", callback, true) { sends++; it.onSuccess() }
                yield()
                queue.peerProfileChanged(id, "1:42:deactivated")
                queue.peerProfileChanged(id, "1:41:active")
                gate.complete(IMSendQueue.PeerCheck(null, 60_000L, proof = proof()))
                withTimeout(1500) { while (callback.results.isEmpty()) yield() }
                assertEquals(0, sends)
                assertFalse(callback.results.contains(0))
                assertEquals(-1, queue.direct())
                assertEquals(2, reads)
            } finally { queue.close() }
        }
    }

    @Test fun foregroundWindowIsBoundedByRequestStartAndNeverSlides() = runBlocking {
        for (duration in listOf(null, 5000L)) {
            var now = 10L
            var reads = 0
            val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { now }, eligiblePeer = { true },
                textRestriction = { reads++; now += 40; IMSendQueue.PeerCheck(null, duration) })
            try {
                queue.enterPeer("c2c_qa")
                repeat(10) {
                    assertEquals(0, queue.direct())
                    queue.wakeWaitingSends()
                    now += 200
                }
                assertEquals(if (duration == null) 10 else 1, reads)
                now = 5009L
                assertEquals(0, queue.direct())
                assertEquals(if (duration == null) 11 else 1, reads)
                now = 5010L
                assertEquals(0, queue.direct())
                assertEquals(if (duration == null) 12 else 2, reads)
            } finally { queue.close() }
        }
    }

    @Test fun newLoginCannotUsePreviousLoginWindowEvenWithTheSamePeer() = runBlocking {
        var checks = 0
        repeat(2) {
            val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 20L }, eligiblePeer = { true },
                textRestriction = { checks++; IMSendQueue.PeerCheck(if (checks == 1) null else "unavailable", 4000) })
            try {
                queue.enterPeer("c2c_qa")
                assertEquals(if (it == 0) 0 else -1, queue.direct())
            } finally { queue.close() }
        }
        assertEquals(2, checks)
    }

    @Test fun attachmentRetryForwardPauseAndRelationshipChangesNeverInheritAWindow() = runBlocking {
        var trusted = true
        var checks = 0
        var grants = 0
        val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 1L }, eligiblePeer = { trusted },
            restriction = { checks++; IMSendQueue.PeerCheck(null) }, textRestriction = { grants++; IMSendQueue.PeerCheck(null, 5000L) })
        try {
            queue.enterPeer("c2c_qa")
            assertEquals(0, queue.direct())
            queue.peerProfileChanged("other")
            assertEquals(0, queue.direct())
            assertEquals(1, grants)
            for (invalidate in listOf<() -> Unit>({ queue.peerProfileChanged("qa") }, { queue.invalidatePeers() },
                { queue.resume() }, { queue.leavePeer("c2c_qa"); queue.enterPeer("c2c_qa") })) {
                val before = grants
                invalidate()
                assertEquals(0, queue.direct())
                assertEquals(before + 1, grants)
            }
            assertEquals(0, queue.direct(text = false))
            assertEquals(0, queue.direct())
            assertNull(queue.checkRestriction("c2c_qa"))
            assertEquals(0, queue.direct())
            assertNull(queue.checkForwardTargets(listOf("c2c_qa")))
            assertEquals(0, queue.direct())
            assertEquals(0, queue.direct(peer = "c2c_else"))
            trusted = false
            assertEquals(0, queue.direct())
            queue.leavePeer("c2c_qa")
            trusted = true
            assertEquals(0, queue.direct())
            assertEquals(6, checks)
            assertEquals(8, grants)
        } finally { queue.close() }
    }

    @Test fun slowOrRevokedResponseNeverDispatchesWithoutNewAuthority() = runBlocking {
        for (changed in listOf(true, false)) {
            var now = 50L
            var sends = 0
            val gate = CompletableDeferred<IMSendQueue.PeerCheck>()
            val queue = IMSendQueue(this, { true }, {}, elapsedMillis = { now }, eligiblePeer = { true },
                restriction = { IMSendQueue.PeerCheck("deactivated") }, textRestriction = { gate.await() })
            try {
                queue.enterPeer("c2c_qa")
                val callback = Callback()
                queue.submit("c2c_qa", callback, true) { sends++; it.onSuccess() }
                yield()
                if (changed) queue.peerProfileChanged("qa") else now += 5000
                gate.complete(IMSendQueue.PeerCheck(null, 5000))
                withTimeout(1500) { while (callback.results.isEmpty()) yield() }
                assertEquals(0, sends)
                assertTrue(callback.results.single() != 0)
            } finally { queue.close() }
        }
    }

    @Test fun offlineAndAuthenticationReplaysCannotSeedANewGrant() = runBlocking {
        var online = false
        var checks = 0
        var grants = 0
        var attempts = 0
        lateinit var queue: IMSendQueue
        queue = IMSendQueue(this, { online }, { queue.resume() }, elapsedMillis = { 20L }, eligiblePeer = { true },
            restriction = { checks++; IMSendQueue.PeerCheck(null) }, textRestriction = { grants++; IMSendQueue.PeerCheck(null, 5000L) })
        try {
            val callback = Callback()
            queue.enterPeer("c2c_qa")
            repeat(3) { queue.submit("c2c_qa", callback, true) { it.onSuccess() } }
            yield()
            online = true
            queue.resume()
            withTimeout(1500) { while (callback.results.size < 3) yield() }
            assertEquals(3, checks)
            assertEquals(0, grants)
            queue.submit("c2c_qa", callback, true) {
                if (++attempts == 1) it.onFailure(6014, "") else it.onSuccess()
            }
            withTimeout(1500) { while (callback.results.size < 4) yield() }
            assertEquals(4, checks)
            assertEquals(1, grants)
            assertEquals(0, queue.direct())
            assertEquals(2, grants)
        } finally { queue.close() }
    }

    @Test fun onlyExactPendingC2cFriendshipFailuresGetPendingHint() = runBlocking {
        var reads = 0
        var pending = true
        var failRead = false
        val queue = IMSendQueue(this, { true }, { error("no replay") }, outgoingRequest = {
            assertEquals("c2c_peer", it)
            reads++
            if (failRead) error("offline")
            pending
        })
        try {
            val pendingHint = io.trtc.tuikit.chat.uikit.R.string.message_input_friend_pending
            val otherHint = io.trtc.tuikit.chat.uikit.R.string.message_input_friend_required
            for (code in listOf(0, 20003, 20006, 20007, 20012, 6012, -1)) {
                assertEquals(IMSendQueue.rejectionHint("c2c_peer", code), queue.failureHint("c2c_peer", code))
            }
            assertNull(queue.failureHint("group_peer", 20009))
            assertEquals(0, reads)
            for (code in listOf(20009, 20010, 20011)) {
                assertEquals(pendingHint, queue.failureHint("c2c_peer", code))
            }
            assertEquals(3, reads)
            pending = false
            assertEquals(otherHint, queue.failureHint("c2c_peer", 20009))
            failRead = true
            assertEquals(otherHint, queue.failureHint("c2c_peer", 20009))
            assertEquals(5, reads)
        } finally { queue.close() }
    }

    @Test fun staleLookupNeverShowsThePreviousPendingState() = runBlocking {
        val answer = CompletableDeferred<Boolean>()
        val entered = CompletableDeferred<Unit>()
        val queue = IMSendQueue(this, { true }, {}, outgoingRequest = {
            entered.complete(Unit)
            answer.await()
        })
        try {
            val read = launch { assertFalse(queue.pendingFriendRequest("c2c_peer")) }
            entered.await()
            queue.invalidatePeers()
            answer.complete(true)
            read.join()
        } finally { queue.close() }
        assertFalse(queue.pendingFriendRequest("c2c_peer"))
    }

    @Test fun explicitRejectionsCannotRetryOrReuseAnActiveGrant() = runBlocking {
        var checks = 0
        val queue = IMSendQueue(this, { true }, { error("unexpected recovery") }, elapsedMillis = { 1L },
            eligiblePeer = { true }, textRestriction = { checks++; IMSendQueue.PeerCheck(null, 5000L) })
        try {
            queue.enterPeer("c2c_qa")
            for (code in listOf(20003, 20006, 20007, 20009, 20010, 20011, 20012)) {
                assertTrue(IMSendQueue.rejectionHint("c2c_qa", code) != null)
                assertNull(IMSendQueue.rejectionHint("group_x", code))
                val before = checks
                assertEquals(code, queue.direct(code = code))
                assertEquals(before + 1, checks)
            }
        } finally { queue.close() }
    }

    @Test fun profileChangesDuringManualRetryOrForwardCannotLetAStaleResultThrough() = runBlocking {
        for (batch in listOf(false, true)) {
            for (denied in listOf(false, true)) {
                var reads = 0
                lateinit var queue: IMSendQueue
                fun read(): String? {
                    if (++reads == 1) {
                        queue.peerProfileChanged("qa")
                        return if (denied) "deactivated" else null
                    }
                    return "unavailable"
                }
                queue = IMSendQueue(this, { true }, {}, restriction = { IMSendQueue.PeerCheck(read()) }, forwardRestriction = { read() })
                try {
                    queue.enterPeer("c2c_another")
                    val result = if (batch) queue.checkForwardTargets(listOf("c2c_another", "c2c_qa"))
                        else queue.checkRestriction("c2c_qa")
                    assertEquals(if (denied) "deactivated" else "unavailable", result)
                    assertEquals(if (denied) 1 else 2, reads)
                } finally { queue.close() }
            }
        }
    }

    @Test fun invalidationBetweenPreflightAndSdkStopsDispatch() = runBlocking {
        lateinit var queue: IMSendQueue
        queue = IMSendQueue(this, { true }, {}, elapsedMillis = { 1L }, eligiblePeer = { true },
            timing = { phase, _ -> if (phase == "preflight") queue.invalidatePeers() },
            textRestriction = { IMSendQueue.PeerCheck(null, 5000L) })
        try {
            queue.enterPeer("c2c_qa")
            assertEquals(-1, queue.direct())
        } finally { queue.close() }
    }

    @Test fun textBurstChecksOnceOnlyForAlreadyQueuedMessages() = runBlocking {
        for (text in listOf(false, true)) {
            var checks = 0
            val queue = IMSendQueue(this, { true }, {}, restriction = { checks++; IMSendQueue.PeerCheck(null) })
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
                IMSendQueue.PeerCheck(if (++checks == 1) gate.await() else "blocked")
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
                IMSendQueue.PeerCheck(if (++checks == 1) gate.await() else "deactivated")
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
            IMSendQueue.PeerCheck(if (retired) "deactivated" else null)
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

    @Test fun connectionLostDuringPermissionCheckRevalidatesBeforeFirstSubmission() = runBlocking {
        for (chat in listOf("c2c_peer", "group_team")) for (denyAfterReconnect in listOf(false, true)) {
            var online = true
            var checks = 0
            var sent = 0
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val waiting = CompletableDeferred<Unit>()
            suspend fun checkPermission(): String? {
                assertTrue(online)
                if (++checks == 1) {
                    entered.complete(Unit)
                    release.await()
                    return null
                }
                return "denied".takeIf { denyAfterReconnect }
            }
            val queue = IMSendQueue(this, { online }, {}, onWaiting = { waiting.complete(Unit) },
                restriction = { IMSendQueue.PeerCheck(checkPermission()) }, groupRestriction = { checkPermission() })
            val callback = Callback()
            try {
                queue.submit(chat, callback, true) { sent++; it.onSuccess() }
                withTimeout(1500) { entered.await() }
                online = false
                queue.invalidatePeers()
                release.complete(Unit)
                withTimeout(1500) { waiting.await() }
                assertEquals(1, checks)
                assertTrue(callback.results.isEmpty())
                assertEquals(0, sent)
                online = true
                repeat(3) { queue.resume() }
                withTimeout(1500) { while (callback.results.isEmpty()) yield() }
                assertEquals(2, checks)
                assertEquals(if (denyAfterReconnect) 0 else 1, sent)
                assertEquals(listOf(if (denyAfterReconnect) -1 else 0), callback.results)
            } finally { queue.close() }
        }
    }

    @Test fun interruptedPeerReadWaitsForLoginAndRetriesWithoutRequestingAnotherGrant() = runBlocking {
        for (revoked in listOf(false, true)) {
            var online = true
            var grants = 0
            var reads = 0
            var sent = 0
            val waiting = CompletableDeferred<Unit>()
            val callback = Callback()
            val queue = IMSendQueue(this, { online }, {}, onWaiting = { waiting.complete(Unit) },
                elapsedMillis = { 1L }, eligiblePeer = { true }, textRestriction = {
                    grants++
                    online = false
                    IMSendQueue.PeerCheck("network", transientNotice = { error("premature notice") })
                }, restriction = { reads++; IMSendQueue.PeerCheck(null) })
            try {
                queue.enterPeer("c2c_qa")
                queue.submit("c2c_qa", callback, true) { sent++; it.onSuccess() }
                withTimeout(1500) { waiting.await() }
                assertTrue(callback.results.isEmpty())
                assertEquals(0, reads)
                if (revoked) queue.peerProfileChanged("qa", "1:1:deactivated")
                online = true
                repeat(3) { queue.resume() }
                withTimeout(1500) { while (callback.results.isEmpty()) yield() }
                assertEquals(1, grants)
                assertEquals(if (revoked) 0 else 1, reads)
                assertEquals(reads, sent)
                assertEquals(listOf(if (revoked) -1 else 0), callback.results)
            } finally { queue.close() }
        }
    }

    @Test fun handoverWaitsForPermissionServiceAndStopsAfterBoundedReads() = runBlocking {
        for (availableAt in listOf(3, 4, 5)) {
            val recover = availableAt <= 4
            var online = true
            val interrupted = CompletableDeferred<Unit>()
            val callback = Callback()
            var checks = 0
            var sent = 0
            var notices = 0
            val queue = IMSendQueue(this, { online }, {}, restriction = {
                if (++checks == 1) {
                    online = false
                    interrupted.complete(Unit)
                }
                if (checks == availableAt) IMSendQueue.PeerCheck(null)
                else IMSendQueue.PeerCheck("timeout", transientNotice = { notices++ })
            })
            try {
                queue.submit("c2c_qa", callback, true) { sent++; it.onSuccess() }
                withTimeout(1500) { interrupted.await() }
                assertEquals(0, sent)
                online = true
                queue.resume()
                withTimeout(6000) { while (callback.results.isEmpty()) delay(5) }
                assertEquals(minOf(4, availableAt), checks)
                assertEquals(if (recover) 1 else 0, sent)
                assertEquals(if (recover) 0 else 1, notices)
                assertEquals(listOf(if (recover) 0 else -1), callback.results)
            } finally { queue.close() }
        }
    }

    @Test fun transientPeerReadIsBoundedAndBusinessDenialsAreTerminal() = runBlocking {
        for (second in listOf("active", "network", "denied", "timeout")) {
            var reads = 0
            var notices = 0
            var sent = 0
            val callback = Callback()
            val queue = IMSendQueue(this, { true }, {}, timeoutMillis = if (second == "timeout") 100L else 2000L,
                restriction = {
                    if (++reads == 1 || second == "network")
                        IMSendQueue.PeerCheck("network", transientNotice = { notices++ })
                    else IMSendQueue.PeerCheck("blocked".takeIf { second == "denied" })
                })
            try {
                queue.submit("c2c_qa", callback, true) { sent++; it.onSuccess() }
                withTimeout(3000) { while (callback.results.isEmpty()) delay(5) }
                assertEquals(if (second == "timeout") 1 else 2, reads)
                assertEquals(if (second == "network") 1 else 0, notices)
                assertEquals(if (second == "active") 1 else 0, sent)
                assertEquals(listOf(if (second == "active") 0 else -1), callback.results)
            } finally { queue.close() }
        }
    }

    @Test fun deniedOrTimedOutPreflightIsNeverReplayedOnResume() = runBlocking {
        for (denied in listOf(true, false)) {
            var online = true
            var checks = 0
            val callback = Callback()
            val queue = IMSendQueue(this, { online }, {}, timeoutMillis = 100, restriction = {
                checks++
                online = false
                IMSendQueue.PeerCheck("denied".takeIf { denied })
            })
            try {
                queue.submit("c2c_peer", callback, true) { error("no SDK submission") }
                withTimeout(1500) { while (callback.results.isEmpty()) yield() }
                online = true
                queue.resume()
                yield()
                assertEquals(1, checks)
                assertEquals(listOf(-1), callback.results)
            } finally { queue.close() }
        }
    }

    @Test fun reconnectBurstIndependentAcknowledgements() = runBlocking {
        var online = false
        val queue = IMSendQueue(this, { online }, { error("unexpected renew") })
        val calls = mutableListOf<Int>()
        val times = mutableListOf<Long>()
        val callback = Callback()
        try {
            repeat(100) { i ->
                assertTrue(queue.submit("group_burst", callback) { reply ->
                    calls += i
                    times += System.nanoTime()
                    launch {
                        delay(if (i == 0) 10_000L else 10L)
                        reply.onSuccess()
                        reply.onFailure(-1, "late")
                    }
                })
            }
            yield()
            assertTrue(calls.isEmpty())
            online = true
            repeat(3) { queue.resume() }
            withTimeout(30_000) { while (callback.results.size < 100) delay(10) }
            assertEquals((0..99).toList(), calls)
            assertEquals(List(100) { 0 }, callback.results)
            assertTrue(times[1]-times[0] < 5_000_000_000L)
            println("P12 Android second=" + (times[1]-times[0])/1e6 + " last=" + (times.last()-times[0])/1e6)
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
        withTimeout(1000) { while (calls.size < 11) yield() }
        assertEquals((1..10).toList(), calls.filter { it != 11 })
        assertTrue(11 in calls)
        sdk.onSuccess()
        sdk.onFailure(6014, "")
        withTimeout(1000) { while (callback.results.size < 11) yield() }
        assertEquals(11, calls.distinct().size)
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
        val replies = mutableListOf<CompletionHandler>()
        val callback = Callback()
        val queue = IMSendQueue(this, { true }, { error("departed login") })
        repeat(3) { queue.submit("chat", callback) { replies.add(it) } }
        withTimeout(1000) { while (replies.size < 2) yield() }
        queue.close()
        replies.first().onFailure(6014, "")
        replies.last().onSuccess()
        queue.resume()
        yield()
        assertEquals(2, replies.size)
        assertTrue(callback.results.isEmpty())
        assertFalse(queue.submit("chat", callback) { error("logged out") })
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
