package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus

internal data class XingDunMessageDisplayScope(val account: String, val generation: Long, val selfUserID: String) {
    fun groupKey(conversationID: String) = "$account:$generation:$conversationID"
}

/** A render-only scope; no identity or deletion set survives a batch. All callbacks remain on the caller thread. */
internal class XingDunMessageDisplayFilter(
    private val currentScope: () -> XingDunMessageDisplayScope?,
    private val deletedIDs: (String, XingDunMessageDisplayScope) -> Set<String>,
    private val visibility: XingDunGroupDeletionVisibilityState,
    private val revision: () -> Long,
    private val directReady: (XingDunMessageDisplayScope) -> Boolean = { true },
) {
    /** Only delivery readiness. The display mapper still enforces deletion and notice permissions. */
    fun groupHistoryCheck(conversationID: String): ((List<MessageInfo>) -> Boolean)? {
        val owner = currentScope() ?: return null
        if (XingDunGroupDeletionPolicy.group(conversationID) == null) return null
        val key = owner.groupKey(conversationID)
        return check@{ rows ->
            if (owner != currentScope()) return@check false
            val deleted by lazy { deletedIDs(conversationID, owner) }
            rows.all { row ->
                val id = row.msgID
                !XingDunGroupDeletionPolicy.validMessage(id) ||
                    visibility.canDisplay(key, id, deleted = false, ownSending = false, ownFailed = false) ||
                    id in deleted || XingDunCustomMessageParser.parse(row)?.isControl == true ||
                    row.isSentBySelf && row.from.userID == owner.selfUserID &&
                    (row.status == MessageStatus.SENDING || row.status == MessageStatus.SEND_FAIL)
            } && owner == currentScope()
        }
    }

    /** Only confirmed tombstones and control envelopes may advance a completely hidden SDK page. */
    fun directHistoryCheck(conversationID: String): ((List<MessageInfo>) -> Boolean)? {
        val owner = currentScope() ?: return null
        if (XingDunC2CDeletionPolicy.peer(conversationID, owner.selfUserID) == null) return null
        return check@{ rows ->
            if (rows.isEmpty() || owner != currentScope() || !directReady(owner)) return@check false
            val deleted = deletedIDs(conversationID, owner)
            rows.all { it.msgID.isNotBlank() && (it.msgID in deleted || XingDunCustomMessageParser.parse(it)?.isControl == true) } &&
                owner == currentScope()
        }
    }

    fun map(conversationID: String, messages: List<MessageInfo>, mapper: (List<MessageInfo>) -> List<MessageInfo>): List<MessageInfo> {
        if (!conversationID.startsWith("group_") && !conversationID.startsWith("c2c_")) return mapper(messages)
        val originalRevision = revision()
        val source = currentScope() ?: return emptyList()
        if (source.account.isBlank() || source.selfUserID.isBlank()) return emptyList()
        val group = conversationID.startsWith("group_")
        val requiresChecks = group || !directReady(source)
        val deleted = deletedIDs(conversationID, source).toSet()
        val key = source.groupKey(conversationID)
        val visible = messages.filter { message ->
            if (!requiresChecks) message.msgID !in deleted && !visibility.isPending(key, message.msgID) else {
                val own = message.isSentBySelf && message.from.userID == source.selfUserID
                visibility.canDisplay(key, message.msgID, message.msgID in deleted,
                    own && message.status == MessageStatus.SENDING, own && message.status == MessageStatus.SEND_FAIL)
            }
        }.map { message ->
            val quote = message.quoteInfo ?: return@map message
            if (quote.msgID in deleted || visibility.isPending(key, quote.msgID) || requiresChecks && !visibility.isChecked(key, quote.msgID)) {
                message.copy(quoteInfo = quote.copy(status = MessageStatus.DELETED, messagePayload = null))
            } else message
        }
        val result = mapper(visible)
        return if (source == currentScope() && originalRevision == revision()) result else emptyList()
    }
}
