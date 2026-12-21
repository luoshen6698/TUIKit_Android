package io.trtc.tuikit.chat.uikit.components.messagelist.ui

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageLoadDirection
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.layout.GroupHistoryPaging
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.layout.GroupHistoryPaging.Action
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.layout.MessageListBoundaryPagingPolicy
import io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel.MessageListDisplayMapper
import io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel.MessageListPagingController
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class GroupHistoryPagingTest {
    @Test fun allHiddenAndShortGroupsCanRequestOlderMessagesWithoutScrolling() {
        // A page of 20 notifications, and the earlier page with only text + picture visible.
        val mapper = MessageListDisplayMapper { (it.sequence ?: 0L) <= 2999L }
        fun page(range: LongRange) = range.map { MessageInfo(msgID = "m$it", sequence = it) }
        for (end in listOf(3020L, 3017L)) {
            val raw = page(end - 19..end)
            val visible = mapper.map(raw)
            assertEquals(if (end == 3020L) 0 else 2, visible.size)
            val policy = GroupHistoryPaging()
            assertEquals(Action.LOAD, policy.next(raw.first().msgID, visible.lastOrNull()?.msgID, true, true, true))
            val combined = page(2981..end - 18) + raw + raw.last()
            val rendered = mapper.map(combined)
            assertEquals((2999L downTo 2981L).toList(), rendered.map { it.sequence })
            assertEquals(Action.NONE, policy.next("m2981", rendered.last().msgID, false, true, true))
        }
    }

    @Test fun userScrollingAcrossHiddenPagesIsIndependentOfNewArrivals() {
        val policy = GroupHistoryPaging()
        assertEquals(Action.NONE, policy.next("120", "120", false, true, true))
        policy.onBoundary()
        assertEquals(Action.LOAD, policy.next("120", "120", false, true, true))
        assertEquals(Action.NONE, policy.next("100", "120", false, false, true))
        assertEquals(Action.LOAD, policy.next("100", "120", false, true, true))
        assertEquals(Action.MANUAL, policy.next("100", "120", false, true, true))
        assertEquals(Action.LOAD, policy.next("100", "120", false, true, true, manual = true))
        assertEquals(Action.NONE, policy.next("80", "80", false, true, true))
    }

    @Test fun noPollingOnFailedOrRepeatedResponsesAndNoFetchAfterClear() {
        val policy = GroupHistoryPaging()
        assertEquals(Action.NONE, policy.next(null, null, true, true, true))
        assertEquals(Action.NONE, policy.next("1", null, true, false, true))
        repeat(3) { assertEquals(Action.LOAD, policy.next("m${3-it}", null, true, true, true)) }
        assertEquals(Action.MANUAL, policy.next("m0", null, true, true, true))
        assertEquals(Action.LOAD, policy.next("m0", null, true, true, true, true))
        policy.failed()
        assertEquals(Action.MANUAL, policy.next("m0", null, true, true, true))
        assertEquals(Action.NONE, policy.next("m0", null, true, true, false, true))
        assertEquals(Action.NONE, policy.next(null, null, true, true, true, true))
        val edge = MessageListBoundaryPagingPolicy()
        assertTrue(edge.shouldLoadOlder(19,20))
        assertFalse(edge.shouldLoadOlder(19,20))
        edge.rearmOlder()
        assertTrue(edge.shouldLoadOlder(19,20))
    }

    @Test fun timedOutCallbacksCannotEndTheNextRequestAndDuplicateScrollDoesNotRefetch() {
        val calls = mutableListOf<CompletionHandler>()
        val paging = MessageListPagingController({ _, callback -> calls += callback },
            MutableStateFlow(true), MutableStateFlow(false))
        val older = MessageLoadDirection.OLDER
        val timeout = requireNotNull(paging.loadMoreMessages(older))
        paging.loadMoreMessages(older)
        assertEquals(1, calls.size)
        timeout()
        assertFalse(paging.loadingState.value.isLoadingOlder)
        paging.loadMoreMessages(older)
        calls.first().onSuccess()
        assertTrue(paging.loadingState.value.isLoadingOlder)
        calls.last().onFailure(1, "offline")
        assertFalse(paging.loadingState.value.isLoadingOlder)
        paging.loadMoreMessages(older)
        calls.last().onSuccess()
        assertEquals(3, calls.size)
        assertFalse(paging.loadingState.value.isLoadingOlder)
    }
}
