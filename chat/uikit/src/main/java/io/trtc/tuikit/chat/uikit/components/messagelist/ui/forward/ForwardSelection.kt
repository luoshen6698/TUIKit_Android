package io.trtc.tuikit.chat.uikit.components.messagelist.ui.forward

/** One canonical selection across recent conversations, friends and joined groups. */
internal class ForwardSelection {
    data class Target(val key: String, val avatarUrl: String, val fallback: String)

    private var selected = linkedMapOf<String, Target>()
    val items get() = selected.values
    val ids get() = selected.keys.toList()

    operator fun contains(id: String) = id in selected
    fun includesAll(category: List<Target>) = category.isNotEmpty() && category.all { it.key in selected }

    fun toggleAll(category: List<Target>): Boolean =
        replace(category, if (includesAll(category)) emptyList() else category)

    // Commit atomically. A full selection must never silently become a partial send.
    fun replace(category: List<Target>, chosen: List<Target>): Boolean {
        val available = category.mapTo(hashSetOf()) { it.key }
        val next = LinkedHashMap(selected)
        next.keys.removeAll(available)
        chosen.forEach {
            if (it.key.isBlank() || it.key !in available) return false
            next[it.key] = it
            if (next.size > MAX_TARGETS) return false
        }
        selected = next
        return true
    }

    companion object {
        const val MAX_TARGETS = 200
    }
}
