package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.atomicxcore.api.message.GroupTipsInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.atomicxcore.api.message.TipsMessagePayload
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility

internal object XingDunGroupNoticeVisibility {
    private val managerGroups = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun canView(conversationID: String): Boolean {
        val scope = XingDunSessionManager.currentUiSession()?.scopeKey ?: return false
        return managerGroups[conversationID] == scope
    }

    fun updateRole(conversationID: String, sourceScope: String?, role: String?) {
        val session = XingDunSessionManager.currentUiSession() ?: return
        if (session.companyCode != "666888" || session.scopeKey != sourceScope) return
        if (role == "owner" || role == "administrator") {
            if (managerGroups.put(conversationID, session.scopeKey) != session.scopeKey) SearchMessageVisibility.invalidate()
        } else if (managerGroups.remove(conversationID, session.scopeKey)) {
            SearchMessageVisibility.invalidate()
        }
    }

    fun hides(companyCode: String?, conversationID: String, message: MessageInfo, canView: Boolean = false): Boolean {
        if (companyCode != "666888" || !conversationID.startsWith("group_") || canView) return false
        if (message.status == MessageStatus.REVOKED) return true
        val tips = (message.messagePayload as? TipsMessagePayload)?.groupTips
        if (!tips.isNullOrEmpty() && tips.all {
                it is GroupTipsInfo.JoinGroup || it is GroupTipsInfo.InviteToGroup || it is GroupTipsInfo.QuitGroup
            }) return true
        return XingDunCustomMessageParser.parse(message)?.let {
            it.type == "config_refresh" && it.values["event"] == "members_invited"
        } == true
    }
}
