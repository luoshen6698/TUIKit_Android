package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageListStore
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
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

/** Account deltas are shared. Only old tenants and incomplete syncs still need per-page repair. */
internal class XingDunC2CDeletionController(
    context: Context,
    private val conversationID: String,
    private val scope: CoroutineScope,
    private val store: MessageListStore,
) {
    private val context = context.applicationContext
    private val account = XingDunSessionManager.currentUiSession()?.scopeKey
    private val mutex = Mutex()
    private var job: Job? = null
    private val checks = XingDunDeletionCandidates(60_000L)
    private val listener: (String) -> Unit = { changed ->
        if (changed == conversationID && job?.isActive == true) scope.launch { reconcile() }
    }

    fun start() {
        if (job?.isActive == true || account == null) return
        XingDunC2CDeletionRepository.addListener(listener)
        job = scope.launch {
            mutex.withLock { checks.clear() }
            launch { store.state.messageList.collect { reconcile() } }
            while (isActive && account == XingDunSessionManager.currentUiSession()?.scopeKey) {
                delay(60_000)
                val owner = XingDunC2CDeletionSync.owner() ?: break
                if (!XingDunC2CDeletionSync.ready(owner)) reconcile()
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
            val user = XingDunSessionManager.currentUiSession() ?: return@withLock
            if (account != user.scopeKey) return@withLock
            try {
                val messages = store.state.messageList.value.toList()
                val now = System.currentTimeMillis()
                val snapshot = XingDunMessageDisplayScope(user.accountKey, user.authenticationGeneration, user.timUserId)
                val synced = XingDunC2CDeletionSync.ready(snapshot) || XingDunC2CDeletionSync.ensure(snapshot)
                if (snapshot != XingDunC2CDeletionSync.owner()) return@withLock
                val pins = if (synced) emptySet() else setOfNotNull(XingDunPinnedMessageRepository.directPin(context, conversationID)?.messageId)
                val isControl = { row: MessageInfo ->
                    val custom = XingDunCustomMessageParser.parse(row)
                    if (custom?.type == "remote_delete") {
                        XingDunC2CDeletionSync.onHint(context, conversationID, custom.values)
                    }
                    custom?.isControl == true
                }
                val ids = if (synced) {
                    messages.forEach { isControl(it) }
                    emptySet()
                } else checks.due(messages, user.timUserId, pins, now, isControl, { XingDunGroupDeletionRepository.isPending(conversationID, it) })
                    .filter(XingDunC2CDeletionPolicy::validID)
                try {
                    for (chunk in ids.chunked(100)) {
                        XingDunC2CDeletionRepository.check(context, conversationID, chunk.toSet())
                        checks.verified(chunk, now)
                    }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { /* Known tombstones stay hidden while a failed lookup retries. */ }
                if (account != XingDunSessionManager.currentUiSession()?.scopeKey) return@withLock
                val deleted = XingDunC2CDeletionRepository.deletedIDs(context, conversationID)
                val due = messages.filter { it.msgID in deleted }
                if (due.isNotEmpty()) withContext(Dispatchers.Main.immediate) remove@{
                    if (snapshot != XingDunC2CDeletionSync.owner()) return@remove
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
