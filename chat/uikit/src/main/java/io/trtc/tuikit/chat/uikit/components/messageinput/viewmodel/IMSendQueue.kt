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
    private val onWaiting: () -> Unit = {},
) {
    companion object {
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
    private val tails = mutableMapOf<String, Job>()
    private var pending = 0
    private var waitingNotified = false

    suspend fun checkRestriction(conversation: String): String? =
        if (conversation.startsWith("c2c_")) restriction(conversation) else null

    fun checkConnection() { if (lifetime.isActive) ready() }
    fun resume() {
        waitingNotified = false
        changes.value++
    }
    fun close() {
        lifetime.cancel()
        tails.clear()
    }

    fun submit(
        conversation: String,
        callback: CompletionHandler,
        send: (CompletionHandler) -> Unit,
    ): Boolean {
        if (!lifetime.isActive || pending >= 100) {
            callback.onFailure(-1, "Send unavailable")
            return false
        }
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
                val first = attempt(conversation, send)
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
            if (lifetime.isActive) {
                if (result.code == 0) callback.onSuccess() else callback.onFailure(result.code, result.description)
            }
        }
        tails[conversation] = job
        job.invokeOnCompletion {
            pending--
            if (tails[conversation] === job) tails.remove(conversation)
        }
        job.start()
        return true
    }

    private suspend fun attempt(conversation: String, send: (CompletionHandler) -> Unit): Result {
        checkRestriction(conversation)?.let { return Result(-1, it) }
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
