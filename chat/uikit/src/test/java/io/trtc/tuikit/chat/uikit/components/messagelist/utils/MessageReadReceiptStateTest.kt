package io.trtc.tuikit.chat.uikit.components.messagelist.utils

import io.trtc.tuikit.atomicxcore.api.conversation.ConversationType
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageReceipt
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel.MessageListDialogStateStore
import io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel.collectReadReceiptDialogs
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class MessageReadReceiptStateTest {
    private fun group(read: Int, unread: Int) = MessageInfo(
        msgID = "video", isSentBySelf = true, needReadReceipt = true,
        status = MessageStatus.SEND_SUCCESS, conversationType = ConversationType.GROUP,
        readReceiptInfo = MessageReceipt(readCount = read, unreadCount = unread)
    )

    @Test fun emptyReceiptIsNotEvidenceThatEveryoneRead() {
        val message = group(0, 0)
        assertEquals(MessageReadReceiptDisplayState.UNREAD, message.readReceiptDisplayState)
        assertFalse(message.isAllRead)
        assertTrue(message.isUnread)
    }

    @Test fun partialAndCompleteReceiptsRemainAccurate() {
        assertEquals(MessageReadReceiptDisplayState.READ, group(1, 2).readReceiptDisplayState)
        assertEquals(MessageReadReceiptDisplayState.ALL_READ, group(3, 0).readReceiptDisplayState)
    }

    @Test fun sendingAndFailedMessagesNeverShowReceipt() {
        val message = group(3, 0)
        message.status = MessageStatus.SENDING
        assertFalse(message.shouldShowReadReceiptIndicator())
        message.status = MessageStatus.SEND_FAIL
        assertFalse(message.shouldShowReadReceiptIndicator())
    }

    @Test fun directMessageUsesPeerReceipt() {
        val message = group(0, 0).copy(conversationType = ConversationType.C2C)
        message.readReceiptInfo!!.isPeerRead = true
        assertEquals(MessageReadReceiptDisplayState.READ, message.readReceiptDisplayState)
        assertTrue(message.isAllRead)
    }

    @Test fun revokedGroupReceiptCannotStaySelectedOrReopenFromStaleClick() {
        var allowed = true
        val selection = MessageListDialogStateStore { allowed }
        val message = group(1, 2).copy(to = "qa")
        selection.showReadReceipt(message)
        assertSame(message, selection.readReceiptMessage.value)
        allowed = false
        selection.showReadReceipt(message)
        assertNull(selection.readReceiptMessage.value)
    }

    @Test fun clearingReceiptClosesRosterAndOldDismissalCannotClearReopenedMessage() = runBlocking {
        var allowed = true
        val selection = MessageListDialogStateStore { allowed }
        val message = group(1, 2).copy(to = "qa")
        val opened = Channel<() -> Unit>(Channel.UNLIMITED)
        val closed = Channel<Unit>(Channel.UNLIMITED)
        val collector = launch {
            selection.readReceiptMessage.collectReadReceiptDialogs(selection::clearReadReceipt, { allowed }) { _, dismissed ->
                opened.trySend(dismissed)
                val close: () -> Unit = { closed.trySend(Unit) }
                close
            }
        }
        try {
            withTimeout(3000) {
                selection.showReadReceipt(message)
                val oldDismiss = opened.receive()
                allowed = false
                selection.clearReadReceipt()
                closed.receive()
                allowed = true
                assertNull(selection.readReceiptMessage.value)
                selection.showReadReceipt(message)
                val newDismiss = opened.receive()
                oldDismiss()
                assertSame(message, selection.readReceiptMessage.value)
                newDismiss()
                closed.receive()
                assertNull(selection.readReceiptMessage.value)
            }
        } finally {
            collector.cancelAndJoin()
        }
    }
}
