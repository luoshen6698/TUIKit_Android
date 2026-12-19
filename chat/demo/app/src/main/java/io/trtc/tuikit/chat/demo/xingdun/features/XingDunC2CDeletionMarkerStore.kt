package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context

/** Durable, account-scoped authoritative tombstones. The same store is used by the debug acceptance flow. */
internal class XingDunC2CDeletionMarkerStore(
    context: Context,
    private val account: () -> String?,
    private val onChanged: (String) -> Unit = {},
) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "xingdun_c2c_authoritative_deletions_v1", Context.MODE_PRIVATE,
    )

    fun read(peer: String): Set<String> {
        if (!XingDunC2CDeletionPolicy.validID(peer)) return emptySet()
        val key = account() ?: return emptySet()
        return readForAccount(peer, key)
    }

    internal fun readForAccount(peer: String, account: String): Set<String> {
        if (!XingDunC2CDeletionPolicy.validID(peer)) return emptySet()
        return preferences.getStringSet("$account:$peer", emptySet()).orEmpty().toSet()
    }

    private var retryWrite = false

    fun remember(requestedAccount: String, peer: String, ids: Set<String>) =
        rememberPage(requestedAccount, mapOf(peer to ids))

    fun rememberPage(requestedAccount: String, changes: Map<String, Set<String>>) {
        val changed = mutableListOf<String>()
        val persisted = synchronized(preferences) {
            check(account() == requestedAccount) { "Session changed" }
            val editor = preferences.edit()
            for ((peer, ids) in changes) {
                require(XingDunC2CDeletionPolicy.validID(peer) && ids.all(XingDunC2CDeletionPolicy::validID))
                val key = "$requestedAccount:$peer"
                val previous = preferences.getStringSet(key, emptySet()).orEmpty()
                if (previous.containsAll(ids)) continue
                editor.putStringSet(key, previous + ids)
                changed.add(peer)
            }
            // SharedPreferences may update memory even if commit fails. A retry must flush that memory.
            if (retryWrite) editor.putLong("last_retry", System.nanoTime())
            else if (changed.isEmpty()) return
            retryWrite = true
            editor.commit().also { retryWrite = !it }
        }
        changed.forEach { onChanged("c2c_$it") }
        check(persisted) { "Deletion state was not persisted" }
    }
}
