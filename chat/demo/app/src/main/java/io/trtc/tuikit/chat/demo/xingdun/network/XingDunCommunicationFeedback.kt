package io.trtc.tuikit.chat.demo.xingdun.network

import android.content.Context
import androidx.annotation.StringRes
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.launch.XingDunAuthenticationErrorPresenter
import io.trtc.tuikit.chat.uikit.R as KitR
import java.io.IOException

/** Never display arbitrary provider text. Old servers only returned a public Chinese rejection. */
internal object XingDunCommunicationFeedback {
    @StringRes
    fun notice(error: Throwable, @StringRes fallback: Int, write: Boolean = false): Int {
        if (error is IOException) {
            val network = XingDunNetworkFailure.from(error)
            if (write && (network == XingDunNetworkFailure.TIMEOUT || network == XingDunNetworkFailure.OTHER)) {
                return KitR.string.chat_operation_unknown
            }
            return XingDunAuthenticationErrorPresenter.common(error) ?: fallback
        }
        if (error !is XingDunApiException) return fallback
        if (error.isUnauthorized) return R.string.xingdun_session_expired
        // Several distinct attachment rejections share the same reason on newer servers.
        if (error.reason.isNullOrBlank() || error.reason == "invalid_selection") {
            when (error.message.trim()) {
                "举报截图最多上传5张", "反馈图片最多上传5张" -> return R.string.xingdun_attachment_too_many
                "举报截图无效或超过10MB", "反馈图片无效或超过10MB" -> return R.string.notice_image_invalid
                "举报截图仅支持JPEG、PNG或WebP图片", "反馈图片仅支持JPEG、PNG或WebP图片" -> return R.string.xingdun_attachment_invalid_type
                "被举报用户不存在或不可举报", "举报对象类型不正确" -> return R.string.xingdun_report_invalid_target
                "补充说明必填" -> return R.string.notice_report_reason
            }
        }
        if (error.message == "暂时无法核对群成员，尚未发出邀请，请稍后重试" &&
            error.reason in listOf(null, "service_unavailable")) return R.string.notice_invite_not_sent
        rejection(error.reason?.takeIf(String::isNotBlank) ?: error.message.trim())?.let { return it }
        if (write && (error.httpStatus in 500..599 || error.httpStatus == 408 ||
                error.businessCode == null || error.businessCode in listOf(0, 200, 409, 500))) {
            return KitR.string.chat_operation_unknown
        }
        return when (error.businessCode) {
            42202 -> R.string.xingdun_phone_invalid
            42203 -> R.string.xingdun_binding_invalid
            42211 -> R.string.xingdun_email_invalid
            429 -> KitR.string.chat_request_frequent
            else -> XingDunAuthenticationErrorPresenter.common(error) ?: fallback
        }
    }

    @StringRes
    private fun rejection(value: String): Int? = when (value) {
        "support_query_restricted", "对方是客服账号，无法查询", "您未绑定该用户，无权查看 IP" -> R.string.notice_support_query_restricted
        "group_review_pending", "群资料审核尚未完成，本次未保存，请稍后重试" -> R.string.notice_group_review_pending
        "invalid_selection", "操作信息不完整，请刷新后重新选择", "申请信息不完整，请刷新好友申请后重新选择", "请选择新群主",
            "禁言时长须在 0 到 31536000 秒之间", "群设置不完整，请重新打开群设置后选择", "不能同时上传并移除头像", "未提供可更新的资料字段" -> R.string.notice_invalid_selection
        "friend_already_added", "已经是好友了" -> KitR.string.chat_friend_added
        "friend_request_pending", "已发送过申请，请等待对方处理" -> R.string.notice_friend_request_pending
        "friend_request_received", "对方已向您发起好友申请，请在新朋友中处理" -> R.string.notice_friend_request_received
        "friend_request_expired", "好友申请不存在" -> R.string.xingdun_error_friend_application_expired
        "friend_request_handled", "好友申请已处理" -> KitR.string.chat_request_handled
        "friend_request_pending_delete", "待处理申请不能直接删除" -> R.string.notice_friend_request_pending_delete
        "friend_blocked_by_self", "请先解除黑名单", "请先解除黑名单后再申请好友" -> KitR.string.chat_in_blacklist
        "friend_not_found", "好友不存在" -> KitR.string.chat_contact_unavailable
        "friend_unavailable", "该会话的联系人不可用，请刷新会话后核对", "好友账号不存在或已被禁用" -> KitR.string.chat_contact_unavailable
        "friend_same_company_only", "只能添加同一企业成员为好友" -> R.string.notice_friend_same_company_only
        "friend_request_too_long", "好友申请理由不能超过 256 字节" -> R.string.notice_friend_request_too_long
        "friend_alias_too_long", "好友备注不能超过 96 字节" -> R.string.notice_friend_alias_too_long
        "friend_required", "只能选择当前好友创建群聊", "只能邀请当前好友加入群聊" -> R.string.notice_friend_required
        "group_friend_restricted", "当前群设置不允许查看该成员或发送好友申请", "无权查看该成员资料" -> R.string.notice_group_friend_restricted
        "group_not_found", "群组不存在" -> KitR.string.chat_group_gone
        "group_not_member", "你不是群成员", "你不是该群成员", "你已不在该群聊中" -> R.string.notice_group_not_member
        "group_unavailable", "被举报群不存在或您不是群成员", "群聊不存在或你不是有效群成员" -> KitR.string.chat_group_gone
        "group_member_changed", "你或目标用户不是该群成员", "群成员状态已变化，请刷新后重试", "群成员账号不存在", "群成员账号不存在或已停用",
            "群成员账号不存在、已停用或不属于当前企业", "部分群成员不存在、已停用或不属于当前企业", "部分群成员账号不存在、已停用或不属于当前企业", "该用户不在群中",
            "群聊或账号状态已变化，请刷新后重试", "邀请人身份已变化，请刷新后重试", "新群主不是群成员", "新群主账号无效" -> R.string.notice_group_member_changed
        "group_permission_denied", "当前群设置不允许此操作", "没有权限修改群信息", "没有权限禁言该成员", "没有权限踢人", "只有群主可以解散群组",
            "只有群主可以转让群组", "只有群主或管理员可以禁言成员", "只有群主或管理员可以设置全员禁言", "只有群主、管理员或客服可以邀请成员", "只有群主或本群客服可以修改群管理权限",
            "只有群主或本群客服可以设置管理员", "管理员不能踢出其他管理员" -> KitR.string.chat_group_denied
        "group_admin_limit", "管理员数量已达上限（30）" -> R.string.notice_group_admin_limit
        "group_support_mute", "客服开启的全员禁言只能由本群客服解除" -> R.string.notice_group_support_mute
        "group_self_mute", "不能禁言自己" -> R.string.notice_group_self_mute
        "group_self_remove", "不能踢出自己" -> R.string.notice_group_self_remove
        "group_owner_protected", "不能踢出群主", "不能修改群主角色" -> R.string.notice_group_owner_protected
        "group_support_protected", "不能移出该群已分配客服", "不能取消该群已分配客服的管理员身份", "已分配客服不能主动退出管理中的群聊" -> R.string.notice_group_support_protected
        "group_transfer_required", "群主不能退出群组，请先转让群主" -> R.string.notice_group_transfer_required
        "group_official_restricted", "官方群不允许在 App 内解散", "官方群不允许在 App 内转让群主" -> R.string.notice_group_official_restricted
        "group_invitation_handled", "群邀请已处理，请刷新后查看最新状态" -> R.string.notice_group_invitation_handled
        "group_invitation_expired", "群邀请已过期，请让邀请人重新发送", "群邀请不存在", "邀请人账号状态已变化，请重新邀请", "邀请人状态已变化，请重新邀请",
            "邀请人已不在群聊中，请重新邀请", "邀请人已无当前群邀请权限，请由群主、管理员或客服重新邀请", "邀请人与你已非好友，请恢复好友关系后重新邀请" -> R.string.notice_group_invitation_expired
        "group_invitation_unavailable", "群邀请不存在或无权处理" -> R.string.xingdun_error_group_invitation_expired
        "group_capacity_exceeded", "群剩余名额不足，请刷新后重试", "群容量不能低于群成员人数（含群主和客服）" -> R.string.notice_group_capacity_exceeded
        "group_capacity_unavailable", "暂时无法确认总台群容量，请稍后重试" -> R.string.xingdun_capacity_unavailable
        "group_members_required", "请至少选择一位好友", "请选择群成员" -> R.string.notice_group_members_required
        "group_invite_limit", "请选择 1 到 100 位群成员" -> R.string.notice_group_invite_limit
        "group_creation_conflict", "建群请求与原始名单不一致" -> R.string.notice_group_creation_conflict
        "group_creation_rejected", "本次建群未成功，请检查后再试" -> R.string.notice_group_creation_rejected
        "result_unknown", "建群结果正在核对，请稍后查询" -> KitR.string.chat_operation_unknown
        "group_creation_not_found", "未查到建群任务", "群不存在或群主已变更" -> R.string.notice_group_creation_not_found
        "group_creation_invalid", "建群请求标识无效" -> R.string.notice_group_creation_not_found
        "group_settings_changed", "此设置已被其他人修改，请刷新后重试 / This setting changed. Refresh and retry." -> R.string.notice_group_settings_changed
        "group_settings_invalid", "无法核对原群设置，请刷新后重试" -> R.string.notice_group_settings_changed
        "group_name_invalid", "群名称须为 1 到 100 个 UTF-8 字节" -> R.string.notice_group_name_invalid
        "group_announcement_too_long", "群公告不能超过 300 个 UTF-8 字节" -> R.string.notice_group_announcement_too_long
        "group_description_too_long", "群简介不能超过 240 个 UTF-8 字节" -> R.string.notice_group_description_too_long
        "avatar_format", "群头像仅支持 JPEG、PNG 或 WebP", "头像仅支持 JPEG、PNG 或 WebP" -> R.string.xingdun_attachment_invalid_type
        "avatar_too_large", "群头像大小须在 5 MB 以内", "头像大小须在 5 MB 以内" -> R.string.xingdun_avatar_invalid
        "avatar_invalid", "群头像文件无效", "头像文件无效" -> R.string.xingdun_avatar_invalid
        "avatar_upload_failed", "群头像上传失败", "头像上传失败" -> KitR.string.chat_media_upload
        "group_content_rejected", "群名称未通过内容审核", "群资料未通过内容审核", "群头像未通过内容审核" -> R.string.notice_group_content_rejected
        "message_not_found", "被举报消息不存在", "未找到当前单聊中自己发送的消息", "未找到可撤回的本人消息", "未找到可撤回的私聊消息", "未找到该消息，请刷新会话后核对", "消息不存在或不可操作", "置顶源消息不存在" -> KitR.string.chat_message_unavailable
        "message_recall_expired", "已超过可撤回时间" -> KitR.string.chat_recall_expired
        "message_recall_unavailable", "当前无法撤回该群消息" -> R.string.notice_message_recall_unavailable
        "message_own_recall_required", "自己的消息请使用普通撤回" -> R.string.notice_message_own_recall_required
        "message_permission_denied", "您无权举报该消息", "只能操作自己发送的消息", "你没有权限管理该成员的消息", "你不是该单聊会话参与者", "只有群主、管理员或客服可以管理群置顶消息",
            "只有消息发送者可以查看已读回执", "无权查看群消息已读回执" -> KitR.string.chat_message_denied
        "message_deleted", "该消息已被删除" -> R.string.notice_message_deleted
        "message_state_changed", "消息状态已变化，请稍后核对", "群消息状态已变更", "群消息或成员身份已变更，请刷新后重试", "删除状态需要重新确认",
            "该消息正在处理，请稍后重试", "该消息尚未成功发送或正在处理", "原消息已删除、撤回或处理中，不能置顶", "原消息已删除、撤回或不可收藏", "原消息已删除、撤回或不可恢复" -> R.string.notice_message_state_changed
        "favorite_unavailable", "收藏不存在或不可访问" -> R.string.notice_favorite_unavailable
        "favorite_limit", "消息收藏数量已达到 1000 条上限" -> R.string.notice_favorite_limit
        "favorite_unsupported", "该消息类型不支持收藏" -> R.string.notice_favorite_unsupported
        "message_pin_limit", "群置顶消息数量已达到 100 条上限" -> R.string.notice_message_pin_limit
        "user_not_found", "用户不存在" -> KitR.string.chat_contact_unavailable
        "account_unavailable", "当前账号不可用" -> R.string.notice_account_changed
        "password_incorrect", "密码错误", "原密码错误", "旧密码错误" -> R.string.notice_password_incorrect
        "device_not_found", "设备绑定不存在" -> R.string.notice_account_changed
        "account_changed", "账号状态已变化，请刷新后重试" -> R.string.notice_account_changed
        "custom_id_taken", "该账户ID已被使用" -> R.string.notice_custom_id_taken
        "custom_id_invalid", "账户ID仅支持字母、数字和下划线", "账户ID长度需 3~32 位" -> R.string.xingdun_custom_id_invalid
        "nickname_required", "昵称不能为空" -> R.string.xingdun_profile_nickname_required
        "birthday_invalid", "生日不能晚于今天" -> R.string.notice_birthday_invalid
        "phone_invalid", "手机号格式不正确" -> R.string.xingdun_phone_invalid
        "email_invalid", "邮箱格式不正确" -> R.string.xingdun_email_invalid
        "phone_taken", "该手机号已被其他账号绑定", "手机号已被绑定" -> R.string.xingdun_binding_used
        "email_taken", "该邮箱已被其他账号绑定", "邮箱已被绑定" -> R.string.xingdun_binding_used
        "profile_rejected", "用户资料未通过内容审核", "头像未通过内容审核" -> R.string.notice_profile_rejected
        "service_unavailable" -> KitR.string.chat_service_busy
        "password_length", "密码长度需为10-64个字符", "密码长度为10-64个字符" -> R.string.xingdun_password_length
        "password_whitespace", "密码不能包含空白或控制字符" -> R.string.xingdun_password_whitespace
        "password_complexity", "密码需包含大小写字母、数字、特殊字符中的至少三类" -> R.string.xingdun_password_complexity
        "password_identifier", "密码不能包含账号、手机号或邮箱信息" -> R.string.xingdun_password_identifier
        "password_common", "密码包含常见弱密码片段" -> R.string.xingdun_password_common
        "password_unchanged", "新密码不能与原密码相同" -> R.string.xingdun_password_unchanged
        "password_mismatch", "两次密码输入不一致" -> R.string.xingdun_password_mismatch
        "code_invalid", "验证码不正确或已过期" -> R.string.xingdun_binding_invalid
        else -> null
    }
}

internal fun Context.communicationError(
    error: Throwable,
    @StringRes fallback: Int = R.string.xingdun_action_failed,
    write: Boolean = false,
): String {
    // Some local guards currently use resource text as the exception message.
    val resource = XingDunCommunicationFeedback.notice(error, fallback, write)
    if (resource == fallback) {
        val local = intArrayOf(
            R.string.xingdun_invite_busy, R.string.xingdun_invite_full, R.string.xingdun_group_avatar_invalid,
            R.string.xingdun_error_member_not_found, R.string.xingdun_error_friend_application_expired,
            R.string.xingdun_error_group_invitation_expired, R.string.xingdun_capacity_unavailable,
            R.string.xingdun_session_expired, R.string.xingdun_avatar_invalid, R.string.xingdun_report_invalid_target,
            R.string.xingdun_report_detail_load_failed, R.string.xingdun_reports_load_failed,
        )
        local.firstOrNull { getString(it) == error.message }?.let { return getString(it) }
    }
    return XingDunAuthenticationErrorPresenter.text(this, resource, error)
}
