package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.chat.uikit.components.messagelist.utils.shouldShowReadReceiptIndicator
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive

internal class MessageListDialogStateStore(
    private val canViewReceipt: (MessageInfo) -> Boolean = { it.shouldShowReadReceiptIndicator() },
) {
    private val _longPressActionMessage = MutableStateFlow<MessageInfo?>(null)
    val longPressActionMessage: StateFlow<MessageInfo?> = _longPressActionMessage.asStateFlow()

    private val _onSingleMessageForward = MutableStateFlow<MessageInfo?>(null)
    val onSingleMessageForward: StateFlow<MessageInfo?> = _onSingleMessageForward.asStateFlow()

    private val _readReceiptMessage = MutableStateFlow<MessageInfo?>(null)
    val readReceiptMessage: StateFlow<MessageInfo?> = _readReceiptMessage.asStateFlow()

    private val _reactionDetailMessage = MutableStateFlow<MessageInfo?>(null)
    val reactionDetailMessage: StateFlow<MessageInfo?> = _reactionDetailMessage.asStateFlow()

    private val _showEmojiPickerForMessage = MutableStateFlow<MessageInfo?>(null)
    val showEmojiPickerForMessage: StateFlow<MessageInfo?> = _showEmojiPickerForMessage.asStateFlow()

    fun showLongPressAction(message: MessageInfo) {
        _longPressActionMessage.value = message
    }

    fun clearLongPressAction() {
        _longPressActionMessage.value = null
    }

    fun showSingleMessageForward(message: MessageInfo) {
        _onSingleMessageForward.value = message
    }

    fun clearSingleMessageForward() {
        _onSingleMessageForward.value = null
    }

    fun showReadReceipt(message: MessageInfo) {
        _readReceiptMessage.value = message.takeIf(canViewReceipt)
    }

    fun clearReadReceipt() {
        _readReceiptMessage.value = null
    }

    fun showReactionDetail(message: MessageInfo) {
        _reactionDetailMessage.value = message
    }

    fun clearReactionDetail() {
        _reactionDetailMessage.value = null
    }

    fun showEmojiPicker(message: MessageInfo) {
        _showEmojiPickerForMessage.value = message
    }

    fun clearEmojiPicker() {
        _showEmojiPickerForMessage.value = null
    }
}

internal suspend fun StateFlow<MessageInfo?>.collectReadReceiptDialogs(
    clear: () -> Unit,
    canView: (MessageInfo) -> Boolean = { it.shouldShowReadReceiptIndicator() },
    show: (MessageInfo, () -> Unit) -> (() -> Unit),
) {
    collectLatest { message ->
        if (message == null) return@collectLatest
        if (!canView(message)) {
            clear()
            return@collectLatest
        }
        val owner = currentCoroutineContext()
        val dismiss = show(message) {
            // Android can deliver a previous dialog's dismissal after the same message is reopened.
            if (owner.isActive && value === message) clear()
        }
        try {
            awaitCancellation()
        } finally {
            dismiss()
        }
    }
}
