package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAdministratorContact
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunAdministratorCandidatesTest {
    private val gson = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()
    private val target = gson.fromJson(
        """{"user_id":"user_42","nickname":"群名片","profile_nickname":"青山","role":"member"}""",
        XingDunGroupMember::class.java,
    )
    private val contacts = gson.fromJson(
        """[{"tim_user_id":"user_42","custom_id":"Work-987","remark":"周末徒步","nickname":"湖畔"},
            {"tim_user_id":"outsider","remark":"外部成员"}]""",
        Array<XingDunAdministratorContact>::class.java,
    ).toList()
    private val other = XingDunGroupMember("user_51", "另一位")
    private val members = listOf(
        other, target, target.copy(userId = "owner", role = "owner"),
        target.copy(userId = "admin", role = "administrator"),
    )

    @Test
    fun searchesAllEligibleMembersByIdCardProfileFriendAndRemarkEvenFromRecent() {
        val picker = XingDunAdministratorCandidates(members, contacts)
        for (term in listOf("  USER_42 ", "名片", "青山", "湖畔", " 徒步 ", "work-98")) {
            assertEquals(term, listOf(target), picker.search(term, listOf(other.userId)))
            assertEquals(term, listOf(target), picker.search(term))
        }
        assertEquals(listOf(target), picker.search("徒步", emptyList()))
        assertTrue(picker.search("外部成员").isEmpty())
        assertTrue(picker.subtitle(target).contains("周末徒步"))
        assertTrue(picker.subtitle(target).contains(target.userId))
    }

    @Test
    fun clearingInputRestoresTabOrderAndExcludesPrivilegedMembers() {
        val picker = XingDunAdministratorCandidates(members, contacts)
        assertEquals(listOf(other, target), picker.search(" "))
        assertEquals(listOf(target, other), picker.search("", listOf("owner", "user_42", "admin", "user_51", "user_42")))
        assertTrue(picker.search("admin").isEmpty())
        assertTrue(picker.search("owner").isEmpty())
    }

    @Test
    fun oldResponsesAndMissingFriendLookupStillSupportOriginalSearchAndKeepRemarksPrivate() {
        val old = gson.fromJson("""{"user_id":"user_42","nickname":"旧名"}""", XingDunGroupMember::class.java)
        val first = XingDunAdministratorCandidates(listOf(old), contacts)
        val second = XingDunAdministratorCandidates(listOf(old))
        assertEquals(listOf(old), first.search("徒步"))
        assertTrue(second.search("徒步").isEmpty())
        assertFalse(second.subtitle(old).contains("徒步"))
        assertEquals(listOf(old), second.search("旧名"))
        assertEquals(listOf(old), second.search("42"))
    }

    @Test
    fun keepsDistinctPeopleWithSameNicknameAndFindsMatchesBeyondFirstMemberPage() {
        val group = (1..401).map { XingDunGroupMember("member_" + it, "同名") }
        val picker = XingDunAdministratorCandidates(group, listOf(contacts.first().copy(timUserId = "member_401")))
        assertEquals(401, picker.search("同名").size)
        assertEquals(listOf(group.last()), picker.search("周末", emptyList()))
    }
}
