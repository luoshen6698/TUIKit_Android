package io.trtc.tuikit.chat.uikit.components.messagelist.ui.messagerenderers

import io.trtc.tuikit.atomicxcore.api.login.UserProfile
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.chat.uikit.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecalledMessageDisplayPolicyTest {
    @Test
    fun serverProxyAloneNeverIdentifiesTheUserWhoRequestedRecall() {
        val revoked = MessageInfo(msgID = "id", status = MessageStatus.REVOKED,
            revokerInfo = UserProfile(userID = "administrator"))
        for (self in listOf(false, true)) {
            val message = revoked.copy(isSentBySelf = self, revokeReason = "")
            assertEquals(R.string.message_list_message_tips_normal_recall_message,
                RecalledMessageDisplayPolicy.createSpec(message)?.textResId)
            assertEquals(R.string.message_list_message_tips_group_manager_recall_message,
                RecalledMessageDisplayPolicy.createSpec(message.copy(revokeReason = "XingDun management recall: group_manager"))?.textResId)
        }
    }

    @Test
    fun customerServiceManagementRecallUsesBusinessRole() {
        assertEquals(
            ManagementRecallActor.CUSTOMER_SERVICE,
            RecalledMessageDisplayPolicy.managementRecallActor(
                "XingDun management recall: customer_service",
                "administrator",
            ),
        )
    }

    @Test
    fun groupManagerManagementRecallUsesBusinessRole() {
        assertEquals(
            ManagementRecallActor.GROUP_MANAGER,
            RecalledMessageDisplayPolicy.managementRecallActor(
                "XingDun management recall: group_manager",
                "administrator",
            ),
        )
    }

    @Test
    fun legacyServerRecallHidesTencentAdministratorAccount() {
        assertEquals(
            ManagementRecallActor.SYSTEM_ADMINISTRATOR,
            RecalledMessageDisplayPolicy.managementRecallActor(null, "administrator"),
        )
    }

    @Test
    fun ordinaryUserRecallKeepsExistingPresentation() {
        assertNull(
            RecalledMessageDisplayPolicy.managementRecallActor("", "xd_xc2026_266"),
        )
    }
}
