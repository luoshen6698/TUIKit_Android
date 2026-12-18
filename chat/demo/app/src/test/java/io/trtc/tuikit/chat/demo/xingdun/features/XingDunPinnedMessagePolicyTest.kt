package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunPinnedMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunPinnedMessagePolicyTest {
    @Test fun `unrelated checks never reload pins even when a batch repeats a verified pin`() {
        val state = XingDunGroupDeletionVisibilityState()
        var reads = 0
        val pins = setOf("first", "second")
        repeat(100) { i ->
            assertTrue(state.checked("a", setOf("ordinary-$i"), watchedIDs = pins) { reads++ })
        }
        assertEquals(0, reads)
        assertTrue(state.checked("a", pins, watchedIDs = pins) { reads++ })
        assertEquals(1, reads)
        assertTrue(state.checked("a", pins + "unrelated", watchedIDs = pins) { reads++ })
        assertFalse(state.checked("a", pins, watchedIDs = pins) { reads++ })
        assertEquals(1, reads)
    }

    @Test fun `pending deletion release refreshes even when the held pin is filtered from cache`() {
        var now = 0L
        val state = XingDunGroupDeletionVisibilityState { now }
        val pin = setOf("pin")
        state.checked("a", pin)
        state.hold("a", pin)
        var reads = 0
        now = 11_001L
        state.checked("a", pin, requestStartedAt = 9_000) { reads++ }
        state.checked("another", pin) { reads++ }
        assertEquals(0, reads)
        assertTrue(state.isPending("a", "pin"))
        state.checked("a", pin) { reads++ }
        assertEquals(1, reads)
        assertFalse(state.isPending("a", "pin"))
        assertFalse(state.canDisplay("a", "pin", deleted = true, ownSending = false, ownFailed = false))
    }

    @Test fun `pin permissions match iOS and server policy`() {
        assertTrue(XingDunPinnedMessagePolicy.canManage("member", false, 1))
        assertTrue(XingDunPinnedMessagePolicy.canManage("owner", false, 2))
        assertTrue(XingDunPinnedMessagePolicy.canManage("administrator", false, 2))
        assertTrue(XingDunPinnedMessagePolicy.canManage("member", true, 2))
        assertFalse(XingDunPinnedMessagePolicy.canManage("member", false, 2))
    }

    @Test fun `only active valid pins are displayed`() {
        val active = XingDunPinnedMessage(messageId = "m1", isPinned = true)
        val inactive = XingDunPinnedMessage(messageId = "m2", isPinned = false)
        assertEquals(listOf(active), XingDunPinnedMessagePolicy.visiblePins(listOf(active, inactive)))
    }

    @Test fun `older control message cannot replace newer pin state`() {
        assertTrue(XingDunPinnedMessagePolicy.shouldApply(null, 1))
        assertTrue(XingDunPinnedMessagePolicy.shouldApply(3, 3))
        assertFalse(XingDunPinnedMessagePolicy.shouldApply(4, 3))
    }

    @Test fun `durable C2C tombstones suppress persisted pinned snapshots after restart and repeated checks`() {
        val deleted = XingDunPinnedMessage(messageId = "deleted", isPinned = true)
        val retained = XingDunPinnedMessage(messageId = "retained", isPinned = true)
        repeat(3) {
            assertEquals(listOf(retained), XingDunPinnedMessagePolicy.visiblePins(listOf(deleted, retained), setOf("deleted")))
        }
        assertEquals(listOf(deleted, retained), XingDunPinnedMessagePolicy.visiblePins(listOf(deleted, retained)))
    }

    @Test fun `read token is version aware so repinned server message becomes visible`() {
        assertEquals(
            "m1#4",
            XingDunPinnedMessagePolicy.readToken(XingDunPinnedMessage(messageId = "m1", version = 4)),
        )
        assertEquals(
            "m1#5",
            XingDunPinnedMessagePolicy.readToken(XingDunPinnedMessage(messageId = "m1", version = 5)),
        )
    }
}
