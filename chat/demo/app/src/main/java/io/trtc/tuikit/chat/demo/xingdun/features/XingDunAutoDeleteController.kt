package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import android.util.Log
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageListStore
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Single-chat cleanup is owned solely by the verified C2C deletion path. */
internal class XingDunAutoDeleteController(
    context: Context,
    private val conversationID: String,
    private val scope: CoroutineScope,
    private val store: MessageListStore,
) {
    private val context = context.applicationContext
    private val account = XingDunSessionManager.currentUiSession()?.let { "${it.sdkAppId}:${it.companyId}:${it.timUserId}" }
    private var job: Job? = null
    @Volatile private var deleting = false

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var nextRefresh = 0L
            while (isActive && sameAccount()) {
                val now = System.currentTimeMillis()
                if (now >= nextRefresh) {
                    try {
                        XingDunAutoDeleteRepository.load(conversationID, force = true)
                        nextRefresh = now + 60_000
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        nextRefresh = now + 5_000
                    }
                }
                removeHiddenControls()
                delay(1_000)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun sameAccount(): Boolean = account != null && account == XingDunSessionManager.currentUiSession()?.let {
        "${it.sdkAppId}:${it.companyId}:${it.timUserId}"
    }

    private fun removeHiddenControls() {
        if (deleting || !sameAccount()) return
        val messages = store.state.messageList.value
        // Control messages may be delivered before this page opens, or arrive through history loading.
        messages.forEach { message ->
            val custom = XingDunCustomMessageParser.parse(message) ?: return@forEach
            when (custom.type) {
                "auto_delete_config" -> XingDunAutoDeleteRepository.applyRemote(conversationID, custom.values)
                "remote_delete" -> if (conversationID.startsWith("group_")) {
                    XingDunGroupDeletionSync.onHint(context, conversationID,
                        (message.messagePayload as? io.trtc.tuikit.atomicxcore.api.message.CustomMessagePayload)?.customData)
                }
            }
        }
        if (XingDunGroupDeletionPolicy.group(conversationID) == null) return
        val hiddenControls = messages.filter { message ->
            XingDunConversationPreviewPolicy.shouldRemoveFromLocalHistory(XingDunCustomMessageParser.parse(message))
        }
        if (hiddenControls.isEmpty()) return
        deleting = true
        store.deleteMessages(hiddenControls, object : CompletionHandler {
            override fun onSuccess() { deleting = false }
            override fun onFailure(code: Int, desc: String) {
                deleting = false
                Log.w("XingDunAutoDelete", "Hidden control cleanup failed; will retry, code=$code")
            }
        })
    }
}
