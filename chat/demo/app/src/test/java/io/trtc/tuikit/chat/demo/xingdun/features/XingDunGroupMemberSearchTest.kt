package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAdministratorContact
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupDetail
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMemberPage
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMemberPager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunGroupMemberSearchTest {
    private val owner = XingDunGroupDetail(currentUserRole = "owner")
    private val admin = XingDunGroupDetail(currentUserRole = "administrator")
    private val target = XingDunGroupMember("Work-9x42", "南山群名片", profileNickname = "紫竹林")
    private val friend = XingDunAdministratorContact(target.userId, "LakeSide", "周末远足", "Club-574")
    private val contacts = listOf(friend, friend.copy(timUserId = "outside", remark = "群外好友")).associateBy { it.timUserId }

    @Test fun findsEveryPageAndLastMemberByAllFieldsBeforeApplyingDisplayLimit() = runBlocking {
        val total = 20_003
        val roster = XingDunGroupMemberPager.loadAll("invalid") { page ->
            val start = (page - 1) * 200
            val rows = (start until minOf(start + 200, total)).map {
                if (it == total - 1) target else XingDunGroupMember("user$it", "成员$it")
            }
            XingDunGroupMemberPage(total, rows, page)
        }
        for (viewer in listOf(owner, admin)) {
            for (term in listOf(" 9X4 ", "南山", "竹林", " 末远 ", "KESI", "ub-57")) {
                val result = viewer.searchMembers(roster.asSequence(), term, contacts)
                assertEquals(term, listOf(target), result.map { it.member })
            }
            assertEquals(roster, viewer.searchMembers(roster.asSequence(), " ", contacts).map { it.member })
            val matches = viewer.searchMembers(roster.asSequence(), "成员", contacts)
            assertEquals(roster.dropLast(1), matches.map { it.member })
        }
    }

    @Test fun nameCollisionsKeepDistinctAccountsAndAllRolesInRosterOrder() {
        val all = listOf(target.copy(userId = "o", role = "owner"), target.copy(userId = "a", role = "administrator"), target)
        val found = admin.searchMembers(all.asSequence(), "名片", contacts)
        assertEquals(all, found.map { it.member })
        assertEquals(all.map { it.userId }, found.map { it.subtitle })
        assertTrue(owner.searchMembers(all.asSequence(), "群外", contacts).isEmpty())
        assertTrue(owner.searchMembers(all.dropLast(1).asSequence(), "远足", contacts).isEmpty())
    }

    @Test fun remarksRemainViewerLocalAndUnavailableDirectoryDoesNotBlockOtherFields() {
        val others = mapOf(target.userId to friend.copy(remark = "晨练搭档"))
        val roster = sequenceOf(target)
        assertEquals("周末远足 · Work-9x42", owner.searchMembers(roster, "远足", contacts).single().subtitle)
        assertTrue(admin.searchMembers(roster, "远足", others).isEmpty())
        assertEquals("晨练搭档 · Work-9x42", admin.searchMembers(roster, "晨练", others).single().subtitle)
        assertEquals("紫竹林 · Work-9x42", admin.searchMembers(roster, "竹林", emptyMap()).single().subtitle)
        assertTrue(owner.searchMembers(roster, "周末", emptyMap()).isEmpty())
        assertNull(owner.searchMembers(roster, "", contacts).single().subtitle)
    }

    @Test fun regularOrUnknownRoleNeverSearchesPrivateFieldsEvenIfSupplied() {
        for (role in listOf("member", "unknown")) {
            val viewer = XingDunGroupDetail(currentUserRole = role)
            for (hidden in listOf("竹林", "周末", "lake", "club")) {
                assertTrue(viewer.searchMembers(sequenceOf(target), hidden, contacts).isEmpty())
            }
            for (term in listOf("9x4", "名片")) {
                assertEquals(GroupMemberMatch(target, null), viewer.searchMembers(sequenceOf(target), term, contacts).single())
            }
        }
    }
}
