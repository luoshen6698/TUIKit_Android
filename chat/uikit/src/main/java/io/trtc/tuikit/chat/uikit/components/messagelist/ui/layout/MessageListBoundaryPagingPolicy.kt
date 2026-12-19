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
