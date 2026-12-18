package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageListStore
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Every loaded history page and foreground interval is checked, independently of auto-delete settings. */
internal class XingDunC2CDeletionController(
    context: Context,
    private val conversationID: String,
    private val scope: CoroutineScope,
    private val store: MessageListStore,
) {
    private val context = context.applicationContext
    private val account = XingDunC2CDeletionRepository.accountKey()
    private val mutex = Mutex()
    private var job: Job? = null
    private val checkedAt = mutableMapOf<String, Long>()
    private val listener: (String) -> Unit = { changed ->
        if (changed == conversationID && job?.isActive == true) scope.launch { reconcile() }
    }

    fun start() {
        if (job?.isActive == true || account == null) return
        XingDunC2CDeletionRepository.addListener(listener)
        job = scope.launch {
            withContext(Dispatchers.IO) { mutex.withLock { checkedAt.clear() } }
            launch { store.state.messageList.collect { reconcile() } }
            while (isActive && account == withContext(Dispatchers.IO) { XingDunC2CDeletionRepository.accountKey() }) {
                reconcile()
                delay(15_000)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        XingDunC2CDeletionRepository.removeListener(listener)
    }

    private suspend fun reconcile() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (account != XingDunC2CDeletionRepository.accountKey()) return@withLock
            try {
                val messages = store.state.messageList.value.toList()
                val now = System.currentTimeMillis()
                val known = XingDunC2CDeletionRepository.deletedIDs(context, conversationID)
                val candidates = SearchMessageVisibility.candidateIDs(messages) +
                    listOfNotNull(XingDunPinnedMessageRepository.directPin(context, conversationID)?.messageId)
                val ids = candidates.filter(XingDunC2CDeletionPolicy::validID)
                    .filter { it !in known && (checkedAt[it]?.let { time -> now - time !in 0L until 60_000L } ?: true) }.toSet()
                try {
                    for (chunk in ids.chunked(100)) {
                        XingDunC2CDeletionRepository.check(context, conversationID, chunk.toSet())
                        chunk.forEach { checkedAt[it] = now }
                    }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { /* Known tombstones stay hidden while a failed lookup retries. */ }
                if (account != XingDunC2CDeletionRepository.accountKey()) return@withLock
                val deleted = XingDunC2CDeletionRepository.deletedIDs(context, conversationID)
                val due = messages.filter { it.msgID in deleted }
                if (due.isNotEmpty()) withContext(Dispatchers.Main.immediate) {
                    suspendCancellableCoroutine<Unit> { continuation ->
                        store.deleteMessages(due, object : CompletionHandler {
                            override fun onSuccess() { if (continuation.isActive) continuation.resume(Unit) }
                            override fun onFailure(code: Int, desc: String) { if (continuation.isActive) continuation.resume(Unit) }
                        })
                    }
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { /* No optimistic deletion; reconnect/history retries the authoritative read. */ }
        }
    }
}
