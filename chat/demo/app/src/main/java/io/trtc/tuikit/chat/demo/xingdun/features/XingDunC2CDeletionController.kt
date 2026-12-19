package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Read-only: the server owns recall. A per-user SDK delete can race its asynchronous REST call.
 * Confirmed markers already invalidate the message list, quotes, search and conversation preview. */
internal class XingDunC2CDeletionController(
    context: Context,
    private val conversationID: String,
    private val scope: CoroutineScope,
    private val history: StateFlow<List<MessageInfo>>,
) {
    private val context = context.applicationContext
    private val account = XingDunSessionManager.currentUiSession()?.scopeKey
    private val mutex = Mutex()
    private var job: Job? = null
    private var nextAttempt = 0L
    private var failures = 0
    private val checks = XingDunDeletionCandidates(60_000L)

    fun start() {
        if (job?.isActive == true || account == null) return
        job = scope.launch {
            mutex.withLock { checks.clear() }
            launch { history.collect { reconcile() } }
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
    }

    private suspend fun reconcile() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val user = XingDunSessionManager.currentUiSession() ?: return@withLock
            if (account != user.scopeKey) return@withLock
            try {
                val messages = history.value.toList()
                val now = System.currentTimeMillis()
                val snapshot = XingDunMessageDisplayScope(user.accountKey, user.authenticationGeneration, user.timUserId)
                val synced = XingDunC2CDeletionSync.ready(snapshot) || XingDunC2CDeletionSync.ensure(snapshot)
                if (snapshot != XingDunC2CDeletionSync.owner()) return@withLock
                val fallback = !synced && now >= nextAttempt && XingDunC2CDeletionSync.allowVisibleCheck(snapshot)
                val pins = if (!fallback) emptySet() else setOfNotNull(XingDunPinnedMessageRepository.directPin(context, conversationID)?.messageId)
                val isControl = { row: MessageInfo ->
                    val custom = XingDunCustomMessageParser.parse(row)
                    if (custom?.type == "remote_delete") {
                        XingDunC2CDeletionSync.onHint(context, conversationID, custom.values)
                    }
                    custom?.isControl == true
                }
                val ids = if (!fallback) {
                    messages.forEach { isControl(it) }
                    emptySet()
                } else checks.due(messages, user.timUserId, pins, now, isControl, { XingDunGroupDeletionRepository.isPending(conversationID, it) })
                    .filter(XingDunC2CDeletionPolicy::validID)
                try {
                    for (chunk in ids.chunked(100)) {
                        XingDunC2CDeletionRepository.check(context, conversationID, chunk.toSet(), visible = true)
                        checks.verified(chunk, now)
                    }
                    if (ids.isNotEmpty() || synced) {
                        failures = 0
                        nextAttempt = 0
                    }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) {
                    nextAttempt = System.currentTimeMillis() + XingDunC2CDeletionDelta.retryDelay(failures++)
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { /* No optimistic deletion; reconnect/history retries the authoritative read. */ }
        }
    }
}
