package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.chat.demo.xingdun.network.communicationError
import android.app.Activity
import android.os.SystemClock
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The menu uses a recent server decision; deletion rechecks current authority. */
internal class XingDunGroupDeletionActions(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val conversationID: String,
) {
    private var permissions = XingDunGroupDeletionMenuPermissions(SystemClock::elapsedRealtime)
    private val generation = XingDunSessionManager.currentUiSession()?.authenticationGeneration
    private var confirming: String? = null
    private val active = mutableSetOf<String>()
    private fun currentUser(): String? {
        if (generation == null || activity.isDestroyed) return null
        return XingDunSessionManager.currentUiSession()?.takeIf { it.authenticationGeneration == generation }?.timUserId
    }

    private fun isCurrent() = currentUser() != null

    fun invalidate() {
        permissions = XingDunGroupDeletionMenuPermissions(SystemClock::elapsedRealtime)
    }

    suspend fun refresh(messages: List<MessageInfo>, force: Boolean = false) {
        val self = currentUser() ?: return
        val original = permissions
        val senders = messages.filter { eligible(it, self) }.map { it.from.userID }
            .filter { it != self && XingDunGroupDeletionPolicy.validSender(it) }
            .filter { force || permissions.needsRefresh(it) }.toSet()
        for (chunk in senders.chunked(100)) {
            val ids = chunk.toSet()
            try {
                val allowed = XingDunGroupDeletionRepository.allowed(activity, conversationID, ids)
                if (!isCurrent() || original !== permissions) return
                permissions.record(ids, allowed)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { ids.forEach(original::invalidate) }
        }
    }

    private fun eligible(message: MessageInfo, self: String): Boolean = XingDunGroupDeletionPolicy.canOffer(
        conversationID, self, message.msgID, message.from.userID,
        message.isSentBySelf, message.status == MessageStatus.SEND_SUCCESS,
        XingDunCustomMessageParser.parse(message)?.isControl == true, allowedByServer = true,
    ) && !XingDunGroupDeletionRepository.isHidden(conversationID, message.msgID)

    fun canOffer(message: MessageInfo): Boolean {
        val self = currentUser() ?: return false
        return eligible(message, self) && permissions.canShow(message.from.userID)
    }

    fun confirm(message: MessageInfo) {
        if (!canOffer(message) || confirming != null || message.msgID in active) return
        confirming = message.msgID
        AlertDialog.Builder(activity)
            .setTitle(R.string.xingdun_group_delete_confirm_title)
            .setMessage(R.string.xingdun_group_delete_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.xingdun_group_delete_action) { _, _ ->
                val self = currentUser()
                if (self != null && canOffer(message)) perform(message)
            }
            .setOnDismissListener { confirming = null }
            .show()
    }

    private fun perform(message: MessageInfo) {
        if (!active.add(message.msgID)) return
        scope.launch {
            try {
                check(isCurrent()) { "Authentication instance changed" }
                XingDunGroupDeletionRepository.delete(activity, conversationID, message.msgID, message.from.userID)
                if (isCurrent()) Toast.makeText(activity, R.string.xingdun_group_delete_success, Toast.LENGTH_SHORT).show()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                permissions.invalidate(message.from.userID)
                if (isCurrent()) Toast.makeText(activity, activity.communicationError(error, R.string.xingdun_group_delete_failed, write = true), Toast.LENGTH_LONG).show()
            } finally { active.remove(message.msgID) }
        }
    }
}
