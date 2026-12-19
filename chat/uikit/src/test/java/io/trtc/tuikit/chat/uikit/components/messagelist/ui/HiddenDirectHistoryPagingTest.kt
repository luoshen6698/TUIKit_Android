package io.trtc.tuikit.chat.uikit.components.messagelist.ui

import io.trtc.tuikit.chat.uikit.components.messagelist.ui.layout.MessageListBoundaryPagingPolicy
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.layout.HiddenDirectHistoryPaging
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.layout.HiddenDirectHistoryPaging.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenDirectHistoryPagingTest {
    private val hidden = (1..10).flatMap { listOf("deleted$it", "control$it") }

    @Test fun firstTwentyHiddenRowsDoNotStrandTheEarlierVisibleMessage() {
        val visible = hidden.filterNot { it.startsWith("deleted") || it.startsWith("control") }.toMutableList()
        assertEquals(false, MessageListBoundaryPagingPolicy().shouldLoadOlder(visible.lastIndex, visible.size))
        if (HiddenDirectHistoryPaging().next(hidden.toSet(), true, true) == Action.LOAD) visible.add("keep")
        assertEquals(listOf("keep"), visible)
    }

    @Test fun clearHistoryUnknownScopeAndExhaustionNeverPageEvenAfterClick() {
        val policy = HiddenDirectHistoryPaging()
        assertEquals(Action.NONE, policy.next(emptySet(), true, true, manual = true))
        assertEquals(Action.NONE, policy.next(hidden.toSet(), false, true, manual = true))
        assertEquals(Action.NONE, policy.next(hidden.toSet(), true, false, manual = true))
    }

    @Test fun repeatedSdkPagesAndErrorsStopUntilManualRetry() {
        val policy = HiddenDirectHistoryPaging()
        assertEquals(Action.LOAD, policy.next(hidden.toSet(), true, true))
        assertEquals(Action.MANUAL, policy.next(hidden.reversed().toSet(), true, true))
        assertEquals(Action.LOAD, policy.next(hidden.toSet(), true, true, manual = true))
        policy.failed()
        assertEquals(Action.MANUAL, policy.next(hidden.toSet() + "older", true, true))
        assertEquals(Action.LOAD, policy.next(hidden.toSet() + "older", true, true, manual = true))
    }

    @Test fun longRunsApplyABudgetAndAllowContinuing() {
        val policy = HiddenDirectHistoryPaging()
        repeat(3) { assertEquals(Action.LOAD, policy.next(hidden.toSet() + "older$it", true, true)) }
        val last = hidden.toSet() + "older3"
        assertEquals(Action.MANUAL, policy.next(last, true, true))
        assertEquals(Action.LOAD, policy.next(last, true, true, manual = true))
    }
}
