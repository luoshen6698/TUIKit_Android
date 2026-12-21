package io.trtc.tuikit.chat.uikit.components.messagelist.ui.layout

internal class MessageListBoundaryPagingPolicy(
    edgeThreshold: Int = DEFAULT_EDGE_THRESHOLD
) {
    private val edgeThreshold = edgeThreshold.coerceAtLeast(0)
    private var newerEdgeArmed = true
    private var olderEdgeArmed = true

    fun reset() {
        newerEdgeArmed = true
        olderEdgeArmed = true
    }

    fun shouldLoadNewer(firstVisibleItem: Int): Boolean {
        if (firstVisibleItem < 0) {
            return false
        }

        if (firstVisibleItem > edgeThreshold) {
            newerEdgeArmed = true
            return false
        }

        if (!newerEdgeArmed) {
            return false
        }
        newerEdgeArmed = false
        return true
    }

    fun rearmOlder() { olderEdgeArmed = true }

    fun shouldLoadOlder(lastVisibleItem: Int, totalItemCount: Int): Boolean {
        if (lastVisibleItem < 0 || totalItemCount <= 0) {
            return false
        }

        val edgePosition = totalItemCount - 1 - edgeThreshold
        if (lastVisibleItem < edgePosition) {
            olderEdgeArmed = true
            return false
        }

        if (!olderEdgeArmed) {
            return false
        }
        olderEdgeArmed = false
        return true
    }

    private companion object {
        const val DEFAULT_EDGE_THRESHOLD = 2
    }
}

/** An empty adapter cannot trigger the normal scroll boundary. Limit automatic SDK paging per view. */
internal class HiddenDirectHistoryPaging {
    enum class Action { NONE, LOAD, MANUAL }

    private var previous = emptySet<String>()
    private var attempts = 0
    private var failed = false

    fun failed() { failed = true }

    fun next(ids: Set<String>, verifiedHidden: Boolean, hasOlder: Boolean, manual: Boolean = false): Action {
        if (ids.isEmpty() || !verifiedHidden || !hasOlder) return Action.NONE
        if (manual) {
            previous = emptySet()
            attempts = 0
            failed = false
        }
        if (failed || attempts >= 3 || previous.containsAll(ids)) return Action.MANUAL
        previous = ids
        attempts++
        return Action.LOAD
    }
}

/**
 * Atomic returns oldest first. The display list is reversed and may have no rows at all.
 * Progress must come from the older end: a new arrival cannot unlock a stuck cursor.
 */
internal class GroupHistoryPaging {
    enum class Action { NONE, LOAD, MANUAL }
    private val requested = mutableSetOf<String>()
    private var previousVisible: String? = null
    private var failed = false
    private var edge = false

    fun onBoundary() { edge = true }
    fun failed() { failed = true }

    fun next(
        oldestRaw: String?, oldestVisible: String?, underfilled: Boolean,
        verified: Boolean, hasOlder: Boolean, manual: Boolean = false,
    ): Action {
        if (oldestRaw.isNullOrBlank() || !hasOlder) {
            reset()
            return Action.NONE
        }
        if (!verified) return Action.NONE
        if (manual) {
            reset()
            edge = true
        }
        // A scroll at the boundary can return another page of invisible notifications.
        // Keep following that page until the visible oldest row actually changes.
        if (edge && requested.isNotEmpty() && oldestVisible != previousVisible) edge = false
        if (!edge && !underfilled) {
            reset()
            return Action.NONE
        }
        if (failed || requested.size >= 3 || !requested.add(oldestRaw)) return Action.MANUAL
        previousVisible = oldestVisible
        return Action.LOAD
    }

    private fun reset() {
        requested.clear()
        previousVisible = null
        failed = false
        edge = false
    }
}
