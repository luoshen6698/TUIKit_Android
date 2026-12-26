package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageInputStore
import io.trtc.tuikit.atomicxcore.api.message.SendMessagePayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owned by one login. Serialize persistence, including startup recovery, not network replies. */
internal class PlainTextDelivery(
    private val scope: CoroutineScope,
    private val queue: IMSendQueue,
    private val journal: TextJournal,
    private val current: () -> Boolean,
    private val reportFailure: () -> Unit,
    private val deliver: (SavedText, CompletionHandler) -> Unit = { item, callback ->
        MessageInputStore.create(item.conversation).sendMessage(
            SendMessagePayload.TextSendMessagePayload(item.text), item.option, callback)
    }
) {
    private val writes = Mutex()
    private val active = mutableSetOf<String>()
    // Local-only previews. The SDK owns the bubble from the first submission onwards.
    private val waiting = MutableStateFlow<List<SavedText>>(emptyList())
    val queued = waiting.asStateFlow()
    private val acknowledged = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val sentConversations = acknowledged.asSharedFlow()
    private var saving = 0
    private val recovery: Job
    var recoveryFailed = false
        private set
    val hasWork get() = !recovery.isCompleted || saving > 0 || active.isNotEmpty()

    fun clearPreviews() { waiting.value = emptyList() }


    init {
        scope.coroutineContext[Job]!!.invokeOnCompletion { journal.close() }
        recovery = scope.launch {
            writes.withLock {
                try {
                    journal.pending().flowOn(Dispatchers.IO).collect { item ->
                        if (current()) dispatch(item, null, null)
                        else withContext(Dispatchers.IO) { journal.finish(item.id, false) }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    recoveryFailed = true
                    if (current()) reportFailure()
                }
            }
        }
    }

    fun enqueue(item: SavedText, callback: CompletionHandler, saved: () -> Unit,
                savingFinished: () -> Unit = {},
                send: (CompletionHandler) -> Unit): Boolean {
        if (!current() || saving + queue.size >= 100) {
            savingFinished()
            callback.onFailure(-1, "Send unavailable")
            return false
        }
        saving++
        scope.launch {
            try {
                writes.withLock {
                    if (!current()) return@withLock
                    var persisted = false
                    try {
                        withContext(Dispatchers.IO) {
                            journal.save(item)
                            persisted = true
                        }
                        if (!current()) return@withLock
                        dispatch(item, callback, send)
                        persisted = false
                    } finally {
                        // Losing the login during the disk write must not leave a
                        // replayable row while the text is still in the composer.
                        if (persisted) withContext(NonCancellable + Dispatchers.IO) { journal.finish(item.id, false) }
                    }
                    saved()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (current()) callback.onFailure(-1, "Outbox unavailable") }
        }.invokeOnCompletion {
            saving--
            savingFinished()
        }
        return true
    }

    private fun dispatch(item: SavedText, callback: CompletionHandler?, send: ((CompletionHandler) -> Unit)?) {
        if (!active.add(item.id)) return
        waiting.value = waiting.value + item
        fun removePreview() {
            waiting.value = waiting.value.filterNot { it.id == item.id }
        }
        var claimed = false
        val completion = object : CompletionHandler {
            fun finish(success: Boolean) {
                if (success && current()) acknowledged.tryEmit(item.conversation)
                scope.launch {
                    if (!claimed) removePreview()
                    try { withContext(Dispatchers.IO) { journal.finish(item.id, success) } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { if (current()) reportFailure() }
                    finally { active.remove(item.id) }
                }
            }
            override fun onSuccess() {
                finish(true)
                callback?.onSuccess()
            }
            override fun onFailure(code: Int, desc: String) {
                finish(false)
                if (current()) callback?.onFailure(code, desc) ?: reportFailure()
            }
        }
        // On recovery check current permissions again, without a foreground grant.
        queue.submit(item.conversation, completion, textOnly = callback != null,
            savedAtMillis = item.created, onNoticeHandled = { completion.finish(false) },
            onLateSuccess = { if (current()) completion.finish(true) }) { handler ->
            if (!current()) return@submit handler.onFailure(-1, "Session changed")
            if (!claimed) {
                claimed = try { journal.claim(item.id) } catch (_: Exception) { false }
                if (!claimed) return@submit handler.onFailure(-1, "Outbox unavailable")
                removePreview()
            }
            if (send != null) send(handler) else deliver(item, handler)
        }
    }

    fun review(conversation: String, show: (String, () -> Unit) -> Unit) {
        scope.launch {
            try {
                val items = writes.withLock { withContext(Dispatchers.IO) { journal.review(conversation) } }
                if (!current()) return@launch
                val rows = items.filterNot { it.id in active }
                if (rows.isEmpty()) return@launch
                show(rows.joinToString("\n\n") { it.text }) {
                    scope.launch dismiss@{
                        if (!current()) return@dismiss
                        try { withContext(Dispatchers.IO) { rows.forEach { journal.finish(it.id, true) } } }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { if (current()) reportFailure() }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (current()) reportFailure() }
        }
    }
}
