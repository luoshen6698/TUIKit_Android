package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.atomicxcore.api.message.GroupTipsInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.atomicxcore.api.message.TipsMessagePayload
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility

internal object XingDunGroupNoticeVisibility {
    private val allowedGroups = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun canView(conversationID: String): Boolean {
        val scope = XingDunSessionManager.currentUiSession()?.scopeKey ?: return false
        return allowedGroups[conversationID] == scope
    }

    fun updateAccess(conversationID: String, sourceScope: String?, role: String?, visibility: Int? = null) {
        val session = XingDunSessionManager.currentUiSession() ?: return
        if (session.scopeKey != sourceScope) return
        if (allows(session.companyCode, role, visibility)) {
            if (allowedGroups.put(conversationID, session.scopeKey) != session.scopeKey) SearchMessageVisibility.invalidate()
        } else if (allowedGroups.remove(conversationID, session.scopeKey)) {
            SearchMessageVisibility.invalidate()
        }
    }

    fun allows(companyCode: String?, role: String?, visibility: Int?): Boolean {
        val effectiveVisibility = visibility ?: if (companyCode == "666888") 2 else 1
        return role == "owner" || role == "administrator" || (role == "member" && effectiveVisibility == 1)
    }

    fun hides(conversationID: String, message: MessageInfo, canView: Boolean = false): Boolean {
        if (!conversationID.startsWith("group_") || canView) return false
        if (message.status == MessageStatus.REVOKED) return true
        val tips = (message.messagePayload as? TipsMessagePayload)?.groupTips
        if (!tips.isNullOrEmpty() && tips.all {
                it is GroupTipsInfo.JoinGroup || it is GroupTipsInfo.InviteToGroup || it is GroupTipsInfo.QuitGroup ||
                    it is GroupTipsInfo.KickedFromGroup || it is GroupTipsInfo.ChangeGroupName ||
                    it is GroupTipsInfo.ChangeGroupAvatar || it is GroupTipsInfo.ChangeGroupNotification ||
                    it is GroupTipsInfo.ChangeGroupIntroduction || it is GroupTipsInfo.ChangeGroupOwner ||
                    it is GroupTipsInfo.ChangeGroupMuteAll || it is GroupTipsInfo.ChangeJoinGroupApproval ||
                    it is GroupTipsInfo.ChangeInviteToGroupApproval
            }) return true
        return XingDunCustomMessageParser.parse(message)?.let {
            it.requiresGroupPermissionRefresh() && when (XingDunGroupConfigurationNoticeFormatter.resolve(it.values).kind) {
                XingDunGroupConfigurationNotice.Kind.MEMBERS_INVITED,
                XingDunGroupConfigurationNotice.Kind.GROUP_FIELDS_UPDATED,
                XingDunGroupConfigurationNotice.Kind.GENERIC -> true
                else -> false
            }
        } == true
    }
}
