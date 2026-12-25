package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAdministratorContact
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember

/** Only group membership grants eligibility. Friend fields are private to this picker. */
internal class XingDunAdministratorCandidates(
    members: List<XingDunGroupMember>,
    contacts: List<XingDunAdministratorContact> = emptyList(),
) {
    private val membersById = members.filter {
        it.role == XingDunGroupMemberPolicy.ROLE_MEMBER && it.userId.isNotBlank()
    }.associateBy { it.userId }
    private val friends = contacts.filter { it.timUserId in membersById }.associateBy { it.timUserId }

    /** The recent tab limits browsing only. A query must work even when recent chats failed to load. */
    fun search(query: String, recent: List<String>? = null): List<XingDunGroupMember> {
        val term = query.trim()
        if (term.isEmpty()) return recent?.distinct()?.mapNotNull(membersById::get) ?: membersById.values.toList()
        return membersById.values.filter { member ->
            val friend = friends[member.userId]
            member.userId.contains(term, ignoreCase = true) ||
                member.nickname.contains(term, ignoreCase = true) ||
                member.profileNickname?.contains(term, ignoreCase = true) == true ||
                friend?.nickname?.contains(term, ignoreCase = true) == true ||
                friend?.remark?.contains(term, ignoreCase = true) == true ||
                friend?.customId?.contains(term, ignoreCase = true) == true
        }
    }

    fun subtitle(member: XingDunGroupMember): String {
        val friend = friends[member.userId]
        return listOfNotNull(friend?.remark, member.profileNickname, friend?.nickname, friend?.customId, member.userId)
            .filter { it.isNotBlank() && it != member.nickname }
            .distinct().joinToString(" · ").ifBlank { member.userId }
    }
}
