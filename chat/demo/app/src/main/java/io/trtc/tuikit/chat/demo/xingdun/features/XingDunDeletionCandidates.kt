package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus

/** One foreground chat only. A historical SEND_SUCCESS is never evidence of a local send. */
internal class XingDunDeletionCandidates(private val interval: Long) {
    private val sending = mutableSetOf<String>()
    private val checked = mutableMapOf<String, Long>()
    private val localSuccess = mutableMapOf<String, Long>()

    fun clear() { sending.clear(); checked.clear(); localSuccess.clear() }
    fun verified(ids: Collection<String>, now: Long) { ids.forEach { localSuccess.remove(it); checked[it] = now } }

    fun due(rows: List<MessageInfo>, self: String, pinned: Set<String>, now: Long,
            control: (MessageInfo) -> Boolean, pending: (String) -> Boolean): Set<String> {
        val targets = pinned.toMutableSet()
        rows.mapNotNullTo(targets) { it.quoteInfo?.msgID }
        val ids = targets.toMutableSet()
        val live = mutableSetOf<String>()
        for (row in rows) {
            val id = row.msgID
            if (control(row)) continue
            if (row.isSentBySelf && self.isNotBlank() && self == row.from.userID) {
                when (row.status) {
                    MessageStatus.SENDING -> { live.add(id); continue }
                    MessageStatus.SEND_FAIL -> continue
                    MessageStatus.SEND_SUCCESS -> if (id in sending && id !in targets && !pending(id)) {
                        // Delay only the initial scan until the existing missed-event check.
                        localSuccess[id] = now
                    }
                    else -> Unit
                }
            } else localSuccess.remove(id)
            ids.add(id)
        }
        sending.clear()
        sending.addAll(live)
        checked.keys.retainAll(ids)
        localSuccess.keys.retainAll(ids)
        return ids.filterTo(linkedSetOf()) { id ->
            val local = localSuccess[id]?.takeIf { id !in targets && !pending(id) }
            (checked[id] ?: local)?.let { now - it !in 0L until interval } ?: true
        }
    }
}
