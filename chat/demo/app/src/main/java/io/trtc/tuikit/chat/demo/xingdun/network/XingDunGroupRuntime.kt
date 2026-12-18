package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.tencent.imsdk.v2.V2TIMGroupInfoResult
import com.tencent.imsdk.v2.V2TIMGroupMemberFullInfo
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMValueCallback
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunUiSession
import java.io.StringReader
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** A policy may describe public permissions only. Never infer private assignment from a role. */
internal data class XingDunGroupPolicy(val revision: Long, val detail: XingDunGroupDetail) {
    companion object {
        private val fields = setOf("v","r","m","i","a","p","h","d","c","n","q","f","u","b")

        fun parse(raw: ByteArray?, group: String, role: String, allMuted: Boolean): XingDunGroupPolicy? {
            if (raw == null || raw.size !in 1..512 || raw.any { it.toInt() !in 32..126 } ||
                group.isBlank() || role !in setOf("owner", "administrator", "member")) return null
            return runCatching {
                val data = mutableMapOf<String, Long>()
                JsonReader(StringReader(raw.toString(Charsets.US_ASCII))).use { reader ->
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        require(key in fields && key !in data && reader.peek() == JsonToken.NUMBER)
                        data[key] = reader.nextString().toLong()
                    }
                    reader.endObject()
                    require(reader.peek() == JsonToken.END_DOCUMENT)
                }
                require(data.keys == fields && data["v"] == 1L)
                val rev = data.getValue("r")
                require(rev in 1L..9_007_199_254_740_991L)
                val mute = data.getValue("m")
                require(mute in 0L..2L && allMuted == (mute != 0L))
                fun mode(key: String) = data.getValue(key).also {
                    require(it in 1L..2L || (key == "q" && it == 3L))
                }.toInt()
                XingDunGroupPolicy(rev, XingDunGroupDetail(
                    groupId = group, groupType = "Public", currentUserRole = role,
                    muteAll = allMuted, muteAllLevel = mute.toInt(),
                    inviteMode = mode("i"), atAllMode = mode("a"), pinMessageMode = mode("p"),
                    historyQueryMode = mode("h"), deleteMessageMode = mode("d"), memberPrivateChat = mode("c"),
                    groupNoticeVisibility = mode("n"), groupReceiptVisibility = mode("q"),
                    viewMemberCardMode = mode("f"), updateTeamMode = mode("u"), beInviteMode = mode("b"),
                ))
            }.getOrNull()
        }
    }
}

internal object XingDunGroupRuntime {
    private data class Key(val owner: String, val group: String)
    private val requests = XingDunRequestCoalescer<Pair<Key, Long>, XingDunGroupDetail>()
    private val members = XingDunRequestCoalescer<Pair<Key, Long>, V2TIMGroupMemberFullInfo>()
    private data class NativeSnapshot(val policy: XingDunGroupPolicy?, val muteUntil: Long)

    fun serverSeconds(): Long = V2TIMManager.getInstance().serverTime.takeIf { it > 0L }
        ?: System.currentTimeMillis() / 1000

    private suspend fun selfMember(owner: XingDunUiSession, group: String, stamp: Long): V2TIMGroupMemberFullInfo =
        members.run(Key(owner.scopeKey, group) to stamp) {
            val result = read<V2TIMGroupMemberFullInfo> {
                V2TIMManager.getGroupManager().getGroupMembersInfo(group, listOf(owner.timUserId), it)
            }
            check(result != null && result.userID == owner.timUserId && result.muteUntil >= 0 &&
                result.role in setOf(V2TIMGroupMemberFullInfo.V2TIM_GROUP_MEMBER_ROLE_OWNER,
                    V2TIMGroupMemberFullInfo.V2TIM_GROUP_MEMBER_ROLE_ADMIN,
                    V2TIMGroupMemberFullInfo.V2TIM_GROUP_MEMBER_ROLE_MEMBER))
            result
        }

    // A cached public group policy contains no authority over an individual's mute.
    suspend fun currentUserMuteUntil(group: String): Long {
        val owner = checkNotNull(XingDunSessionManager.currentUiSession())
        check(sdkMatches(owner))
        val stamp = generation.get()
        val member = checkNotNull(withTimeoutOrNull(2_500L) { selfMember(owner, group, stamp) })
        check(owner.scopeKey == XingDunSessionManager.currentUiSession()?.scopeKey &&
            stamp == generation.get() && sdkMatches(owner))
        return member.muteUntil
    }
    private val revisions = object : LinkedHashMap<Key, Long>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Long>?) = size > 256
    }
    private val generation = java.util.concurrent.atomic.AtomicLong()

    fun invalidate() { generation.incrementAndGet() }
    fun clear() {
        invalidate()
        synchronized(revisions) { revisions.clear() }
    }

    /** Used only for send and chat presentation. Management actions always check the server. */
    suspend fun load(group: String): XingDunGroupDetail {
        val owner = checkNotNull(XingDunSessionManager.currentUiSession())
        val key = Key(owner.scopeKey, group)
        val stamp = generation.get()
        val result = requests.run(key to stamp) {
            check(sdkMatches(owner))
            // The tenant detail endpoint has no self mute. A missing SDK member must
            // never be interpreted as an unrestricted user, even on the compatibility path.
            val snapshot = checkNotNull(withTimeoutOrNull(2_500L) { nativePolicy(owner, group, stamp) })
            val current = snapshot.policy?.takeIf {
                synchronized(revisions) {
                    if (stamp != generation.get() || it.revision < (revisions[key] ?: 0L)) false
                    else { revisions[key] = it.revision; true }
                }
            }?.detail
            // Strict mute requires a private confirmation for a potentially exempt administrator.
            val effective = if (current != null && !(current.muteAllLevel == 2 && current.canEditManagement)) current
            else {
                val session = checkNotNull(XingDunSessionManager.currentSession())
                check(owner.scopeKey == XingDunSessionManager.currentUiSession()?.scopeKey)
                val detail = XingDunSessionManager.apiClient().get<XingDunGroupDetail>(
                    session, "team/detail", mapOf("team_id" to group), XingDunGroupDetail::class.java)
                check(detail.groupId == group && detail.currentUserRole in setOf("owner", "administrator", "member") &&
                    detail.muteAllLevel in 0..2 && detail.muteAll == (detail.muteAllLevel > 0))
                if (current != null) {
                    check(detail.currentUserRole == current.currentUserRole && detail.muteAllLevel == 2)
                    current.copy(currentUserIsAssignedCs = detail.currentUserIsAssignedCs &&
                        detail.assignedCustomerServiceUserId == owner.timUserId,
                        assignedCustomerServiceUserId = detail.assignedCustomerServiceUserId)
                } else detail
            }
            effective.copy(currentUserMuteUntil = snapshot.muteUntil)
        }
        check(owner.scopeKey == XingDunSessionManager.currentUiSession()?.scopeKey &&
            stamp == generation.get() && sdkMatches(owner))
        return result
    }

    private fun sdkMatches(owner: XingDunUiSession) =
        io.trtc.tuikit.atomicxcore.api.login.LoginStore.shared.sdkAppID == owner.sdkAppId &&
            V2TIMManager.getInstance().loginUser == owner.timUserId &&
            V2TIMManager.getInstance().loginStatus == V2TIMManager.V2TIM_STATUS_LOGINED

    private suspend fun nativePolicy(owner: XingDunUiSession, group: String, stamp: Long): NativeSnapshot = coroutineScope {
        val manager = V2TIMManager.getGroupManager()
        val info = async {
            read<V2TIMGroupInfoResult> { manager.getGroupsInfo(listOf(group), it) }
        }
        val member = selfMember(owner, group, stamp)
        val profile = info.await()?.takeIf { it.resultCode == 0 }?.groupInfo
        if (profile == null || profile.groupID != group || profile.groupType != "Public" ||
            (profile.role != 0 && member.role != profile.role)) {
            return@coroutineScope NativeSnapshot(null, member.muteUntil)
        }
        val role = when (member.role) {
            V2TIMGroupMemberFullInfo.V2TIM_GROUP_MEMBER_ROLE_OWNER -> "owner"
            V2TIMGroupMemberFullInfo.V2TIM_GROUP_MEMBER_ROLE_ADMIN -> "administrator"
            V2TIMGroupMemberFullInfo.V2TIM_GROUP_MEMBER_ROLE_MEMBER -> "member"
            else -> error("Unexpected SDK membership")
        }
        NativeSnapshot(
            XingDunGroupPolicy.parse(profile.customInfo?.get("XYFPolicy"), group, role, profile.isAllMuted),
            member.muteUntil,
        )
    }

    private suspend fun <T> read(start: (V2TIMValueCallback<List<T>>) -> Unit): T? =
        suspendCancellableCoroutine { continuation ->
            start(object : V2TIMValueCallback<List<T>> {
                override fun onSuccess(values: List<T>?) {
                    if (continuation.isActive) continuation.resume(values?.singleOrNull())
                }
                override fun onError(code: Int, desc: String?) {
                    if (continuation.isActive) continuation.resume(null)
                }
            })
        }
}
