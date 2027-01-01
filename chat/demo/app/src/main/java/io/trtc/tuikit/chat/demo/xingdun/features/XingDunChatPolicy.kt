package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.uikit.components.common.ConversationIDUtil

internal object XingDunChatPolicy {
    const val SDK_WINDOW_SECONDS = 120
    private const val MAX_SECONDS = 6 * 3600

    private fun number(value: JsonObject?, field: String): Int? = value?.get(field)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull()

    fun recallWindow(value: JsonObject?): Int =
        number(value, "recall_window_seconds")?.takeIf { it in 1..MAX_SECONDS } ?: SDK_WINDOW_SECONDS

    fun onlineCount(value: JsonObject?): Int? = number(value, "online_count")?.takeIf { it >= 0 }

    enum class Recall { SDK, SERVER, EXPIRED }

    fun route(timestampSeconds: Long?, nowSeconds: Long, window: Int): Recall {
        // Preserve the SDK's own checks for legacy messages with no usable timestamp.
        if (timestampSeconds == null || timestampSeconds <= 0L) return Recall.SDK
        val elapsed = nowSeconds - timestampSeconds
        val limit = window.takeIf { it in 1..MAX_SECONDS } ?: SDK_WINDOW_SECONDS
        return when {
            elapsed > limit -> Recall.EXPIRED
            elapsed > SDK_WINDOW_SECONDS -> Recall.SERVER
            else -> Recall.SDK
        }
    }

    fun recallBody(conversation: String, messageID: String): Map<String, String> {
        val group = ConversationIDUtil.groupId(conversation)
        val peer = ConversationIDUtil.userId(conversation)
        require(messageID.isNotBlank() && (group.isNotBlank() || peer.isNotBlank()))
        return mapOf("message_server_id" to messageID, "group_id" to group, "peer_id" to peer)
    }

    fun recalled(value: JsonObject?): Boolean = value?.get("recalled")
        ?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true
}
