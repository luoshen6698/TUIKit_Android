package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMUserFullInfo
import com.tencent.imsdk.v2.V2TIMUserStatus
import com.tencent.imsdk.v2.V2TIMValueCallback
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Resolve only the roster authorized by team/onlineCount, never locally cached group members. */
internal object XingDunGroupOnlineCount {
    suspend fun resolve(
        data: JsonObject?,
        viewer: String,
        current: () -> Boolean,
        status: suspend (List<String>) -> Map<String, Boolean?>? = { queryStatus(it) },
        visible: suspend (List<String>) -> Map<String, Boolean?>? = { queryVisibility(it) },
    ): Int? {
        if (data == null || !current()) return null
        val source = data.get("source")
        if (source == null) return XingDunChatPolicy.onlineCount(data)
        if (!source.isJsonPrimitive || !source.asJsonPrimitive.isString || source.asString != "sdk") return null
        val roster = data.get("member_user_ids")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val members = linkedSetOf<String>()
        for (row in roster) {
            if (!row.isJsonPrimitive || !row.asJsonPrimitive.isString || row.asString.isBlank()) return null
            members.add(row.asString)
        }
        if (viewer !in members) return null
        var count = 0
        for ((index, batch) in members.chunked(100).withIndex()) {
            if (index > 0) delay(300) // Leave room for active chats within the SDK query rate limit.
            if (!current()) return null
            val states = status(batch) ?: return null
            if (!current() || batch.any { states[it] == null }) return null
            val online = batch.filter { states[it] == true }
            if (online.isEmpty()) continue
            val flags = visible(online) ?: return null
            if (!current() || online.any { flags[it] == null }) return null
            count += online.count { flags[it] == true }
        }
        return count
    }

    private suspend fun queryStatus(ids: List<String>) =
        query<V2TIMUserStatus> { V2TIMManager.getInstance().getUserStatus(ids, it) }?.associate { row ->
            row.userID to when (row.statusType) {
                V2TIMUserStatus.V2TIM_USER_STATUS_ONLINE -> true
                V2TIMUserStatus.V2TIM_USER_STATUS_OFFLINE, V2TIMUserStatus.V2TIM_USER_STATUS_UNLOGINED -> false
                else -> null
            }
        }

    private suspend fun queryVisibility(ids: List<String>) =
        query<V2TIMUserFullInfo> { V2TIMManager.getInstance().getUsersInfo(ids, it) }?.associate { row ->
            row.userID to when (row.customInfo?.get("Stealth")?.decodeToString()) {
                null, "", "0" -> true // Same unset default as StealthProfiles.
                "1" -> false
                else -> null
            }
        }

    private suspend fun <T> query(call: (V2TIMValueCallback<List<T>>) -> Unit): List<T>? =
        withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine { continuation ->
                call(object : V2TIMValueCallback<List<T>> {
                    override fun onSuccess(rows: List<T>?) = continuation.resume(rows)
                    override fun onError(code: Int, desc: String?) = continuation.resume(null)
                })
            }
        }
}
