package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import io.trtc.tuikit.atomicxcore.api.message.MessageListStore
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel

/** Every page, quote target and cached pin is a candidate even if its remote-delete envelope was missed. */
internal class XingDunGroupDeletionController(
    context: Context,
    private val conversationID: String,
    private val scope: CoroutineScope,
    private val store: MessageListStore,
    private val actions: XingDunGroupDeletionActions,
    private val refreshPins: () -> Unit,
    private val onVerificationFailure: (Boolean) -> Unit,
) {
    private val context = context.applicationContext
    private val generation = XingDunSessionManager.currentUiSession()?.authenticationGeneration
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private val checks = XingDunDeletionCandidates(45_000L)
    private val listener: (String) -> Unit = { changed ->
        if (changed == conversationID) updates.trySend(Unit)
    }
    fun start() {
        if (job?.isActive == true) return
        checks.clear()
        XingDunGroupDeletionRepository.addListener(listener)
        job = scope.launch {
            // Keep only the latest SDK snapshot while menu authorization is in flight.
            val menus = GroupMenuRefresh(this) {
                actions.refresh(store.state.messageList.value.toList())
            }
            launch { store.state.messageList.collect { updates.trySend(Unit) } }
            launch {
                for (signal in updates) {
                    // All triggers read the current SDK snapshot. Fold bursts into one pass;
                    // a change while awaiting the server still schedules a trailing pass.
                    delay(24)
                    updates.tryReceive()
                    reconcile()
                    menus.request()
                }
            }
            var nextPinCheck = 0L
            while (isActive && generation != null && generation == XingDunSessionManager.currentUiSession()?.authenticationGeneration) {
                // Reuse the foreground tick for missed pin events. The repository
                // serves a fresh cached page on rapid returns to the conversation.
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= nextPinCheck) {
                    nextPinCheck = now + 120_000L
                    refreshPins()
                }
                updates.trySend(Unit)
                delay(15_000)
            }
        }
    }
    fun retry() { checks.clear(); updates.trySend(Unit) }
    fun invalidateMenu() { actions.invalidate(); updates.trySend(Unit) }
    fun stop() { actions.invalidate(); job?.cancel(); job = null; XingDunGroupDeletionRepository.removeListener(listener) }

    private suspend fun reconcile() {
        if (generation == null || generation != XingDunSessionManager.currentUiSession()?.authenticationGeneration) return
        val messages = store.state.messageList.value.toList()
        val controls = mutableListOf<MessageInfo>()
        val now = System.currentTimeMillis()
        val self = XingDunSessionManager.currentUiSession()?.timUserId ?: return
        val ids = checks.due(messages, self, XingDunPinnedMessageRepository.cachedIDs(conversationID), now, { message ->
            val custom = XingDunCustomMessageParser.parse(message)
            if (custom?.type == "remote_delete") {
                controls.add(message)
                XingDunGroupDeletionSync.onHint(context, conversationID,
                    (message.messagePayload as? io.trtc.tuikit.atomicxcore.api.message.CustomMessagePayload)?.customData)
            }
            if (message.status == MessageStatus.SENDING)
                XingDunGroupDeletionRepository.canDisplay(conversationID, message)
            custom?.isControl == true
        }, { XingDunGroupDeletionRepository.isPending(conversationID, it) })
            .filter(XingDunGroupDeletionPolicy::validMessage)
        if (controls.isNotEmpty()) store.deleteMessages(controls, object : CompletionHandler {
            override fun onSuccess() = Unit
            override fun onFailure(code: Int, desc: String) = Unit
        })
        var failed = false
        for (chunk in ids.chunked(100)) {
            try {
                XingDunGroupDeletionRepository.check(context, conversationID, chunk.toSet())
                checks.verified(chunk, now)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed = true }
            if (generation != XingDunSessionManager.currentUiSession()?.authenticationGeneration) return
        }
        if (generation != XingDunSessionManager.currentUiSession()?.authenticationGeneration) return
        onVerificationFailure(failed)
    }
}

// Lifecycle-owned consumer. A slow request gets only one trailing refresh, never a backlog of pages.
internal class GroupMenuRefresh(scope: CoroutineScope, refresh: suspend () -> Unit) {
    private val requests = Channel<Unit>(Channel.CONFLATED)
    init {
        scope.launch {
            for (signal in requests) refresh()
        }
    }
    fun request() { requests.trySend(Unit) }
}
