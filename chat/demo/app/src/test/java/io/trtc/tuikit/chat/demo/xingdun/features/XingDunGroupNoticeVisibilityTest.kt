package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.atomicxcore.api.group.GroupMember
import io.trtc.tuikit.atomicxcore.api.message.GroupTipsInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageSenderInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.atomicxcore.api.message.MessageType
import io.trtc.tuikit.atomicxcore.api.message.TipsMessagePayload
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunGroupNoticeVisibilityTest {
    private val row = MessageInfo(msgID = "m", from = MessageSenderInfo(userID = "peer"), status = MessageStatus.SEND_SUCCESS)
    private val member = GroupMember(userID = "peer")

    @Test fun `666888 group members see neither membership events nor recall placeholders`() {
        val notices = listOf(
            GroupTipsInfo.JoinGroup(member),
            GroupTipsInfo.InviteToGroup(member, listOf(member)),
            GroupTipsInfo.QuitGroup(member),
        ).map { row.copy(messageType = MessageType.TIPS, messagePayload = TipsMessagePayload(listOf(it))) } +
            row.copy(status = MessageStatus.REVOKED)
        for (message in notices) {
            assertTrue(XingDunGroupNoticeVisibility.hides("666888", "group_g", message))
            assertFalse(XingDunGroupNoticeVisibility.hides("666888", "group_g", message, canView = true))
            assertFalse(XingDunGroupNoticeVisibility.hides("xyf888", "group_g", message))
            assertFalse(XingDunGroupNoticeVisibility.hides("666888", "c2c_peer", message))
        }
        assertFalse(XingDunGroupNoticeVisibility.hides("666888", "group_g", row))
        assertFalse(XingDunGroupNoticeVisibility.hides("666888", "group_g", row.copy(status = MessageStatus.DELETED)))
    }
}
