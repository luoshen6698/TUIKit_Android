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

    @Test fun `explicit group visibility overrides the tenant default`() {
        assertFalse(XingDunGroupNoticeVisibility.allows("666888", "member", null))
        assertTrue(XingDunGroupNoticeVisibility.allows("xyf888", "member", null))
        assertTrue(XingDunGroupNoticeVisibility.allows("666888", "member", 1))
        assertFalse(XingDunGroupNoticeVisibility.allows("xyf888", "member", 2))
        assertTrue(XingDunGroupNoticeVisibility.allows("xyf888", "administrator", 2))
        assertTrue(XingDunGroupNoticeVisibility.allows("xyf888", "owner", 2))
        assertFalse(XingDunGroupNoticeVisibility.allows("xyf888", null, 1))
    }

    @Test fun `group policy controls membership events and recall placeholders`() {
        val notices = listOf(
            GroupTipsInfo.JoinGroup(member),
            GroupTipsInfo.InviteToGroup(member, listOf(member)),
            GroupTipsInfo.QuitGroup(member),
            GroupTipsInfo.KickedFromGroup(member, listOf(member)),
            GroupTipsInfo.ChangeGroupName(member, "updated"),
        ).map { row.copy(messageType = MessageType.TIPS, messagePayload = TipsMessagePayload(listOf(it))) } +
            row.copy(status = MessageStatus.REVOKED)
        for (message in notices) {
            assertTrue(XingDunGroupNoticeVisibility.hides("group_g", message))
            assertFalse(XingDunGroupNoticeVisibility.hides("group_g", message, canView = true))
            assertFalse(XingDunGroupNoticeVisibility.hides("c2c_peer", message))
        }
        assertFalse(XingDunGroupNoticeVisibility.hides("group_g", row))
        assertFalse(XingDunGroupNoticeVisibility.hides("group_g", row.copy(status = MessageStatus.DELETED)))
    }
}
