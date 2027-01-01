package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel

import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import org.junit.Assert.*
import org.junit.Test

class RecallWindowPolicyTest {
    @Test fun ownSentMessagesOnlyAndExactCutoffs() {
        fun visible(age: Long, seconds: Int, self: Boolean = true, status: MessageStatus = MessageStatus.SEND_SUCCESS) =
            MessageRecallActionPolicy.shouldShowRecall(self, status, 100L, true, (100L + age) * 1000L, seconds)
        assertTrue(visible(120, 120))
        assertFalse(visible(121, 120))
        assertTrue(visible(121, 21600))
        assertTrue(visible(21600, 21600))
        assertFalse(visible(21601, 21600))
        assertFalse(visible(121, 21601))
        assertFalse(visible(61, 60))
        assertFalse(visible(1, 21600, self = false))
        assertFalse(visible(1, 21600, status = MessageStatus.REVOKED))
        assertFalse(visible(1, 21600, status = MessageStatus.DELETED))
    }
}
