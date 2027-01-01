package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import com.tencent.imsdk.BaseConstants
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageInputStore
import io.trtc.tuikit.atomicxcore.api.message.SendMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.SendMessageOption
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Main-thread, one instance per login. SDK admissions are ordered and acknowledgements are bounded. */
class IMSendQueue(
    parent: CoroutineScope,
    private val ready: () -> Boolean,
    private val recover: (Int) -> Unit,
    private val timeoutMillis: Long = 120_000,
    private val restriction: suspend (String) -> PeerCheck = { PeerCheck(null) },
    private val groupRestriction: suspend (String) -> String? = { null },
    private val timing: (String, Long) -> Unit = { _, _ -> },
    private val onWaiting: () -> Unit = {},
    private val cachedGroupMemberRestriction: suspend (String) -> String? = { null },
    private val forwardRestriction: (suspend (List<String>) -> String?)? = null,
    private val textRestriction: (suspend (String) -> PeerCheck)? = null,
    private val eligiblePeer: (String) -> Boolean = { false },
    private val elapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val acknowledge: suspend (Proof) -> Unit = {},
    private val onGroupDenied: ((String) -> Unit)? = null,
    private val outgoingRequest: suspend (String) -> Boolean = { false },
) {
    // Never include the in-memory proof in generated toString / diagnostics.
    class Proof(val id: String, val key: String) {
        init { require(id.matches(Regex("[a-f0-9]{32}")) && key.matches(Regex("[a-f0-9]{64}"))) }
    }
    // Only a failed read may defer its notice for one retry. A denial is always final.
    data class PeerCheck(val reason: String?, val windowMillis: Long? = null, val reasonShown: Boolean = false,
                         val proof: Proof? = null, val transientNotice: (() -> Unit)? = null) {
        init { require(transientNotice == null || (reason != null && !reasonShown && proof == null && windowMillis == null)) }
    }

    companion object {
        private val inactive = Regex("1:(?:0|[1-9][0-9]{0,19}):(?:unavailable|deactivated)")
        internal fun rejectionHint(conversation: String, code: Int): Int? {
            if (!conversation.startsWith("c2c_")) return null
            return when (code) {
                BaseConstants.ERR_SVR_MSG_IN_PEER_BLACKLIST -> R.string.message_input_peer_rejected
                BaseConstants.ERR_SVR_MSG_BOTH_NOT_FRIEND,
                BaseConstants.ERR_SVR_MSG_NOT_PEER_FRIEND,
                BaseConstants.ERR_SVR_MSG_NOT_SELF_FRIEND -> R.string.message_input_friend_required
                BaseConstants.ERR_SVR_MSG_SHUTUP_DENY -> R.string.chat_direct_muted
                BaseConstants.ERR_SVR_MSG_INVALID_ID,
                BaseConstants.ERR_SVR_MSG_PUSH_DENY -> R.string.message_input_chat_restricted
                else -> null
            }
        }

        @Volatile var current: IMSendQueue? = null
            private set

        fun sendChecked(conversation: String, payload: SendMessagePayload, option: SendMessageOption, callback: CompletionHandler) {
            val queue = current ?: return callback.onFailure(-1, "Session unavailable")
            queue.submit(conversation, callback) { MessageInputStore.create(conversation).sendMessage(payload, option, it) }
        }

        fun bind(queue: IMSendQueue?) {
            current?.close()
            current = queue
        }
    }

    private val lifetime = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    private val changes = MutableStateFlow(0L)
    private var reconnectRevision = 0L
    private class Conversation {
        val submission = Mutex()
        val slots = Semaphore(2)
        var pending = 0
    }
    private val accountSlots = Semaphore(3)
    private val conversations = mutableMapOf<String, Conversation>()
    internal val size get() = pending

    // Main-thread snapshot for the update dialog. File preparation and retries can
    // finish on SDK/IO threads. Neither contributes to the queue's admission limit.
    private val transfers = AtomicInteger()
    val outgoingStatusUnavailable: Boolean
        get() = !lifetime.isActive || texts?.recoveryFailed == true
    val hasOutgoingWork: Boolean
        get() = pending > 0 || transfers.get() > 0 || texts?.hasWork == true

    internal fun startTransfer(): () -> Unit {
        transfers.incrementAndGet()
        return { transfers.decrementAndGet() }
    }

    internal fun trackPreparation(job: Job) {
        val finish = startTransfer()
        job.invokeOnCompletion { finish() }
    }

    internal var uploads: InterruptedFileUploads? = null
        private set
    internal fun connected() = lifetime.isActive && current === this && ready()
    internal var texts: PlainTextDelivery? = null
        private set

    fun enableTextRecovery(context: android.content.Context, namespace: String, currentLogin: () -> Boolean,
                           failure: () -> Unit) {
        check(texts == null)
        val ownsLogin = { lifetime.isActive && current === this && currentLogin() }
        texts = PlainTextDelivery(scope, this, TextOutbox(context, namespace), ownsLogin, failure)
        uploads = InterruptedFileUploads(context, namespace, scope, ownsLogin)
    }

    fun reviewUnconfirmed(conversation: String, show: (String, () -> Unit) -> Unit) {
        texts?.review(conversation, show)
    }

    private var pending = 0
    private var waitingNotified = false

    // A legacy response covers only the text tasks waiting when that request started.
    private data class TextBatch(val lastTicket: Long, val checkedAt: Long)
    private data class TextTicket(val number: Long, val revision: Long?) {
        fun withoutGrant() = copy(revision = null)
    }
    private class Window(val conversation: String, val started: Long, val duration: Long, val proof: Proof?) {
        fun valid(now: Long) = now - started in 0L until duration
        var inFlight = 0
        var revoked = false
    }
    private var ticket = 0L
    private var peerRevision = 0L
    private val batches = mutableMapOf<String, TextBatch>()
    private val checkingPeers = mutableListOf<List<String>>()
    private var foregroundPeer: String? = null
    private var window: Window? = null

    // Inactive grants are only kept to answer a subsequent revoke. Never restore a window from this map.
    private val issued = linkedMapOf<String, Window>()
    private val revoked = linkedMapOf<String, Long>()
    private var discardedBefore = -1L
    private val cancelledThrough = mutableMapOf<String, Long>()
    private var expiry: Job? = null
    private var expiresAt = Long.MAX_VALUE

    private fun prune(now: Long) {
        issued.entries.removeAll { !it.value.valid(now) }
        revoked.entries.removeAll { now - it.value !in 0L until 60_000L }
        if (window?.valid(now) == false) window = null
    }

    private fun scheduleExpiry(grant: Window) {
        if (expiry?.isActive == true && expiresAt <= grant.started + grant.duration) return
        expiry?.cancel()
        expiry = scope.launch {
            while (issued.isNotEmpty()) {
                expiresAt = issued.values.minOf { it.started + it.duration }
                delay((expiresAt - elapsedMillis()).coerceAtLeast(1L))
                prune(elapsedMillis())
            }
        }
    }

    fun revoke(id: String) {
        if (!lifetime.isActive) return
        val now = elapsedMillis()
        prune(now)
        if (id in revoked) return
        // The SDK control may beat the HTTP reply. If flooded, refuse any outstanding
        // reply old enough to refer to an evicted revocation rather than accept it.
        if (revoked.size >= 128) discardedBefore = revoked.remove(revoked.keys.first())!!
        revoked[id] = now
        issued[id]?.let { cancelGrant(it, window === it || it.inFlight > 0) }
    }

    private fun cancelGrant(grant: Window, stopQueued: Boolean) {
        grant.revoked = true
        if (window === grant) invalidatePeers()
        if (stopQueued && grant.conversation in conversations) {
            cancelledThrough[grant.conversation] = ticket
        }
        if (grant.inFlight == 0) acknowledgeGrant(grant)
    }

    private fun acknowledgeGrant(grant: Window) {
        val proof = grant.proof ?: return
        if (issued.remove(proof.id) !== grant || !grant.valid(elapsedMillis())) return
        scope.launch { acknowledge(proof) }
    }

    private fun cancelled(conversation: String, text: TextTicket?): Boolean =
        text != null && text.number <= (cancelledThrough[conversation] ?: 0L)

    // Display only. Never consult discovery to authorize, retry or cancel a send.
    internal suspend fun pendingFriendRequest(conversation: String): Boolean {
        if (!conversation.startsWith("c2c_") || !lifetime.isActive) return false
        val revision = peerRevision
        val pending = try {
            withTimeoutOrNull(2_000) { outgoingRequest(conversation) } == true
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
        return pending && revision == peerRevision && lifetime.isActive
    }

    internal suspend fun failureHint(conversation: String, code: Int): Int? {
        val hint = rejectionHint(conversation, code)
        return if (hint == R.string.message_input_friend_required && pendingFriendRequest(conversation))
            R.string.message_input_friend_pending else hint
    }

    fun enterPeer(conversation: String) {
        invalidatePeers()
        foregroundPeer = conversation
    }

    fun leavePeer(conversation: String) {
        if (conversation == foregroundPeer) {
            foregroundPeer = null
            invalidatePeers()
        }
    }

    // An XYFState notification (even sparse, malformed or out of order) can only
    // revoke the window. Never accept profile data as proof of permission.
    fun peerProfileChanged(userId: String?, accountState: String? = null) {
        val id = "c2c_$userId"
        if (accountState != null && inactive.matches(accountState)) {
            conversations.keys.filter { it.startsWith("c2c_") && (userId.isNullOrBlank() || id == it) }
                .forEach { cancelledThrough[it] = ticket }
        }
        if (userId.isNullOrBlank() || id == foregroundPeer || id in conversations || checkingPeers.any { id in it }) invalidatePeers()
    }

    // Manual retries and forward selections run outside the normal conversation conversations.
    private suspend fun watching(peers: List<String>, check: suspend () -> String?): String? {
        checkingPeers.add(peers)
        return try { check() } finally { checkingPeers.remove(peers) }
    }

    fun invalidatePeers() {
        peerRevision++
        window = null
        batches.clear()
    }

    private suspend fun checkPeer(conversation: String, textTicket: TextTicket?, sending: Boolean = false): PeerCheck {
        if (cancelled(conversation, textTicket)) return PeerCheck("")
        val continuous = textTicket != null && textTicket.revision == peerRevision
        val request = textRestriction?.takeIf { continuous && foregroundPeer == conversation && eligiblePeer(conversation) }
        if (window?.conversation == conversation) {
            if (request != null && window?.valid(elapsedMillis()) == true) return PeerCheck(null)
            window = null
        }
        if (textTicket != null && continuous) {
            val batch = batches[conversation]
            if (batch != null && textTicket.number <= batch.lastTicket &&
                System.nanoTime() - batch.checkedAt in 0L until 1_000_000_000L) return PeerCheck(null)
        }
        batches.remove(conversation)
        while (lifetime.isActive) {
            // A reconnect can invalidate the authorization while the HTTP read is in flight.
            if (sending) awaitReady()
            if (cancelled(conversation, textTicket)) return PeerCheck("")
            val revision = peerRevision
            val last = ticket
            val leaseCheck = request?.takeIf { textTicket?.revision == revision }
            val start = if (leaseCheck != null) elapsedMillis() else 0L
            val result = leaseCheck?.invoke(conversation) ?: restriction(conversation)
            if (!sending && lifetime.isActive) result.transientNotice?.invoke()
            if (result.reason != null) return result
            if (!lifetime.isActive) return PeerCheck("")
            val duration = result.windowMillis
            if (leaseCheck != null && duration != null) {
                val now = elapsedMillis()
                val grant = Window(conversation, start, duration, result.proof)
                if (duration !in 1L..60_000L || !grant.valid(now)) return PeerCheck("")
                if (duration > 5000L) {
                    val proof = grant.proof ?: return PeerCheck("")
                    prune(now)
                    if (proof.id in issued || start <= discardedBefore) return PeerCheck("")
                    issued[proof.id] = grant
                    if (proof.id in revoked) {
                        cancelGrant(grant, true)
                        return PeerCheck("")
                    }
                    scheduleExpiry(grant)
                }
                if (cancelled(conversation, textTicket)) return PeerCheck("")
                if (revision != peerRevision) continue
                window = grant
            } else if (cancelled(conversation, textTicket)) return PeerCheck("")
            else if (revision != peerRevision) continue
            else if (textTicket != null && textTicket.revision == revision && textTicket.number < last) {
                batches[conversation] = TextBatch(last, System.nanoTime())
            }
            return result
        }
        return PeerCheck("")
    }

    private val groupVersions = mutableMapOf<String, Long>()
    // Owned by this login. Only a foreground chat with active group listeners can seed this.
    private var ordinaryGrant: Pair<String, Long>? = null
    fun confirmOrdinaryGroup(conversation: String, started: Long) {
        ordinaryGrant = conversation to started
    }
    fun invalidateGroup(conversation: String) {
        if (ordinaryGrant?.first == conversation) ordinaryGrant = null
        groupVersions[conversation] = (groupVersions[conversation] ?: 0L) + 1
    }

    /** Check a single explicit forwarding selection. Group checks and source reads precede peer authorization. */
    suspend fun checkForwardTargets(targets: List<String>): String? = watching(targets) { checkSelection(targets) }

    private suspend fun checkSelection(targets: List<String>): String? {
        val (peers, groups) = targets.distinct().partition { it.startsWith("c2c_") }
        if (peers.isNotEmpty()) invalidatePeers()
        while (lifetime.isActive) {
            val versions = groups.associateWith { groupVersions[it] }
            for (group in groups) checkRestriction(group)?.let { return it }
            val revision = peerRevision
            val responses = coroutineScope {
                peers.chunked(32).map { batch ->
                    async {
                        val error = if (batch.size > 1 && forwardRestriction != null) forwardRestriction.invoke(batch)
                            else batch.firstNotNullOfOrNull { checkPeer(it, null).reason }
                        error to System.nanoTime()
                    }
                }.awaitAll()
            }
            if (!lifetime.isActive) break
            responses.firstNotNullOfOrNull { it.first }?.let { return it }
            if (revision != peerRevision || groups.any { versions[it] != groupVersions[it] }) continue
            val now = System.nanoTime()
            if (responses.any { now - it.second !in 0L until 1_000_000_000L }) break
            return null
        }
        return "" // Caller presents its localized session-change error.
    }

    suspend fun checkRestriction(conversation: String): String? = checkRestriction(conversation, sending = false)

    private suspend fun checkRestriction(conversation: String, sending: Boolean): String? {
        if (conversation.startsWith("c2c_")) return watching(listOf(conversation)) { checkPeer(conversation, null).reason }
        if (!conversation.startsWith("group_")) return null
        while (true) {
            if (sending) awaitReady()
            val connection = reconnectRevision
            val version = groupVersions[conversation]
            val grant = ordinaryGrant?.takeIf { (id, time) ->
                conversation == id && System.nanoTime() - time in 0L until 5_000_000_000L
            }
            if (grant != null) {
                // A prior group-level grant never grants an individual permission to speak.
                val reason = cachedGroupMemberRestriction(conversation)
                if (reason != null) {
                    if (ordinaryGrant === grant) ordinaryGrant = null
                    return reason
                }
                if (version != groupVersions[conversation] || ordinaryGrant !== grant) continue
                return null
            }
            val result = groupRestriction(conversation)
            if (result != null || (version == groupVersions[conversation] && connection == reconnectRevision)) return result
        }
    }

    fun checkConnection() { if (lifetime.isActive) ready() }
    // A healthy periodic wakeup is not a reconnect or a new authorization.
    fun wakeWaitingSends() {
        ordinaryGrant = null
        waitingNotified = false
        changes.value++
        uploads?.wake()
    }
    fun resume() {
        reconnectRevision++
        invalidatePeers()
        wakeWaitingSends()
    }
    private suspend fun awaitReady() {
        currentCoroutineContext().ensureActive()
        if (ready()) return
        if (!waitingNotified) {
            waitingNotified = true
            onWaiting()
        }
        changes.first { ready() }
    }
    fun close() {
        texts?.clearPreviews()
        lifetime.cancel()
        foregroundPeer = null
        invalidatePeers()
        issued.clear()
        revoked.clear()
        cancelledThrough.clear()
        conversations.clear()
    }

    fun submit(
        conversation: String,
        callback: CompletionHandler,
        textOnly: Boolean = false,
        failureOnlyShowsNotice: Boolean = false,
        onNoticeHandled: (() -> Unit)? = null,
        onLateSuccess: (() -> Unit)? = null,
        savedAtMillis: Long? = null,
        send: (CompletionHandler) -> Unit,
    ): Boolean {
        if (!lifetime.isActive || pending >= 100) {
            callback.onFailure(-1, "Send unavailable")
            return false
        }
        val queued = System.nanoTime()
        val queuedConnection = reconnectRevision
        val textTicket = if (textOnly && conversation.startsWith("c2c_") && ready())
            TextTicket(++ticket, peerRevision) else null
        val lane = conversations.getOrPut(conversation) { Conversation() }
        lane.pending++
        pending++
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var lastSubmission: CompletableDeferred<Result>? = null
            // Durable drafts may wait offline for the remaining journal lifetime,
            // without occupying upload slots or extending the SDK ACK timeout.
            val waitBudget = savedAtMillis?.let {
                val age = System.currentTimeMillis() - it
                if (age in 0..86_400_000L) 86_400_000L - age else 0L
            } ?: timeoutMillis
            val completed = withTimeoutOrNull(waitBudget) {
                // Serialize permission checks up to actual SDK submission. Keep
                // the two capacity permits until the callback or the timeout.
                lane.submission.lock()
                var locked = true
                fun releaseSubmission() {
                    if (locked) {
                        locked = false
                        lane.submission.unlock()
                    }
                }
                try {
                    if (savedAtMillis != null) awaitReady()
                    withTimeoutOrNull(timeoutMillis) sendAttempt@{
                        lane.slots.withPermit {
                            accountSlots.withPermit {
                                awaitReady()
                                timing("queue", System.nanoTime() - queued)
                                val first = attempt(conversation, send, textTicket, ::releaseSubmission,
                                    queuedConnection) { lastSubmission = it }
                                if (first.code in AUTH_FAILURES) {
                                    val revision = changes.value
                                    recover(first.code)
                                    // Only an explicit rejection can be replayed. Never replay a lost acknowledgement.
                                    if (first.code != KICKED) {
                                        changes.first { it != revision && ready() }
                                        if (cancelled(conversation, textTicket)) return@sendAttempt first
                                        // Keep the cancellation ticket but never reuse or issue a grant on replay.
                                        val retry = attempt(conversation, send, textTicket?.withoutGrant()) { lastSubmission = it }
                                        if (retry.code in AUTH_FAILURES) recover(retry.code)
                                        return@sendAttempt retry
                                    }
                                }
                                first
                            }
                        }
                    }
                } finally { releaseSubmission() }
            }
            val result = completed ?: Result(-1,
                if (lastSubmission == null) "Send timed out"
                else "Send result unconfirmed")
            if (result.code != 0 && conversation.startsWith("c2c_")) invalidatePeers()
            if (lifetime.isActive) {
                if (result.code == 0) callback.onSuccess()
                else if (result.reasonShown && onNoticeHandled != null) onNoticeHandled()
                else if (!failureOnlyShowsNotice || !result.reasonShown) callback.onFailure(result.code, result.description)
                // This callback belongs to a single SDK submission. Never re-enqueue or
                // call the UI failure/success callback twice when its acknowledgement is late.
                if (completed == null && onLateSuccess != null) lastSubmission?.let { reply ->
                    reply.invokeOnCompletion { cause ->
                        if (cause == null) scope.launch {
                            if (reply.await().code == 0) onLateSuccess()
                        }
                    }
                }
            }
        }
        job.invokeOnCompletion {
            pending--
            if (--lane.pending == 0 && conversations[conversation] === lane) {
                conversations.remove(conversation)
                batches.remove(conversation)
                cancelledThrough.remove(conversation)
            }
        }
        job.start()
        return true
    }

    private suspend fun attempt(conversation: String, send: (CompletionHandler) -> Unit, textTicket: TextTicket? = null,
                                submitted: () -> Unit = {}, queuedConnection: Long = reconnectRevision,
                                observe: (CompletableDeferred<Result>) -> Unit): Result {
        // A preflight may be interrupted before the SDK call. Keep the original
        // admission order and timeout, and never reuse or request a grant on retry.
        var readRetries = 0
        var retriedHandover = false
        var authorization = textTicket
        while (true) {
            val connection = reconnectRevision
            val start = System.nanoTime()
            var revision: Long
            val check = try {
                val decision = if (conversation.startsWith("c2c_")) checkPeer(conversation, authorization, sending = true)
                    else PeerCheck(checkRestriction(conversation, sending = true))
                revision = peerRevision
                decision
            } finally {
                timing("preflight", System.nanoTime() - start)
            }
            if (check.reason != null && check.transientNotice == null) {
                // The group check returns a locally translated denial, never an SDK description.
                val show = onGroupDenied?.takeIf { conversation.startsWith("group_") && check.reason.isNotBlank() }
                show?.invoke(check.reason)
                return Result(-1, check.reason, check.reasonShown || show != null)
            }
            if (!lifetime.isActive || cancelled(conversation, textTicket)) return Result(-1, "Session unavailable")
            if (check.transientNotice != null) {
                currentCoroutineContext().ensureActive()
                // One interrupted read may wait for the new transport. For delayed
                // connectivity after a handover, allow one extra backed-off read.
                // Only read-only checks are repeated, within the original send timeout.
                val interrupted = !ready() || connection != reconnectRevision
                val recovering = retriedHandover || queuedConnection != reconnectRevision
                when {
                    interrupted && !retriedHandover -> retriedHandover = true
                    readRetries == 0 -> {
                        readRetries++
                        delay(500)
                    }
                    recovering && readRetries == 1 -> {
                        readRetries++
                        delay(2_000)
                    }
                    else -> {
                        check.transientNotice.invoke()
                        return Result(-1, check.reason.orEmpty(), reasonShown = true)
                    }
                }
                authorization = textTicket?.withoutGrant()
                awaitReady()
                continue
            }
            if (ready()) {
                if (conversation.startsWith("c2c_") && revision != peerRevision) return Result(-1, "Session unavailable")
                break
            }
            invalidatePeers()
            ordinaryGrant = null
            awaitReady()
        }
        val grant = window?.takeIf { it.conversation == conversation }
        if (conversation.startsWith("c2c_")) {
            if (grant != null && (!eligiblePeer(conversation) || !grant.valid(elapsedMillis()) || grant.revoked) ||
                cancelled(conversation, textTicket)) {
                return Result(-1, "Authorization expired")
            }
        }
        currentCoroutineContext().ensureActive()
        val sdkStarted = System.nanoTime()
        val reply = CompletableDeferred<Result>()
        observe(reply)
        if (grant != null) grant.inFlight++
        try {
            send(object : CompletionHandler {
                override fun onSuccess() { reply.complete(Result(0, "")) }
                override fun onFailure(code: Int, desc: String) { reply.complete(Result(code, desc)) }
            })
        } catch (_: RuntimeException) {
            reply.complete(Result(-1, "Send failed"))
        }
        // Immediate login rejections must enter recovery before admitting the next item.
        if (!reply.isCompleted) submitted()
        val result = try { reply.await() } finally {
            timing(if (reply.isCompleted) "sdk-result" else "sdk-interrupted", System.nanoTime() - sdkStarted)
        }
        // A lost SDK result leaves expiry to the server. Never claim to have stopped an in-flight send.
        if (grant != null) {
            grant.inFlight--
            if (grant.revoked && grant.inFlight == 0) acknowledgeGrant(grant)
        }
        return result
    }

    private data class Result(val code: Int, val description: String, val reasonShown: Boolean = false)
}

private const val KICKED = 6208
private val AUTH_FAILURES = setOf(6014, 6026, 6206, KICKED, 70001, 7501)
