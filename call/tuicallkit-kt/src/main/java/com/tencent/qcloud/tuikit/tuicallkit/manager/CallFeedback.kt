package com.tencent.qcloud.tuikit.tuicallkit.manager

import com.tencent.imsdk.BaseConstants as IM
import com.tencent.qcloud.tuikit.tuicallkit.R

internal object CallFeedback {
    fun notice(code: Int): Int = when (code) {
        IM.ERR_SVR_MSG_IN_PEER_BLACKLIST, IM.ERR_SVR_MSG_BOTH_NOT_FRIEND,
        IM.ERR_SVR_MSG_NOT_PEER_FRIEND, IM.ERR_SVR_MSG_NOT_SELF_FRIEND -> R.string.callkit_feedback_contacts
        IM.ERR_SVR_GROUP_PERMISSION_DENY, IM.ERR_SVR_GROUP_NOT_FOUND, IM.ERR_SVR_GROUP_REJECT_FROM_THIRDPARTY,
        IM.ERR_SVR_GROUP_SHUTUP_DENY -> R.string.callkit_feedback_group
        IM.ERR_SDK_COMM_API_CALL_FREQUENCY_LIMIT, IM.ERR_SVR_GROUP_SEND_MSG_FREQ_LIMIT,
        IM.ERR_SDK_NET_FREQ_LIMIT, IM.ERR_SVR_COMM_REQ_FREQ_LIMIT -> R.string.callkit_feedback_frequent
        IM.ERR_SDK_NET_NET_UNREACH, IM.ERR_REQUEST_TIME_OUT, IM.ERR_SDK_NET_CONN_TIMEOUT,
        IM.ERR_SDK_NET_DISCONNECT, IM.ERR_SDK_NET_WAIT_ACK_TIMEOUT, IM.ERR_REQ_NO_NET_ON_REQ,
        IM.ERR_REQ_NO_NET_ON_RSP, IM.ERR_SVR_MSG_NET_ERROR -> R.string.callkit_feedback_network
        else -> R.string.callkit_feedback_unknown
    }
}
