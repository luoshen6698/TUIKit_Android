package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class XingDunC2CDeletionMarkerStoreTest {
    private val first = "tenant-one:sdk:alice"
    private var owner = first
    private val disk = mutableMapOf<String, Any>()
    private var commits = 0
    private var failWrite = false

    // SharedPreferences publishes memory before commit() reports whether the disk was updated.
    private fun process(): XingDunC2CDeletionMarkerStore {
        val memory = disk.toMutableMap()
        val changes = mutableMapOf<String, Any>()
        val pref = Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "getAll" -> memory.toMap()
                "edit" -> proxy
                "getString", "getStringSet", "getLong" -> memory[args[0]] ?: args[1]
                "contains" -> memory.containsKey(args[0])
                "putString", "putStringSet", "putLong" -> {
                    changes[args[0] as String] = args[1]
                    proxy
                }
                "remove" -> {
                    memory.remove(args[0] as String)
                    proxy
                }
                "commit" -> {
                    commits++
                    memory.putAll(changes)
                    changes.clear()
                    if (!failWrite) {
                        disk.clear()
                        disk.putAll(memory)
                    }
                    !failWrite
                }
                else -> error(method.name)
            }
        } as SharedPreferences
        return XingDunC2CDeletionMarkerStore(pref, { owner })
    }

    @Test fun cursorAndPositiveIndexShareOneCommitAndNeverCrossAccounts() {
        val store = process()
        assertEquals("", store.resumeCursor(first))
        store.rememberPage(first, mapOf("bob" to setOf("A"), "carol" to setOf("B")), "v1")
        assertEquals(1, commits)
        store.remember(first, "bob", setOf("A", "C"))
        val restart = process()
        assertEquals("v1", restart.resumeCursor(first))
        assertEquals(setOf("A", "C"), restart.read("bob"))
        assertEquals(setOf("B"), restart.read("carol"))
        owner = "tenant-two:sdk:alice"
        assertEquals("", restart.resumeCursor(owner))
        assertTrue(restart.read("bob").isEmpty())
        assertThrows(IllegalStateException::class.java) { restart.rememberPage(first, emptyMap(), "v2") }
        restart.rememberPage(owner, emptyMap(), "none")
        assertEquals("none", process().resumeCursor(owner))
        owner = first
        disk.remove("$owner:carol")
        assertEquals("", process().resumeCursor(owner))
        assertEquals(setOf("A", "C"), process().read("bob"))
    }

    @Test fun malformedOrSameLengthChangesCannotReuseAnIntactCursor() {
        val page = mapOf("bob" to setOf("A", "B"), "cursor_v2" to setOf("C"))
        process().rememberPage(first, page, "v0")
        val valid = disk.toMap()
        val cursor = valid.entries.single { it.value == "v0" }.key
        val checksum = valid.entries.single { it.value is Long }.key
        val key = "$first:bob"
        for ((corruptKey, corruptValue) in listOf(
            key to setOf("A", "D"), key to "invalid", key to setOf(42),
            cursor to "v7", cursor to 0, checksum to "invalid",
        )) {
            disk.putAll(valid)
            disk[corruptKey] = corruptValue
            val store = process()
            assertEquals("", store.resumeCursor(first))
            store.remember(first, "bob", setOf("NEW"))
            assertEquals("", process().resumeCursor(first))
            store.rememberPage(first, page, "v1")
            assertEquals("v1", process().resumeCursor(first))
            assertTrue(process().read("bob").containsAll(listOf("A", "B", "NEW")))
        }
    }

    @Test fun failedWriteCannotAdvanceTheTrustedCursorAndRetryFlushesTheEntirePage() {
        val store = process()
        store.rememberPage(first, emptyMap(), "v0")
        failWrite = true
        val page = mapOf("bob" to setOf("A"))
        assertThrows(IllegalStateException::class.java) { store.rememberPage(first, page, "v1") }
        assertEquals("", store.resumeCursor(first))
        assertEquals("v0", process().resumeCursor(first))
        assertTrue(process().read("bob").isEmpty())
        failWrite = false
        store.rememberPage(first, page, "v1")
        assertEquals("v1", process().resumeCursor(first))
        assertEquals(setOf("A"), process().read("bob"))
    }
}
