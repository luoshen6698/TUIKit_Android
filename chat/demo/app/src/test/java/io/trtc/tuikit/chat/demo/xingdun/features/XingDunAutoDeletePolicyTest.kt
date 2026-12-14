package io.trtc.tuikit.chat.demo.xingdun.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunAutoDeletePolicyTest {

    @Test
    fun `remote deletion accepts only explicit message IDs and deduplicates them`() {
        assertEquals(setOf("M1", "M2"), XingDunAutoDeletePolicy.remoteDeletedIDs("""["M1"," M2 ","M1","",null,3,{}]"""))
        assertTrue(XingDunAutoDeletePolicy.remoteDeletedIDs("invalid").isEmpty())
        assertTrue(XingDunAutoDeletePolicy.remoteDeletedIDs(null).isEmpty())
    }

    @Test
    fun `server option order is retained and unsupported values are removed`() {
        assertEquals(
            listOf(0, 3_600, 86_400),
            XingDunAutoDeletePolicy.normalizedOptions(listOf(0, 3_600, 7, 86_400, 3_600))
        )
        assertEquals(
            XingDunAutoDeletePolicy.DEFAULT_TTL_SECONDS,
            XingDunAutoDeletePolicy.normalizedOptions(emptyList())
        )
    }

    @Test
    fun `remote configuration cannot roll back a newer version`() {
        assertTrue(XingDunAutoDeletePolicy.shouldApplyRemote(null, 1))
        assertTrue(XingDunAutoDeletePolicy.shouldApplyRemote(3, 3))
        assertFalse(XingDunAutoDeletePolicy.shouldApplyRemote(4, 3))
        assertFalse(XingDunAutoDeletePolicy.shouldApplyRemote(0, 0))
    }
    @Test
    fun `configuration and ordinary messages are excluded from local control cleanup`() {
        val controls = listOf(
            """{"xd_type":"auto_delete_config","payload":{"ttl_seconds":120,"version":1}}""",
            """{"xd_type":"auto_delete_config","payload":{"ttl_seconds":0,"version":2}}""",
            """{"xd_type":"contact_card","payload":{"nickname":"QA"}}""",
        )
        for (raw in controls) {
            val custom = requireNotNull(XingDunCustomMessageParser.parse(raw))
            assertFalse(XingDunConversationPreviewPolicy.shouldRemoveFromLocalHistory(custom))
        }
        assertFalse(XingDunConversationPreviewPolicy.shouldRemoveFromLocalHistory(null))
    }
}
