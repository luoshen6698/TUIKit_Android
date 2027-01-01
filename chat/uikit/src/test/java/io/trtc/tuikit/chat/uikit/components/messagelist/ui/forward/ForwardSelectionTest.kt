package io.trtc.tuikit.chat.uikit.components.messagelist.ui.forward

import io.trtc.tuikit.chat.uikit.components.messagelist.ui.forward.ForwardSelection.Target
import org.junit.Assert.*
import org.junit.Test

class ForwardSelectionTest {
    private fun target(key: String) = Target(key, "", key)

    @Test fun allFriendsAndGroupsDoNotDuplicateRecentTargets() {
        val selection = ForwardSelection()
        val friend = target("c2c_1")
        val friends = listOf(friend, target("c2c_2"), friend)
        val groups = listOf(target("group_1"), target("group_2"))
        assertTrue(selection.toggleAll(listOf(friend)))
        assertTrue(selection.toggleAll(friends))
        assertTrue(selection.toggleAll(groups))
        assertEquals(listOf("c2c_1", "c2c_2", "group_1", "group_2"), selection.ids)
        assertTrue(selection.toggleAll(friends))
        assertEquals(listOf("group_1", "group_2"), selection.ids)
        assertTrue(selection.replace(groups, listOf(groups.last())))
        assertEquals(listOf("group_2"), selection.ids)
        assertFalse(selection.includesAll(groups))
    }

    @Test fun overLimitNeverTruncatesOrChangesExistingSelection() {
        val selection = ForwardSelection()
        val friends = (1..199).map { target("c2c_" + it) }
        val groups = listOf(target("group_1"), target("group_2"))
        assertTrue(selection.toggleAll(friends))
        assertFalse(selection.toggleAll(groups))
        assertEquals(199, selection.ids.size)
        assertTrue(selection.replace(groups, listOf(groups.first())))
        assertEquals(200, selection.ids.size)
        val expected = selection.ids
        assertFalse(selection.toggleAll(listOf(groups.last())))
        assertFalse(selection.replace(groups, listOf(target("group_3"))))
        assertEquals(expected, selection.ids)
        assertTrue(selection.toggleAll(friends))
        assertEquals(listOf("group_1"), selection.ids)
    }
}
