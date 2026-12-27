package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAdministratorContact
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupDetail
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The endpoint returns the signed-in viewer's friends, not a shared group address book. */
internal suspend fun loadGroupSearchContacts(stillOwner: () -> Boolean) = withContext(Dispatchers.IO) {
    val session = checkNotNull(XingDunSessionManager.currentSession())
    check(stillOwner())
    XingDunSessionManager.apiClient().get<Array<XingDunAdministratorContact>>(
        session, "friend/list", emptyMap(), Array<XingDunAdministratorContact>::class.java,
    ).asList()
}

internal data class GroupMemberMatch(val member: XingDunGroupMember, private val matchedField: String?) {
    val subtitle: String?
        get() = when (matchedField) {
            null -> null
            member.nickname, member.userId -> member.userId.takeUnless { it == member.nickname }
            else -> "$matchedField · ${member.userId}"
        }
}

/** A display limit applies to matches, never to the roster being searched. */
internal fun XingDunGroupDetail.searchMembers(
    members: Sequence<XingDunGroupMember>,
    query: String,
    friends: Map<String, XingDunAdministratorContact>,
): List<GroupMemberMatch> {
    val term = query.trim()
    return members.mapNotNull { member ->
        if (term.isEmpty()) return@mapNotNull GroupMemberMatch(member, null)
        val field = member.matchingGroupField(term, canEditManagement, friends[member.userId])
            ?: return@mapNotNull null
        GroupMemberMatch(member, field.takeIf { canEditManagement })
    }.toList()
}

/** Return the matching field so a hidden nickname or personal remark explains the result. */
internal fun XingDunGroupMember.matchingGroupField(
    term: String,
    canSearchProfiles: Boolean,
    friend: XingDunAdministratorContact?,
): String? {
    fun String?.match() = this?.takeIf { it.contains(term, ignoreCase = true) }
    nickname.match()?.let { return it }
    userId.match()?.let { return it }
    if (!canSearchProfiles) return null
    return profileNickname.match() ?: friend?.remark.match() ?: friend?.nickname.match() ?: friend?.customId.match()
}
