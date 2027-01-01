package io.trtc.tuikit.chat.demo.xingdun.network

import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.uikit.R as KitR
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Test

class XingDunCommunicationFeedbackTest {
    private fun message(reason: String? = null, text: String = "internal response", code: Int = 400, write: Boolean = true) =
        XingDunCommunicationFeedback.notice(
            XingDunApiException(code, 200, text, reason = reason), R.string.xingdun_action_failed, write)

    @Test fun relationshipsAndPermissionsNeverRevealRawProviderDetails() {
        assertEquals(KitR.string.chat_friend_added, message("friend_already_added"))
        assertEquals(R.string.notice_friend_request_pending, message("friend_request_pending"))
        assertEquals(R.string.notice_friend_request_received, message("friend_request_received"))
        assertEquals(KitR.string.chat_request_handled, message("friend_request_handled"))
        assertEquals(KitR.string.chat_in_blacklist, message("friend_blocked_by_self"))
        assertEquals(R.string.notice_friend_same_company_only, message("friend_same_company_only"))
        assertEquals(R.string.notice_friend_required, message("friend_required"))
        assertEquals(R.string.notice_support_query_restricted, message("support_query_restricted"))
        assertEquals(R.string.xingdun_action_failed, message("unknown", "private details", write = false))
        assertEquals(R.string.xingdun_action_failed, message(text = "already: 已经是好友了", write = false))
    }

    @Test fun groupCreationInvitationsAndModerationUseDistinctResults() {
        assertEquals(R.string.notice_group_not_member, message("group_not_member"))
        assertEquals(KitR.string.chat_group_denied, message("group_permission_denied"))
        assertEquals(R.string.notice_group_admin_limit, message("group_admin_limit"))
        assertEquals(R.string.notice_group_transfer_required, message("group_transfer_required"))
        assertEquals(R.string.notice_group_capacity_exceeded, message("group_capacity_exceeded"))
        assertEquals(R.string.notice_group_invitation_expired, message("group_invitation_expired"))
        assertEquals(R.string.notice_group_review_pending, message("group_review_pending"))
        assertEquals(R.string.notice_group_content_rejected, message("group_content_rejected"))
        assertEquals(R.string.notice_invalid_selection, message("invalid_selection"))
        assertEquals(R.string.notice_invite_not_sent, message("service_unavailable", "暂时无法核对群成员，尚未发出邀请，请稍后重试"))
    }

    @Test fun sharedValidationReasonPreservesApprovedAttachmentDetailsOnly() {
        assertEquals(R.string.xingdun_attachment_too_many, message("invalid_selection", "举报截图最多上传5张"))
        assertEquals(R.string.notice_image_invalid, message(text = "反馈图片无效或超过10MB"))
        assertEquals(R.string.xingdun_attachment_invalid_type, message("invalid_selection", "反馈图片仅支持JPEG、PNG或WebP图片"))
        assertEquals(KitR.string.chat_operation_unknown, message("result_unknown", "举报截图最多上传5张"))
        assertEquals(KitR.string.chat_operation_unknown, message("result_unknown", "群设置不完整，请重新打开群设置后选择", 409))
        assertEquals(R.string.notice_invalid_selection, message("invalid_selection", "private details"))
    }

    @Test fun oldServersOnlyRecognizeAnExactPublicRejection() {
        assertEquals(R.string.notice_password_incorrect, message(text = "原密码错误"))
        assertEquals(R.string.xingdun_password_identifier, message(text = "密码不能包含账号、手机号或邮箱信息"))
        assertEquals(R.string.xingdun_binding_used, message(text = "该邮箱已被其他账号绑定"))
        assertEquals(KitR.string.chat_message_unavailable, message(text = "未找到当前单聊中自己发送的消息"))
        assertEquals(KitR.string.chat_recall_expired, message(text = "已超过可撤回时间"))
        assertEquals(KitR.string.chat_message_denied, message(text = "你没有权限管理该成员的消息"))
        assertEquals(R.string.notice_message_deleted, message("message_deleted"))
        assertEquals(R.string.notice_message_state_changed, message("message_state_changed"))
        assertEquals(KitR.string.chat_operation_unknown, message("result_unknown", "消息不存在或不可操作"))
    }

    @Test fun networkAndUnknownWriteStatusesDoNotInviteBlindRetries() {
        val feedback = XingDunCommunicationFeedback
        assertEquals(R.string.xingdun_network_dns_failed, feedback.notice(UnknownHostException(), 0, write = true))
        assertEquals(R.string.xingdun_network_timeout, feedback.notice(SocketTimeoutException(), 0))
        assertEquals(KitR.string.chat_operation_unknown, feedback.notice(SocketTimeoutException(), 0, write = true))
        assertEquals(KitR.string.chat_operation_unknown, message(code = 409))
        assertEquals(KitR.string.chat_service_busy, message("service_unavailable", code = 409))
        assertEquals(R.string.xingdun_action_failed, message(code = 10017, write = false))
        assertEquals(R.string.xingdun_session_expired, message(code = 401))
    }
}
