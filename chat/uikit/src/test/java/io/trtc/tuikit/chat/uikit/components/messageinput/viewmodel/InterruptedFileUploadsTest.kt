package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import com.tencent.imsdk.BaseConstants
import org.junit.Assert.*
import org.junit.Test

class InterruptedFileUploadsTest {
    @Test fun onlyExplicitUploadOrPreSendFailureMayRecover() {
        assertTrue(InterruptedFileUploads.uploadFailure(BaseConstants.ERR_FILE_TRANS_UPLOAD_FAILED))
        assertTrue(InterruptedFileUploads.uploadFailure(BaseConstants.ERR_SDK_NET_WAIT_SEND_TIMEOUT_NO_NETWORK))
        for (code in listOf(-1, 0, 401, 6004, 6208, BaseConstants.ERR_SDK_NET_WAIT_ACK_TIMEOUT_NO_NETWORK,
            BaseConstants.ERR_SDK_NET_WAIT_ACK_TIMEOUT, BaseConstants.ERR_SVR_MSG_IN_PEER_BLACKLIST)) {
            assertFalse(InterruptedFileUploads.uploadFailure(code))
        }
    }

    @Test fun differentLoginsChatsAndCopiesDoNotShareRecoveryRights() {
        fun key(namespace: String = "app:company:account:login", conversation: String = "c2c_peer",
                path: String = "docs/a", size: Long = 1, modified: Long = 9) =
            InterruptedFileUploads.ticket(namespace, conversation, path, size, modified)
        val current = key()
        assertEquals(current, key())
        assertTrue(current.matches(Regex("[0-9a-f]{64}")))
        for (changed in listOf(key("app:company:account:login2"), key("app:company2:account:login"),
            key("app2:company:account:login"), key("app:company:account2:login"), key(conversation = "group_peer"),
            key(path = "docs/a(1)"), key(size = 2), key(modified = 10))) assertNotEquals(current, changed)
    }

    @Test fun oldOrFutureRecordsDoNotRecover() {
        val now = 1766200000000L
        assertFalse(InterruptedFileUploads.recent(0, now))
        assertFalse(InterruptedFileUploads.recent(now - 86_400_001, now))
        assertFalse(InterruptedFileUploads.recent(now + 1, now))
        assertTrue(InterruptedFileUploads.recent(now - 1, now))
        assertTrue(InterruptedFileUploads.timestampMatches(now, now / 1000 + 1))
        assertFalse(InterruptedFileUploads.timestampMatches(now, now / 1000 - 100))
    }
}
