package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel
import io.trtc.tuikit.chat.uikit.components.messagelist.model.LoadingState
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageListStore
import io.trtc.tuikit.atomicxcore.api.message.MessageLoadDirection
import io.trtc.tuikit.atomicxcore.api.message.MessageLoadOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class MessageListPagingController(
    private val loadMore: (MessageLoadDirection, CompletionHandler) -> Unit,
    private val hasOlderMessages: StateFlow<Boolean>,
    private val hasNewerMessages: StateFlow<Boolean>
) {
    constructor(
        messageListStore: MessageListStore,
        hasOlderMessages: StateFlow<Boolean>,
        hasNewerMessages: StateFlow<Boolean>
    ) : this(
        loadMore = { direction, completion ->
            when (direction) {
                MessageLoadDirection.OLDER -> messageListStore.loadOlderMessages(completion)
                MessageLoadDirection.NEWER -> messageListStore.loadNewerMessages(completion)
                MessageLoadDirection.BOTH -> messageListStore.loadMessages(
                    MessageLoadOption(direction = MessageLoadDirection.BOTH),
                    completion
                )
                else -> messageListStore.loadMessages(
                    MessageLoadOption(direction = MessageLoadDirection.BOTH),
                    completion
                )
            }
        },
        hasOlderMessages = hasOlderMessages,
        hasNewerMessages = hasNewerMessages
    )

    private val _loadingState = MutableStateFlow(LoadingState())
    val loadingState: StateFlow<LoadingState> = _loadingState.asStateFlow()

    private var olderRequest: CompletionHandler? = null

    // Release only the timed-out request. A late callback cannot finish a newer retry.
    @Synchronized
    private fun finishOlder(callback: CompletionHandler): Boolean {
        if (olderRequest !== callback) return false
        olderRequest = null
        updateLoadingState(true, false)
        return true
    }

    @Synchronized
    private fun begin(isOlder: Boolean, callback: CompletionHandler): Boolean {
        val current = _loadingState.value
        if (isOlder) {
            if (current.isLoadingOlder || !hasOlderMessages.value) return false
            olderRequest = callback
        } else if (current.isLoadingNewer || !hasNewerMessages.value) return false
        updateLoadingState(isOlder, true)
        return true
    }

    fun loadMoreMessages(
        direction: MessageLoadDirection,
        completion: CompletionHandler? = null
    ): (() -> Unit)? {
        val isOlder = direction == MessageLoadDirection.OLDER
        val callback = object : CompletionHandler {
            private fun finish(): Boolean {
                if (isOlder) return finishOlder(this)
                updateLoadingState(false, false)
                return true
            }
            override fun onSuccess() {
                if (finish()) completion?.onSuccess()
            }
            override fun onFailure(code: Int, desc: String) {
                if (finish()) completion?.onFailure(code, desc)
            }
        }
        if (!begin(isOlder, callback)) {
            completion?.onFailure(-1, "No more messages or loading in progress")
            return null
        }
        try {
            loadMore(direction, callback)
        } catch (error: RuntimeException) {
            callback.onFailure(-1, error.message.orEmpty())
        }
        return if (isOlder) ({ finishOlder(callback); Unit }) else null
    }

    @Synchronized
    private fun updateLoadingState(isOlder: Boolean, isLoading: Boolean) {
        _loadingState.value = if (isOlder) {
            _loadingState.value.copy(isLoadingOlder = isLoading)
        } else {
            _loadingState.value.copy(isLoadingNewer = isLoading)
        }
    }
}
