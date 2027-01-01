package io.trtc.tuikit.chat.uikit.components.config

import com.tencent.imsdk.BaseConstants as IM
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatFeedbackTest {
    @Test fun directAndGroupDenialsUseDistinctVendorCodes() {
        assertEquals(R.string.chat_direct_muted, IMSendQueue.rejectionHint("c2c_peer", IM.ERR_SVR_MSG_SHUTUP_DENY))
        assertEquals(R.string.message_input_peer_rejected, IMSendQueue.rejectionHint("c2c_peer", IM.ERR_SVR_MSG_IN_PEER_BLACKLIST))
        listOf(IM.ERR_SVR_MSG_BOTH_NOT_FRIEND, IM.ERR_SVR_MSG_NOT_PEER_FRIEND, IM.ERR_SVR_MSG_NOT_SELF_FRIEND).forEach {
            assertEquals(R.string.message_input_friend_required, IMSendQueue.rejectionHint("c2c_peer", it))
        }
        assertEquals(R.string.chat_group_rejected, ChatFeedback.sending(IM.ERR_SVR_GROUP_REJECT_FROM_THIRDPARTY, ""))
        assertEquals(R.string.chat_send_muted, ChatFeedback.sending(IM.ERR_SVR_GROUP_SHUTUP_DENY, ""))
        assertEquals(R.string.chat_request_frequent, ChatFeedback.sending(IM.ERR_SVR_GROUP_SEND_MSG_FREQ_LIMIT, ""))
        assertEquals(R.string.chat_service_busy, ChatFeedback.sending(IM.ERR_REQ_SERVICE_SUSPEND, ""))
    }

    @Test fun distinguishDisconnectedWaitFromALostAcknowledgement() {
        assertEquals(R.string.chat_network_unavailable, ChatFeedback.sending(IM.ERR_REQ_NO_NET_ON_REQ, ""))
        assertEquals(R.string.chat_network_unavailable, ChatFeedback.sdk(IM.ERR_SDK_NET_WAIT_ACK_TIMEOUT, 0))
        assertEquals(R.string.chat_send_unknown, ChatFeedback.sending(IM.ERR_SDK_NET_WAIT_ACK_TIMEOUT, ""))
        assertEquals(R.string.chat_send_unknown, ChatFeedback.sending(Int.MIN_VALUE, "private details"))
        assertEquals(R.string.chat_send_unknown, ChatFeedback.sending(-1, "Send result unconfirmed"))
        assertEquals(R.string.chat_send_timed_out, ChatFeedback.sending(-1, "Send timed out"))
    }

    @Test fun recallDeleteAndMediaAreScopedToTheSdk() {
        assertEquals(R.string.chat_recall_expired, ChatFeedback.sdk(IM.ERR_SVR_MSG_REVOKE_TIME_LIMIT, 0))
        assertEquals(R.string.chat_message_denied, ChatFeedback.sdk(IM.ERR_SVR_GROUP_REMOVE_MSG_DENY, 0))
        assertEquals(R.string.chat_media_unreadable, ChatFeedback.sdk(IM.ERR_SDK_COMM_FILE_NOT_FOUND, 0))
        assertEquals(R.string.chat_media_too_large, ChatFeedback.sdk(IM.ERR_SDK_COMM_FILE_TOO_LARGE, 0))
        assertEquals(R.string.chat_media_download, ChatFeedback.sdk(IM.ERR_FILE_TRANS_DOWNLOAD_FAILED, 0))
        assertEquals(R.string.chat_media_upload, ChatFeedback.sdk(IM.ERR_FILE_TRANS_UPLOAD_FAILED, 0))
        assertEquals(R.string.chat_operation_unknown, ChatFeedback.sdk(IM.ERR_REQ_NO_NET_ON_RSP, 0, write = true))
    }
}
