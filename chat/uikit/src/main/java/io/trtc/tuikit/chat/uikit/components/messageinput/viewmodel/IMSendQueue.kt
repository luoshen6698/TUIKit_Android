package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageInputStore
import io.trtc.tuikit.atomicxcore.api.message.SendMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.SendMessageOption
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Main-thread, one instance per login. Each conversation waits for its previous SDK result. */
class IMSendQueue(
    parent: CoroutineScope,
    private val ready: () -> Boolean,
    private val recover: (Int) -> Unit,
    private val timeoutMillis: Long = 120_000,
    private val restriction: suspend (String) -> String? = { null },
    private val groupRestriction: suspend (String) -> String? = { null },
    private val timing: (String, Long) -> Unit = { _, _ -> },
    private val onWaiting: () -> Unit = {},
    private val cachedGroupMemberRestriction: suspend (String) -> String? = { null },
    private val forwardRestriction: (suspend (List<String>) -> String?)? = null,
) {
    companion object {
        @Volatile var current: IMSendQueue? = null
            private set

        fun sendChecked(conversation: String, payload: SendMessagePayload, option: SendMessageOption, callback: CompletionHandler) {
            val queue = current ?: return callback.onFailure(-1, "Session unavailable")
            queue.submit(conversation, callback, payload is SendMessagePayload.TextSendMessagePayload) { MessageInputStore.create(conversation).sendMessage(payload, option, it) }
        }

        fun bind(queue: IMSendQueue?) {
            current?.close()
            current = queue
        }
    }

    private val lifetime = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    private val changes = MutableStateFlow(0L)
    private val tails = mutableMapOf<String, Job>()
    private var pending = 0
    private var waitingNotified = false

    // One check covers only text tasks already waiting for this peer at the start of the
    // check. An upload, a retry or a later submission can never borrow this confirmation.
    private data class TextBatch(val lastTicket: Long, val checkedAt: Long)
    private var ticket = 0L
    private var peerRevision = 0L
    private val batches = mutableMapOf<String, TextBatch>()

    fun invalidatePeers() {
        peerRevision++
        batches.clear()
    }

    private suspend fun checkPeer(conversation: String, textTicket: Long?): String? {
        if (textTicket != null) {
            val batch = batches[conversation]
            if (batch != null && textTicket <= batch.lastTicket &&
                System.nanoTime() - batch.checkedAt in 0L until 1_000_000_000L) return null
        }
        batches.remove(conversation)
        while (true) {
            val revision = peerRevision
            val last = ticket
            val result = restriction(conversation)
            if (revision != peerRevision) continue
            if (result == null && textTicket != null && textTicket < last) {
                batches[conversation] = TextBatch(last, System.nanoTime())
            }
            return result
        }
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
    suspend fun checkForwardTargets(targets: List<String>): String? {
        val (peers, groups) = targets.distinct().partition { it.startsWith("c2c_") }
        while (lifetime.isActive) {
            val versions = groups.associateWith { groupVersions[it] }
            for (group in groups) checkRestriction(group)?.let { return it }
            val revision = peerRevision
            val responses = coroutineScope {
                peers.chunked(32).map { batch ->
                    async {
                        val error = if (batch.size > 1 && forwardRestriction != null) forwardRestriction.invoke(batch)
                            else batch.firstNotNullOfOrNull { checkPeer(it, null) }
                        error to System.nanoTime()
                    }
                }.awaitAll()
            }
            if (!lifetime.isActive) break
            if (revision != peerRevision || groups.any { versions[it] != groupVersions[it] }) continue
            val now = System.nanoTime()
            if (responses.any { now - it.second !in 0L until 1_000_000_000L }) break
            return responses.firstNotNullOfOrNull { it.first }
        }
        return "" // Caller presents its localized session-change error.
    }

    suspend fun checkRestriction(conversation: String): String? {
        if (conversation.startsWith("c2c_")) return checkPeer(conversation, null)
        if (!conversation.startsWith("group_")) return null
        while (true) {
            val version = groupVersions[conversation]
            val grant = ordinaryGrant?.takeIf { (id, time) ->
                conversation == id && System.nanoTime() - time in 0L until 5_000_000_000L
            }
            if (grant != null) {
                // A prior group-level grant never grants an individual permission to speak.
                val reason = cachedGroupMemberRestriction(conversation)
                if (version != groupVersions[conversation] || ordinaryGrant !== grant) continue
                if (reason != null) ordinaryGrant = null
                return reason
            }
            val result = groupRestriction(conversation)
            if (version == groupVersions[conversation]) return result
        }
    }

    fun checkConnection() { if (lifetime.isActive) ready() }
    fun resume() {
        invalidatePeers()
        ordinaryGrant = null
        waitingNotified = false
        changes.value++
    }
    fun close() {
        lifetime.cancel()
        invalidatePeers()
        tails.clear()
    }

    fun submit(
        conversation: String,
        callback: CompletionHandler,
        textOnly: Boolean = false,
        send: (CompletionHandler) -> Unit,
    ): Boolean {
        if (!lifetime.isActive || pending >= 100) {
            callback.onFailure(-1, "Send unavailable")
            return false
        }
        val queued = System.nanoTime()
        val textTicket = if (textOnly && conversation.startsWith("c2c_")) ++ticket else null
        val previous = tails[conversation]
        pending++
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = withTimeoutOrNull(timeoutMillis) {
                previous?.join()
                changes.first {
                    val canSend = ready()
                    if (!canSend && !waitingNotified) {
                        waitingNotified = true
                        onWaiting()
                    }
                    canSend
                }
                timing("queue", System.nanoTime() - queued)
                val first = attempt(conversation, send, textTicket)
                if (first.code in AUTH_FAILURES) {
                    val revision = changes.value
                    recover(first.code)
                    // Only an explicit rejection can be replayed. Never replay a lost acknowledgement.
                    if (first.code != KICKED) {
                        changes.first { it != revision && ready() }
                        val retry = attempt(conversation, send)
                        if (retry.code in AUTH_FAILURES) recover(retry.code)
                        return@withTimeoutOrNull retry
                    }
                }
                first
            } ?: Result(-1, "Send timed out")
            if (result.code != 0) batches.remove(conversation)
            if (lifetime.isActive) {
                if (result.code == 0) callback.onSuccess() else callback.onFailure(result.code, result.description)
            }
        }
        tails[conversation] = job
        job.invokeOnCompletion {
            pending--
            if (tails[conversation] === job) {
                tails.remove(conversation)
                batches.remove(conversation)
            }
        }
        job.start()
        return true
    }

    private suspend fun attempt(conversation: String, send: (CompletionHandler) -> Unit, textTicket: Long? = null): Result {
        val start = System.nanoTime()
        val reason = try {
            if (textTicket != null) checkPeer(conversation, textTicket) else checkRestriction(conversation)
        } finally {
            timing("preflight", System.nanoTime() - start)
        }
        if (reason != null) return Result(-1, reason)
        if (!lifetime.isActive || !ready()) return Result(-1, "Session unavailable")
        val reply = CompletableDeferred<Result>()
        try {
            send(object : CompletionHandler {
                override fun onSuccess() { reply.complete(Result(0, "")) }
                override fun onFailure(code: Int, desc: String) { reply.complete(Result(code, desc)) }
            })
        } catch (_: RuntimeException) {
            reply.complete(Result(-1, "Send failed"))
        }
        return reply.await()
    }

    private data class Result(val code: Int, val description: String)
}

private const val KICKED = 6208
private val AUTH_FAILURES = setOf(6014, 6026, 6206, KICKED, 70001, 7501)
