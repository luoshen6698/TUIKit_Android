package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo
import io.trtc.tuikit.atomicxcore.api.contact.ContactStore
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.atomicxcore.api.login.UserProfile
import io.trtc.tuikit.atomicxcore.api.search.FriendSearchInfo
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal object XingDunExactFriendSearch {
    private val account = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")
    private val phone = Regex("[+]?[0-9]{5,20}")

    fun accepts(keyword: String) = account.matches(keyword) || phone.matches(keyword)

    fun ids(data: JsonObject): Set<String> = data.get("tim_user_ids")?.takeIf { it.isJsonArray }
        ?.asJsonArray?.mapNotNull { id ->
            id.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
        }?.toSet().orEmpty()

    fun matching(friends: List<ContactInfo>, ids: Set<String>): List<FriendSearchInfo> = friends
        .filter { it.userID in ids }
        .distinctBy { it.userID }
        .map {
            FriendSearchInfo(userID = it.userID, friendRemark = it.friendRemark,
                userInfo = UserProfile(userID = it.userID, nickname = it.nickname, avatarURL = it.avatarURL))
        }

    suspend fun search(keyword: String): List<FriendSearchInfo> {
        if (!accepts(keyword)) return emptyList()
        val auth = XingDunSessionManager.currentAuthenticationGeneration() ?: return emptyList()
        val session = XingDunSessionManager.currentSession() ?: return emptyList()
        fun current() = auth == XingDunSessionManager.currentAuthenticationGeneration() &&
            LoginStore.shared.loginState.loginUserInfo.value?.userID == session.timUserId
        if (!current()) return emptyList()
        val data = XingDunSessionManager.apiClient().post<JsonObject>(
            session, "user/searchFriendContact", mapOf("keyword" to keyword), JsonObject::class.java,
        )
        val ids = ids(data) - session.timUserId
        if (ids.isEmpty() || !current()) return emptyList()
        val contacts = ContactStore.shared
        if (!contacts.state.friendList.value.mapTo(hashSetOf()) { it.userID }.containsAll(ids)) {
            // The user may open search before the first contacts page has loaded.
            withTimeoutOrNull(5000) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    contacts.loadFriends(object : CompletionHandler {
                        override fun onSuccess() = continuation.resume(Unit)
                        override fun onFailure(code: Int, desc: String) = continuation.resume(Unit)
                    })
                }
            }
        }
        return if (current()) matching(contacts.state.friendList.value, ids) else emptyList()
    }
}
