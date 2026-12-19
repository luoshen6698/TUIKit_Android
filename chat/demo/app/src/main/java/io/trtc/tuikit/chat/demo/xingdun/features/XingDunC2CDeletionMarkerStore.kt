package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import android.content.SharedPreferences
import java.util.zip.CRC32

/** Durable, account-scoped authoritative tombstones. The same store is used by the debug acceptance flow. */
internal class XingDunC2CDeletionMarkerStore(
    private val preferences: SharedPreferences,
    private val account: () -> String?,
    private val onChanged: (String) -> Unit = {},
) {
    constructor(context: Context, account: () -> String?, onChanged: (String) -> Unit = {}) : this(
        context.applicationContext.getSharedPreferences("xingdun_c2c_authoritative_deletions_v1", Context.MODE_PRIVATE),
        account, onChanged,
    )

    // Metadata keys cannot collide with existing marker keys, which start with a JSON account array.
    private fun cursorKey(owner: String) = "!cursor_v2:$owner"
    private fun checksumKey(owner: String) = "!index_v2:$owner"

    fun resumeCursor(owner: String): String = synchronized(preferences) {
        check(owner == account())
        if (retryWrite) return ""
        verifiedCursor(owner, preferences.all).orEmpty()
    }

    private fun verifiedCursor(owner: String, data: Map<String, *>): String? {
        val cursor = data[cursorKey(owner)] as? String ?: return null
        if (cursor.isBlank() || cursor.toByteArray().size > 128) return null
        val saved = data[checksumKey(owner)] as? Long ?: return null
        return cursor.takeIf { saved == checksum(owner, cursor, data) }
    }

    // Check accidental corruption, including an intact cursor paired with an incomplete or replaced set.
    // Stable ordering and length prefixes make peer and message boundaries unambiguous.
    private fun checksum(owner: String, cursor: String, data: Map<String, *>): Long? {
        val crc = CRC32()
        fun append(value: String) {
            val bytes = value.toByteArray()
            for (shift in 24 downTo 0 step 8) crc.update(bytes.size ushr shift)
            crc.update(bytes)
        }
        append(owner)
        append(cursor)
        val prefix = "$owner:"
        for (key in data.keys.filter { it.startsWith(prefix) }.sorted()) {
            val peer = key.removePrefix(prefix)
            if (!XingDunC2CDeletionPolicy.validID(peer)) return null
            val set = data[key] as? Set<*> ?: return null
            val ids = set.map { it as? String ?: return null }
            if (!ids.all(XingDunC2CDeletionPolicy::validID)) return null
            append(peer)
            append(ids.size.toString())
            ids.sorted().forEach(::append)
        }
        return crc.value
    }

    fun read(peer: String): Set<String> {
        if (!XingDunC2CDeletionPolicy.validID(peer)) return emptySet()
        val key = account() ?: return emptySet()
        return readForAccount(peer, key)
    }

    internal fun readForAccount(peer: String, account: String): Set<String> {
        if (!XingDunC2CDeletionPolicy.validID(peer)) return emptySet()
        val saved: Set<*> = try {
            preferences.getStringSet("$account:$peer", emptySet()).orEmpty()
        } catch (_: ClassCastException) {
            return emptySet() // The cursor also fails validation and the account is rebuilt from page one.
        }
        return saved.filterIsInstanceTo(linkedSetOf<String>())
    }

    private var retryWrite = false

    fun remember(requestedAccount: String, peer: String, ids: Set<String>) =
        rememberPage(requestedAccount, mapOf(peer to ids))

    fun rememberPage(requestedAccount: String, changes: Map<String, Set<String>>, cursor: String? = null) {
        val changed = mutableListOf<String>()
        val persisted = synchronized(preferences) {
            check(account() == requestedAccount) { "Session changed" }
            val editor = preferences.edit()
            val data = preferences.all.toMutableMap()
            // A point read cannot repair or re-certify an already incomplete account snapshot.
            val nextCursor = cursor ?: verifiedCursor(requestedAccount, data)
            for ((peer, ids) in changes) {
                require(XingDunC2CDeletionPolicy.validID(peer) && ids.all(XingDunC2CDeletionPolicy::validID))
                val key = "$requestedAccount:$peer"
                val previous = readForAccount(peer, requestedAccount)
                if (previous.containsAll(ids)) continue
                val merged = previous + ids
                data[key] = merged
                editor.putStringSet(key, merged)
                changed.add(peer)
            }
            if (cursor == null && changed.isEmpty() && !retryWrite) return
            if (nextCursor != null) {
                require(nextCursor.isNotBlank() && nextCursor.toByteArray().size <= 128)
                val fingerprint = checksum(requestedAccount, nextCursor, data)
                if (fingerprint == null) {
                    editor.remove(cursorKey(requestedAccount)).remove(checksumKey(requestedAccount))
                } else {
                    editor.putString(cursorKey(requestedAccount), nextCursor)
                    editor.putLong(checksumKey(requestedAccount), fingerprint)
                }
            }
            // SharedPreferences may update memory even if commit fails. A retry must flush that memory.
            if (retryWrite) editor.putLong("last_retry", System.nanoTime())
            retryWrite = true
            editor.commit().also { retryWrite = !it }
        }
        changed.forEach { onChanged("c2c_$it") }
        check(persisted) { "Deletion state was not persisted" }
    }
}
