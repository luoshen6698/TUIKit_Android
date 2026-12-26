package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.ForwardMessageOption
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageListStore
import io.trtc.tuikit.atomicxcore.api.message.MessageLoadDirection
import io.trtc.tuikit.atomicxcore.api.message.MessageLoadOption
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.atomicxcore.api.message.MessageType
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Atomic replaces its entire list on loadMessages(). Keep an independent live store that
 * never receives that call. Both stores continue to observe SDK deletes, recalls and edits.
 * Only the combined raw stream enters the existing account/deletion/notice checks.
 */
internal class MessageHistoryStore(
    private val scope: CoroutineScope,
    private val live: MessageListStore,
    private val createPage: () -> MessageListStore,
    private val group: Boolean,
    private val session: () -> String? = SearchMessageVisibility::currentSessionKey,
    private val timeoutMillis: Long = 10_000L,
) : MessageListStore() {
    private val owner = session()
    private val rows = MutableStateFlow<List<MessageInfo>>(emptyList())
    private val older = MutableStateFlow(false)
    private val newer = MutableStateFlow(false)
    override val state = live.state.copy(
        messageList = rows.asStateFlow(),
        hasOlderMessages = older.asStateFlow(),
        hasNewerMessages = newer.asStateFlow(),
    )
    override val messageEventFlow = live.messageEventFlow
    private var page: MessageListStore? = null
    private var observer: Job? = null
    private var spare: MessageListStore? = null
    private var paging = 0
    private val removed = hashSetOf<String>()
    private val revoked = hashSetOf<String>()
    private var previousLive = emptySet<String>()
    private var previousPage = emptySet<String>()
    private var generation = 0L
    private var pending = false
    private var located = false
    private var boundary = emptyList<String>()
    private val recovery = Mutex()
    private val textOrder = DirectTextOrder()

    fun confirmTextOrder(ids: List<String>) {
        if (group || located || newer.value || !currentSession() || ids.size < 2) return
        textOrder.confirm(ids, rows.value)
        publish()
    }

    fun currentSession() = owner == session() && (owner != null || !SearchMessageVisibility.hasDisplayProvider)

    init {
        scope.launch { live.state.messageList.collect { publish() } }
    }

    // Once a store is active it only appends/prepends pages. A disappearing ID is
    // a native deletion, not a reason to take the stale copy from the other store.
    private fun observeIDs(previous: Set<String>, list: List<MessageInfo>): Set<String> {
        val ids = hashSetOf<String>()
        for (row in list) {
            ids.add(row.msgID)
            when (row.status) {
                MessageStatus.DELETED -> removed.add(row.msgID)
                MessageStatus.REVOKED -> revoked.add(row.msgID)
                else -> Unit
            }
        }
        if (previous.isNotEmpty()) previous.filterNotTo(removed) { it in ids }
        return ids
    }

    private fun publish() {
        val source = page?.state
        if (!currentSession()) {
            rows.value = emptyList()
            older.value = false
            newer.value = false
            return
        }
        older.value = source?.hasOlderMessages?.value == true
        newer.value = source?.hasNewerMessages?.value == true
        val history = source?.messageList?.value.orEmpty()
        val arrivals = live.state.messageList.value
        if (previousPage.isNotEmpty() && history.isEmpty() ||
            previousLive.isNotEmpty() && arrivals.isEmpty() && history.isEmpty()) {
            // Do not restore a pre-clear snapshot whose response is still in flight.
            generation++
            pending = false
            boundary = emptyList()
        }
        previousPage = observeIDs(previousPage, history)
        previousLive = observeIDs(previousLive, arrivals)
        val combined = if (located || newer.value) history
            else textOrder.applyTo(mergeChatHistory(history, arrivals, group))
        rows.value = if (removed.isEmpty() && revoked.isEmpty()) combined else combined.filter {
            it.msgID !in removed && (it.msgID !in revoked || it.status == MessageStatus.REVOKED)
        }
    }

    private fun activate(store: MessageListStore, locating: Boolean, anchors: List<String>) {
        observer?.cancel()
        previousPage = emptySet()
        page = store
        located = locating && store.state.hasNewerMessages.value
        boundary = anchors
        publish()
        observer = scope.launch {
            val source = store.state
            combine(source.messageList, source.hasOlderMessages, source.hasNewerMessages) { _, _, _ -> Unit }
                .collect { if (page === store) publish() }
        }
    }

    override fun loadMessages(option: MessageLoadOption?, completion: CompletionHandler?) {
        val ticket = ++generation
        pending = true
        scope.launch {
            val fresh = spare ?: createPage()
            spare = null
            val ok = currentSession() && awaitPage { fresh.loadMessages(option, it) }
            if (ticket != generation || !currentSession()) {
                completion?.onFailure(-1, "History request superseded")
                return@launch
            }
            pending = false
            if (ok) {
                val locating = option?.cursor != null || option?.direction == MessageLoadDirection.BOTH
                activate(fresh, locating, fresh.state.messageList.value.anchorIDs())
                completion?.onSuccess()
            } else completion?.onFailure(-1, "History unavailable")
        }
    }

    override fun loadOlderMessages(completion: CompletionHandler?) = more(true, completion)
    override fun loadNewerMessages(completion: CompletionHandler?) = more(false, completion)

    private fun more(before: Boolean, completion: CompletionHandler?) {
        val source = page
        if (source == null || pending || !currentSession()) {
            completion?.onFailure(-1, "History unavailable")
            return
        }
        val ticket = generation
        paging++
        scope.launch {
            val ok = try {
                awaitPage { if (before) source.loadOlderMessages(it) else source.loadNewerMessages(it) }
            } finally {
                paging--
            }
            if (ok && ticket == generation && source === page && currentSession()) {
                if (!before && !source.state.hasNewerMessages.value) {
                    located = false
                    boundary = source.state.messageList.value.takeLast(20).anchorIDs()
                }
                publish()
                completion?.onSuccess()
            } else completion?.onFailure(-1, "History unavailable")
        }
    }

    /**
     * Walk back from latest to a boundary from a previously completed load. A message
     * delivered live during reconnect cannot by itself prove continuity. If repairing
     * a hole, also retain the user's already paged-in history and scroll position.
     */
    suspend fun reconcile(): Boolean = recovery.withLock {
        if (pending || paging > 0 || located || newer.value || !currentSession()) return@withLock false
        val ticket = generation
        val original = page
        fun current() = ticket == generation && page === original && currentSession() && paging == 0
        val existing = original?.state?.messageList?.value.orEmpty()
        val known = rows.value.mapTo(hashSetOf()) { it.msgID }
        val targets = boundary.filter { it in known }
        val candidate = spare ?: createPage()
        // A timed-out candidate must not be reused: its late callback can still write to it.
        spare = null
        if (!awaitPage { candidate.loadMessages(MessageLoadOption(direction = MessageLoadDirection.OLDER), it) } ||
            !current()) return@withLock false
        val snapshot = candidate.state
        val latest = snapshot.messageList.value.anchorIDs()
        val seen = hashSetOf<String>()

        suspend fun reach(anchors: List<String>): Boolean {
            // A deleted/expired anchor may vanish. Keep walking to a neighbouring
            // confirmed ID or exhaustion. Never use an arbitrary live overlap.
            while (snapshot.hasOlderMessages.value) {
                val loaded = snapshot.messageList.value
                if (anchors.isNotEmpty()) {
                    val overlap = loaded.indexOfFirst { it.msgID in anchors }
                    // A page ending on the second anchor can still have the first
                    // one just across its boundary. Read through that boundary.
                    if (overlap >= 0 && (loaded[overlap].msgID == anchors.first() ||
                            overlap >= anchors.size - 1)) break
                }
                val cursor = loaded.firstOrNull()?.msgID ?: return false
                if (!seen.add(cursor) || !awaitPage(candidate::loadOlderMessages) || !current()) return false
            }
            return true
        }

        // With no confirmed page (failed/empty first load), a full live tail
        // alone cannot disprove a preceding hole. A fresh empty view just opens normally.
        if (known.isNotEmpty() && !reach(targets)) return@withLock false
        val loaded = snapshot.messageList.value
        val anchor = loaded.firstOrNull { it.msgID in targets }?.msgID
        val gap = loaded.asReversed().takeWhile { it.msgID != anchor }
            .any { it.msgID.isNotBlank() && it.msgID !in known && it.msgID !in removed }
        if (gap || original == null || existing.isEmpty()) {
            val first = original?.state?.messageList?.value.orEmpty().anchorIDs()
            if (first.isNotEmpty() && !reach(first)) return@withLock false
            if (!current()) return@withLock false
            // A partially loaded probe must not truncate pages fetched while it ran.
            // An expired oldest ID can be absent even after paging past its timestamp.
            val start = original?.state?.messageList?.value?.firstOrNull()
            if (snapshot.hasOlderMessages.value && start != null &&
                snapshot.messageList.value.none { it.msgID == start.msgID } &&
                (snapshot.messageList.value.firstOrNull()?.timestamp ?: Long.MAX_VALUE) >=
                (start.timestamp ?: Long.MIN_VALUE)) return@withLock false
            activate(candidate, false, latest)
        } else {
            if (latest.isNotEmpty()) boundary = latest
            spare = candidate
        }
        true
    }

    private fun List<MessageInfo>.anchorIDs() = asSequence().filter {
        it.msgID.isNotBlank() && it.status != MessageStatus.SENDING && it.status != MessageStatus.SEND_FAIL
    }.take(4).map { it.msgID }.toList()

    private suspend fun awaitPage(request: (CompletionHandler) -> Unit): Boolean {
        val done = CompletableDeferred<Boolean>()
        return try {
            request(object : CompletionHandler {
                override fun onSuccess() { done.complete(true) }
                override fun onFailure(code: Int, desc: String) { done.complete(false) }
            })
            withTimeoutOrNull(timeoutMillis) { done.await() } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun deleteMessages(messageList: List<MessageInfo>, completion: CompletionHandler?) =
        live.deleteMessages(messageList, completion)

    override fun sendMessageReadReceipts(messageList: List<MessageInfo>, completion: CompletionHandler?) =
        live.sendMessageReadReceipts(messageList, completion)

    override fun forwardMessages(messageList: List<MessageInfo>, option: ForwardMessageOption,
                                 conversationID: String, completion: CompletionHandler?) =
        live.forwardMessages(messageList, option, conversationID, completion)
}

internal fun mergeChatHistory(history: List<MessageInfo>, live: List<MessageInfo>, group: Boolean): List<MessageInfo> {
    if (live.isEmpty() && history.size < 2) return history
    val combined = LinkedHashMap<Any, MessageInfo>(history.size + live.size)
    fun add(row: MessageInfo) {
        // An unassigned SDK ID is not a shared key, even for identical text in the same second.
        val key: Any = if (row.msgID.isBlank()) combined.size else row.msgID
        val prior = combined[key]
        if (prior?.status == MessageStatus.REVOKED || prior?.status == MessageStatus.DELETED) return
        if (prior?.status == MessageStatus.SEND_SUCCESS &&
            (row.status == MessageStatus.SENDING || row.status == MessageStatus.SEND_FAIL)) return
        combined[key] = row
    }
    history.forEach(::add)
    live.forEach(::add)
    // Once all group rows have cloud sequence numbers, device clock skew must not
    // reorder them. Pending rows retain the existing timestamp / insertion order.
    val sequenced = group && combined.values.all { (it.sequence ?: 0L) > 0L }
    if (sequenced) return combined.values.sortedBy { it.sequence }
    return combined.values.sortedWith(compareBy<MessageInfo> { it.timestamp ?: Long.MAX_VALUE }
        .thenBy { if (group) it.sequence ?: Long.MAX_VALUE else 0L })
}

// Atomic can give the last local send an earlier timestamp than its predecessors.
// C2C sequence numbers are local, so use only confirmed SDK IDs, never text or
// timestamps. Preserve every other slot, including references and failed sends.
internal class DirectTextOrder {
    private val order = linkedMapOf<String, Int>()

    fun confirm(oldestFirst: List<String>, current: List<MessageInfo>) {
        // A partial SDK reply may overlap an earlier batch. Never move an
        // existing ID past a later one. Retain only IDs still in this view
        // plus the latest lookup, which can precede the final UI callback.
        val retained = current.mapTo(hashSetOf()) { it.msgID }
        retained.addAll(oldestFirst)
        val ids = order.keys.filterTo(mutableListOf()) { it in retained }
        // Insert a newly resolved gap before its known successor, e.g.
        // [17, 19] followed by [17, 18, 19]. Keep older, absent IDs in place.
        var before = ids.size
        for (id in oldestFirst.asReversed()) {
            if (id.isBlank()) continue
            val known = ids.indexOf(id)
            if (known >= 0) before = known else ids.add(before, id)
        }
        order.clear()
        ids.forEachIndexed { index, id -> order[id] = index }
    }

    fun applyTo(rows: List<MessageInfo>): List<MessageInfo> {
        if (order.size < 2) return rows
        val slots = rows.indices.filter { i ->
            val m = rows[i]
            m.msgID in order && m.isSentBySelf && m.messageType == MessageType.TEXT &&
                m.quoteInfo == null && m.status == MessageStatus.SEND_SUCCESS
        }
        if (slots.size < 2 || (1 until slots.size).all {
                order.getValue(rows[slots[it - 1]].msgID) < order.getValue(rows[slots[it]].msgID) }) return rows
        val sorted = slots.sortedBy { order[rows[it].msgID] }
        val result = rows.toMutableList()
        slots.forEachIndexed { i, index -> result[index] = rows[sorted[i]] }
        return result
    }
}
