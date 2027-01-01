package com.tencent.qcloud.tuikit.tuicallkit.manager

import com.tencent.imsdk.BaseConstants as IM
import com.tencent.qcloud.tuikit.tuicallkit.R
import org.junit.Assert.assertEquals
import org.junit.Test

class CallFeedbackTest {
    @Test fun sdkFailuresNeverUseTheProviderDescription() {
        assertEquals(R.string.callkit_feedback_network, CallFeedback.notice(IM.ERR_SDK_NET_NET_UNREACH))
        assertEquals(R.string.callkit_feedback_group, CallFeedback.notice(IM.ERR_SVR_GROUP_PERMISSION_DENY))
        assertEquals(R.string.callkit_feedback_contacts, CallFeedback.notice(IM.ERR_SVR_MSG_BOTH_NOT_FRIEND))
        assertEquals(R.string.callkit_feedback_contacts, CallFeedback.notice(IM.ERR_SVR_MSG_IN_PEER_BLACKLIST))
        assertEquals(R.string.callkit_feedback_frequent, CallFeedback.notice(IM.ERR_SDK_NET_FREQ_LIMIT))
        assertEquals(R.string.callkit_feedback_unknown, CallFeedback.notice(Int.MIN_VALUE))
    }
}
