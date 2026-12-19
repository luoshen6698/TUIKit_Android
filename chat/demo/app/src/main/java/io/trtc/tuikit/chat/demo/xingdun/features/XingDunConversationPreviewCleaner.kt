package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import android.util.Log
import com.tencent.imsdk.v2.V2TIMConversation
import com.tencent.imsdk.v2.V2TIMConversationResult
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMMessage
import com.tencent.imsdk.v2.V2TIMValueCallback
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import java.util.concurrent.atomic.AtomicBoolean

internal object XingDunConversationPreviewPolicy {
    fun shouldRemoveFromLocalHistory(message: XingDunCustomMessage?): Boolean =
        message?.type == "remote_delete" && message.isControl

    fun shouldSkipInConversationList(message: XingDunCustomMessage?): Boolean =
        message?.isControl == true || message?.type == "auto_delete_config"
}

/**
 * Applies auto-delete control messages and removes only invisible deletion envelopes.
 */
internal object XingDunConversationPreviewCleaner {
    private const val PAGE_SIZE = 100
    private const val TAG = "XDConversationPreview"
    private val scanInFlight = AtomicBoolean(false)

    @Volatile
    private var scannedAccount: String? = null

    fun onRemoteDeleteReceived(
        context: Context,
        conversationID: String,
        values: Map<String, String>,
        controlMessage: V2TIMMessage,
    ) {
        if (conversationID.startsWith("c2c_")) {
            XingDunC2CDeletionSync.onHint(context, conversationID, values, controlMessage)
            return
        }
        if (XingDunGroupDeletionPolicy.group(conversationID) != null) {
            XingDunGroupDeletionSync.onHint(context, conversationID, controlMessage.customElem?.data?.toString(Charsets.UTF_8), controlMessage)
        }
    }

    fun onAutoDeleteConfigurationReceived(
        conversationID: String,
        values: Map<String, String>,
    ) {
        XingDunAutoDeleteRepository.applyRemote(conversationID, values)
    }

    fun cleanupExistingConversationPreviews(context: Context) {
        val account = accountKey() ?: return
        if (scannedAccount == account || !scanInFlight.compareAndSet(false, true)) return
        loadConversationPage(context.applicationContext, account, 0L)
    }

    fun resetAccountState() {
        scannedAccount = null
        scanInFlight.set(false)
    }

    private fun loadConversationPage(context: Context, account: String, nextSequence: Long) {
        V2TIMManager.getConversationManager().getConversationList(
            nextSequence,
            PAGE_SIZE,
            object : V2TIMValueCallback<V2TIMConversationResult> {
                override fun onSuccess(result: V2TIMConversationResult?) {
                    if (accountKey() != account) {
                        scanInFlight.set(false)
                        return
                    }
                    result?.conversationList.orEmpty().forEach { conversation ->
                        cleanupConversation(context, conversation)
                    }
                    if (result != null && !result.isFinished) {
                        loadConversationPage(context, account, result.nextSeq)
                    } else {
                        scannedAccount = account
                        scanInFlight.set(false)
                    }
                }

                override fun onError(code: Int, desc: String?) {
                    scanInFlight.set(false)
                    Log.w(TAG, "Failed to scan conversation previews, code=$code")
                }
            },
        )
    }

    private fun cleanupConversation(context: Context, conversation: V2TIMConversation) {
        val controlMessage = conversation.lastMessage ?: return
        val custom = parse(controlMessage) ?: return
        if (custom.type == "auto_delete_config") {
            XingDunAutoDeleteRepository.applyRemote(conversation.conversationID, custom.values)
            return
        }
        if (!XingDunConversationPreviewPolicy.shouldRemoveFromLocalHistory(custom)) return
        if (conversation.conversationID.startsWith("c2c_")) {
            XingDunC2CDeletionSync.onHint(context, conversation.conversationID, custom.values, controlMessage)
            return
        }
        if (XingDunGroupDeletionPolicy.group(conversation.conversationID) != null) {
            XingDunGroupDeletionSync.onHint(context, conversation.conversationID, controlMessage.customElem?.data?.toString(Charsets.UTF_8), controlMessage)
        }
    }

    private fun parse(message: V2TIMMessage): XingDunCustomMessage? {
        if (message.elemType != V2TIMMessage.V2TIM_ELEM_TYPE_CUSTOM) return null
        val element = message.customElem ?: return null
        return XingDunCustomMessageParser.parse(
            element.data?.toString(Charsets.UTF_8),
            element.description,
        )
    }

    private fun accountKey(): String? = XingDunSessionManager.currentUiSession()?.scopeKey
}
