package io.trtc.tuikit.chat.uikit.components.config

import com.tencent.cloud.tuikit.engine.common.ContextProvider
import androidx.annotation.StringRes
import com.tencent.imsdk.BaseConstants as IM
import io.trtc.tuikit.chat.uikit.R

/** Only map codes from IM callbacks. An HTTP business code can have a different meaning. */
object ChatFeedback {
    fun sdkText(code: Int, @StringRes fallback: Int = R.string.chat_action_failed, write: Boolean = true): String =
        ContextProvider.getApplicationContext()?.getString(sdk(code, fallback, write)).orEmpty()

    @StringRes
    fun sdk(code: Int, @StringRes fallback: Int, write: Boolean = false): Int = when (code) {
        IM.ERR_SDK_COMM_API_CALL_FREQUENCY_LIMIT, IM.ERR_SDK_NET_FREQ_LIMIT, IM.ERR_SDK_NET_REQ_COUNT_LIMIT,
        IM.ERR_SVR_GROUP_FREQ_LIMIT, IM.ERR_SVR_GROUP_SEND_MSG_FREQ_LIMIT, IM.ERR_SDK_GROUP_ATTR_FREQUENCY_LIMIT,
        IM.ERR_SVR_COMM_REQ_FREQ_LIMIT, IM.ERR_SVR_COMM_REQ_FREQ_LIMIT_EX -> R.string.chat_request_frequent
        IM.ERR_SDK_NOT_LOGGED_IN, IM.ERR_SDK_NOT_INITIALIZED, IM.ERR_SDK_ACCOUNT_LOGIN_IN_PROCESS ->
            R.string.chat_session_unavailable
        IM.ERR_SVR_GROUP_NOT_FOUND -> R.string.chat_group_gone
        IM.ERR_SVR_GROUP_PERMISSION_DENY, IM.ERR_SDK_GROUP_JOIN_PRIVATE_GROUP_DENY -> R.string.chat_group_denied
        IM.ERR_SVR_GROUP_REJECT_FROM_THIRDPARTY -> R.string.chat_group_rejected
        IM.ERR_SVR_GROUP_SHUTUP_DENY -> R.string.chat_send_muted
        IM.ERR_SVR_GROUP_ALLREADY_MEMBER -> R.string.chat_group_member_already
        IM.ERR_SVR_GROUP_MEMBER_COUNT_LIMIT, IM.ERR_SDK_GROUP_MEMBER_COUNT_LIMIT,
        IM.ERR_SVR_GROUP_FULL_MEMBER_COUNT -> R.string.chat_group_full
        IM.ERR_SVR_GROUP_REVOKE_MSG_NOT_FOUND -> R.string.chat_message_unavailable
        IM.ERR_SVR_MSG_REVOKE_TIME_LIMIT, IM.ERR_SVR_GROUP_REVOKE_MSG_TIME_LIMIT,
        IM.ERR_REVOKE_TIME_LIMIT_EXCEED -> R.string.chat_recall_expired
        IM.ERR_SVR_GROUP_REVOKE_MSG_DENY, IM.ERR_SVR_GROUP_NOT_ALLOW_REVOKE_MSG,
        IM.ERR_SVR_GROUP_REMOVE_MSG_DENY, IM.ERR_SVR_GROUP_NOT_ALLOW_REMOVE_MSG -> R.string.chat_message_denied
        IM.ERR_SVR_FRIENDSHIP_ALREADY_FRIENDS -> R.string.chat_friend_added
        IM.ERR_SVR_FRIENDSHIP_ADD_FRIEND_DENY, IM.ERR_SVR_FRIENDSHIP_IN_PEER_BLACKLIST,
        IM.ERR_SVR_FRIENDSHIP_ALLOW_TYPE_DENY_ANY -> R.string.chat_friend_request_denied
        IM.ERR_SVR_FRIENDSHIP_IN_SELF_BLACKLIST -> R.string.chat_in_blacklist
        IM.ERR_SVR_FRIENDSHIP_PENDENCY_NOT_FOUND, IM.ERR_SVR_GROUP_REQ_ALLREADY_BEEN_PROCESSED ->
            R.string.chat_request_handled
        IM.ERR_SVR_FRIENDSHIP_ACCOUNT_NOT_FOUND, IM.ERR_SVR_FRIENDSHIP_ACCOUNT_NOT_FOUND_EX,
        IM.ERR_SVR_PROFILE_ACCOUNT_NOT_FOUND, IM.ERR_SVR_MSG_TO_ACCOUNT_NOT_FOUND,
        IM.ERR_SVR_MSG_ACCOUNT_NOT_FOUND -> R.string.chat_contact_unavailable
        IM.ERR_SDK_COMM_FILE_NOT_FOUND, IM.ERR_SDK_COMM_FILE_SIZE_EMPTY, IM.ERR_SDK_COMM_FILE_OPEN_FAILED,
        IM.ERR_SDK_IMAGE_CONVERT_ERROR -> R.string.chat_media_unreadable
        IM.ERR_SDK_COMM_FILE_TOO_LARGE -> R.string.chat_media_too_large
        IM.ERR_FILE_TRANS_UPLOAD_FAILED -> R.string.chat_media_upload
        IM.ERR_FILE_TRANS_DOWNLOAD_FAILED -> R.string.chat_media_download
        IM.ERR_SDK_MSG_BODY_SIZE_LIMIT, IM.ERR_SVR_MSG_BODY_SIZE_LIMIT -> R.string.chat_message_too_large
        IM.ERR_SDK_BLOCKED_BY_SENSITIVE_WORD, IM.ERR_SVR_FRIENDSHIP_SENSITIVE_TEXT,
        IM.ERR_SVR_PROFILE_SENSITIVE_TEXT -> R.string.chat_message_moderation
        IM.ERR_SDK_NET_NET_UNREACH, IM.ERR_SDK_NET_CONN_TIMEOUT, IM.ERR_SDK_NET_CONN_REFUSE,
        IM.ERR_SDK_NET_HOST_GETADDRINFO_FAILED, IM.ERR_SDK_NET_WAIT_INQUEUE_TIMEOUT,
        IM.ERR_SDK_NET_WAIT_SEND_TIMEOUT, IM.ERR_SDK_NET_WAIT_SEND_TIMEOUT_NO_NETWORK,
        IM.ERR_REQ_NO_NET_ON_REQ -> R.string.chat_network_unavailable
        IM.ERR_REQUEST_TIME_OUT, IM.ERR_SDK_NET_WAIT_ACK_TIMEOUT, IM.ERR_SDK_NET_WAIT_ACK_TIMEOUT_NO_NETWORK,
        IM.ERR_SDK_NET_WAIT_SEND_REMAINING_TIMEOUT, IM.ERR_SDK_NET_SEND_REMAINING_TIMEOUT_NO_NETWORK,
        IM.ERR_SDK_NET_DISCONNECT, IM.ERR_SDK_NET_CONNECT_RESET, IM.ERR_SDK_NET_RESET_BY_PEER,
        IM.ERR_SVR_MSG_NET_ERROR, IM.ERR_SVR_FRIENDSHIP_NET_TIMEOUT, IM.ERR_REQ_NO_NET_ON_RSP ->
            if (write) R.string.chat_operation_unknown else R.string.chat_network_unavailable
        IM.ERR_SVR_GROUP_INTERNAL_ERROR, IM.ERR_SVR_MSG_INTERNAL_ERROR1, IM.ERR_SVR_FRIENDSHIP_INTERNAL_ERROR,
        IM.ERR_REQ_SERVICE_SUSPEND -> R.string.chat_service_busy
        else -> fallback
    }

    @StringRes
    fun sending(code: Int, description: String): Int {
        if (code == -1) return when (description) {
            "Send result unconfirmed" -> R.string.chat_send_unknown
            "Send timed out" -> R.string.chat_send_timed_out
            "Outbox unavailable" -> R.string.chat_send_storage
            "Session changed", "Session unavailable", "Authorization expired" -> R.string.chat_session_unavailable
            else -> R.string.chat_send_unavailable
        }
        return when (val notice = sdk(code, R.string.chat_send_unknown, write = true)) {
            R.string.chat_operation_unknown -> R.string.chat_send_unknown
            else -> notice
        }
    }
}
