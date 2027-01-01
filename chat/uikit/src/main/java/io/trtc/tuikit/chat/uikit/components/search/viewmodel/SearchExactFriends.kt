package io.trtc.tuikit.chat.uikit.components.search.viewmodel

import io.trtc.tuikit.atomicxcore.api.search.FriendSearchInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Public account IDs and phone numbers are resolved by the app inside the active friendship scope. */
object SearchExactFriendAccess {
    @Volatile internal var lookup: (suspend (String) -> List<FriendSearchInfo>)? = null
    fun setProvider(provider: (suspend (String) -> List<FriendSearchInfo>)?) { lookup = provider }
}

internal class SearchExactFriends {
    private val owner = SearchMessageVisibility.currentSessionKey()
    private var job: Job? = null
    val hits = MutableStateFlow<List<FriendSearchInfo>>(emptyList())

    fun submit(scope: CoroutineScope, query: String) {
        job?.cancel()
        hits.value = emptyList()
        val provider = SearchExactFriendAccess.lookup ?: return
        val keyword = query.trim()
        if (owner == null || keyword.isEmpty()) return
        job = scope.launch {
            delay(300)
            if (owner != SearchMessageVisibility.currentSessionKey()) return@launch
            val values = try {
                provider(keyword)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (isActive && provider === SearchExactFriendAccess.lookup && owner == SearchMessageVisibility.currentSessionKey()) {
                hits.value = values
            }
        }
    }

    companion object {
        fun merge(rows: List<FriendSearchInfo>, exact: List<FriendSearchInfo>): List<FriendSearchInfo> =
            if (exact.isEmpty()) rows else (exact + rows).distinctBy { it.userID }
    }
}
