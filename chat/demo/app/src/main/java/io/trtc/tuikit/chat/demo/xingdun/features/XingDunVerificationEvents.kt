package io.trtc.tuikit.chat.demo.xingdun.features

import com.tencent.imsdk.v2.V2TIMAdvancedMsgListener
import com.tencent.imsdk.v2.V2TIMFriendApplication
import com.tencent.imsdk.v2.V2TIMFriendInfo
import com.tencent.imsdk.v2.V2TIMFriendshipListener
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMMessage
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunCredentialRecoveryCoordinator
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunIMConnection
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Backend invitations are plain C2C notices, not Tencent join requests. A notification
 * only invalidates counts. Never infer membership or acknowledge an inbox from its text. */
internal object XingDunVerificationEvents {
    const val RECOVERY_MS = 120_000L
    fun isInvitation(text: String?) = text != null && (
        text.contains("邀请你加入群聊“") && text.endsWith("群通知”确认或拒绝。") ||
        text.contains(" invited you to join “") && text.endsWith("Group notifications to accept or decline.")
    )

    fun changes(inbox: Boolean = false): Flow<Unit> = callbackFlow {
        val friends = object : V2TIMFriendshipListener() {
            override fun onFriendApplicationListAdded(items: List<V2TIMFriendApplication>?) { trySend(Unit) }
            override fun onFriendApplicationListDeleted(ids: List<String>?) { trySend(Unit) }
            override fun onFriendApplicationListRead() { if (!inbox) trySend(Unit) }
            override fun onFriendListAdded(items: List<V2TIMFriendInfo>?) { trySend(Unit) }
        }
        val messages = object : V2TIMAdvancedMsgListener() {
            override fun onRecvNewMessage(message: V2TIMMessage?) {
                if (message == null || message.isSelf || !message.groupID.isNullOrEmpty()) return
                if (isInvitation(message.textElem?.text)) trySend(Unit)
            }
        }
        val friendship = V2TIMManager.getFriendshipManager()
        val messenger = V2TIMManager.getMessageManager()
        friendship.addFriendListener(friends)
        messenger.addAdvancedMsgListener(messages)
        if (!inbox) trySend(Unit)
        launch {
            XingDunCredentialRecoveryCoordinator.connection.drop(1).collect {
                if (it == XingDunIMConnection.ONLINE) trySend(Unit)
            }
        }
        launch {
            while (true) {
                delay(RECOVERY_MS)
                trySend(Unit)
            }
        }
        awaitClose {
            friendship.removeFriendListener(friends)
            messenger.removeAdvancedMsgListener(messages)
        }
    }.conflate().onEach { delay(450) }
}
