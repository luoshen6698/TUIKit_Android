package io.trtc.tuikit.chat.demo.xingdun.features

import java.util.concurrent.ConcurrentHashMap

/** Process-only negative checks and bounded hints. Durable positive records are deliberately owned elsewhere. */
internal class XingDunGroupDeletionVisibilityState(private val clock: () -> Long = System::currentTimeMillis) {
    private val checked = ConcurrentHashMap<String, MutableSet<String>>()
    private val liveSending = ConcurrentHashMap<String, MutableSet<String>>()
    private val pending = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    fun checked(
        scope: String, ids: Set<String>, requestStartedAt: Long = clock(),
        watchedIDs: Set<String> = emptySet(), onWatchedChange: () -> Unit = {},
    ): Boolean {
        val verified = checked.getOrPut(scope) { ConcurrentHashMap.newKeySet() }
        var changed = false
        var refresh = false
        ids.forEach { id ->
            if (verified.add(id)) {
                changed = true
                if (id in watchedIDs) refresh = true
            }
            // A hint can temporarily remove a pin from the cache. Recheck it on release
            // even when it no longer appears amongst the currently visible pin IDs.
            val deadline = pending[scope]?.get(id)
            if (deadline != null && requestStartedAt >= deadline && pending[scope]?.remove(id, deadline) == true) {
                changed = true
                refresh = true
            }
        }
        if (refresh) onWatchedChange()
        return changed
    }
    fun isChecked(scope: String, id: String) = id in checked[scope].orEmpty()
    fun hold(scope: String, ids: Set<String>, waitMillis: Long = 11_000): Boolean {
        val targets = pending.getOrPut(scope) { ConcurrentHashMap() }
        val deadline = clock() + waitMillis
        var changed = false
        ids.forEach { id ->
            if (targets.putIfAbsent(id, deadline) == null) changed = true
            else targets.merge(id, deadline, ::maxOf)
        }
        return changed
    }
    fun release(scope: String, ids: Set<String>, started: Long): Boolean {
        val targets = pending[scope] ?: return false
        var changed = false
        ids.forEach { id ->
            val deadline = targets[id]
            if (deadline != null && started >= deadline && targets.remove(id, deadline)) changed = true
        }
        return changed
    }
    fun isPending(scope: String, id: String) = pending[scope]?.containsKey(id) == true

    /** Only an account snapshot started after the hint can release it. Keep newer and other-owner holds. */
    fun releaseDirect(owner: XingDunMessageDisplayScope, started: Long): Set<String> {
        val prefix = owner.groupKey("")
        val changed = mutableSetOf<String>()
        pending.forEach { (key, ids) ->
            if (key.startsWith(prefix + "c2c_") && release(key, ids.keys, started)) changed.add(key.removePrefix(prefix))
        }
        return changed
    }

    fun canDisplay(scope: String, id: String, deleted: Boolean, ownSending: Boolean, ownFailed: Boolean): Boolean {
        if (deleted || isPending(scope, id)) return false
        if (ownSending) liveSending.getOrPut(scope) { ConcurrentHashMap.newKeySet() }.add(id)
        if (ownFailed) liveSending[scope]?.remove(id)
        return isChecked(scope, id) || id in liveSending[scope].orEmpty() || ownFailed
    }
    fun clear() { checked.clear(); liveSending.clear(); pending.clear() }
}
