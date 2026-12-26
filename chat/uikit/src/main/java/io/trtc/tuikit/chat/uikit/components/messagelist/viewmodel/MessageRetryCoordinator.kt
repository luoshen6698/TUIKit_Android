package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel

/** One local and cloud check, then at most one SDK submission for a failed local message. */
internal class MessageRetryCoordinator {
    data class Key(val account: String, val conversation: String, val id: String)
    private val pending = mutableMapOf<Key, Any>()

    fun <T : Any> retry(
        key: Key,
        lookup: (Key, (T?) -> Unit) -> Unit,
        stillFailed: (T) -> Boolean,
        verifyHistory: (T, (Boolean) -> Unit) -> Unit,
        submit: (T, () -> Unit) -> Unit,
        refresh: () -> Unit,
        authorize: ((Boolean) -> Unit) -> Unit = { it(true) },
        trackTransfer: (() -> (() -> Unit))? = null,
    ) {
        if (key.account.isBlank() || key.conversation.isBlank() || key.id.isBlank()) return
        val reading = Any()
        val checking = Any()
        val authorizing = Any()
        val sending = Any()
        synchronized(pending) {
            if (pending.containsKey(key)) return
            pending[key] = reading
        }
        val stopTracking = trackTransfer?.invoke()
        fun finish(phase: Any) {
            synchronized(pending) {
                if (pending[key] !== phase) return
                pending.remove(key)
            }
            stopTracking?.invoke()
            refresh()
        }
        fun guarded(phase: Any, action: () -> Unit) {
            try { action() } catch (_: RuntimeException) {
                // A synchronous SDK rejection must leave the original row retryable.
                finish(phase)
            }
        }
        guarded(reading) {
            lookup(key) local@{ original ->
                synchronized(pending) {
                    if (pending[key] !== reading) return@local
                    pending[key] = checking
                }
                guarded(checking) checkLocal@{
                    if (original == null || !stillFailed(original)) {
                        finish(checking)
                        return@checkLocal
                    }
                    verifyHistory(original) history@{ canRetry ->
                        synchronized(pending) {
                            if (pending[key] !== checking) return@history
                            pending[key] = authorizing
                        }
                        guarded(authorizing) checkCloud@{
                            if (!canRetry || !stillFailed(original)) {
                                finish(authorizing)
                                return@checkCloud
                            }
                            authorize permission@{ allowed ->
                                synchronized(pending) {
                                    if (pending[key] !== authorizing) return@permission
                                    pending[key] = sending
                                }
                                guarded(sending) {
                                    if (allowed && stillFailed(original)) submit(original) { finish(sending) }
                                    else finish(sending)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
