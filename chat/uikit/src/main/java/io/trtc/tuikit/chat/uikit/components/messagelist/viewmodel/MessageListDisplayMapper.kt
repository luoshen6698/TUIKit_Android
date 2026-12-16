package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus

class MessageListDisplayMapper(
    private val reverseSource: Boolean = true,
    private val shouldDisplayMessage: (MessageInfo) -> Boolean = { true }
) {
    fun map(source: List<MessageInfo>): List<MessageInfo> = map(source, emptySet())

    internal fun map(source: List<MessageInfo>, confirmed: Set<String>): List<MessageInfo> {
        val orderedSource = if (reverseSource) {
            source.asReversed().asSequence()
        } else {
            source.asSequence()
        }
        return orderedSource
            .filter { !it.msgID.isNullOrEmpty() }
            .filter(shouldDisplayMessage)
            .distinctBy { it.msgID }
            // SDK models are mutable. DiffUtil needs an independent old status/receipt
            // to observe sending -> success/failure rather than comparing the same object.
            .map {
                val acknowledged = it.isSentBySelf && it.msgID in confirmed &&
                    (it.status == MessageStatus.SEND_FAIL || it.status == MessageStatus.SENDING)
                it.copy(status = if (acknowledged) MessageStatus.SEND_SUCCESS else it.status,
                    readReceiptInfo = it.readReceiptInfo?.copy())
            }
            .toList()
    }
}
