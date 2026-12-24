package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue

/** A response belongs only to the target list of this explicit send. No stored grants. */
internal object XingDunForwardPeerState {
    data class Peer(val state: String, val windowMillis: Long? = null, val proof: IMSendQueue.Proof? = null)

    private fun JsonObject.string(name: String): String =
        getAsJsonPrimitive(name).also { require(it.isString) }.asString

    fun revokedId(data: String): String? = runCatching {
        val root = JsonParser.parseString(data).asJsonObject
        require(root.string("xd_type") == "config_refresh" && root.get("xd_version").toString() == "1")
        val payload = root.getAsJsonObject("payload")
        require(payload.string("scope") == "c2c_revoke")
        payload.string("grant_id").takeIf { it.matches(Regex("[a-f0-9]{32}")) }
    }.getOrNull()

    private fun parse(id: String, item: JsonObject): String {
        val target = item.getAsJsonPrimitive("peer_user_id")
        val state = item.getAsJsonPrimitive("state")
        require(target.isString && target.asString == id && state.isString)
        if (state.asString == "deactivated") return "deactivated"
        if (state.asString == "unavailable" && item.has("reason")) {
            return when (val reason = item.string("reason")) {
                "self_blocked", "recipient_rejected" -> reason
                else -> "unavailable"
            }
        }
        if (state.asString != "active" || item.has("reason")) return "unavailable"
        for (field in listOf("blocked_by_peer", "is_blocked")) {
            if (item.has(field) && item[field] != com.google.gson.JsonPrimitive(false)) return "unavailable"
        }
        return "active"
    }

    /** Only a direct foreground text may ask for a lease. Forward selections never request one. */
    suspend fun single(id: String, requestWindow: Boolean, read: suspend (Map<String, Any>) -> JsonObject): Peer {
        require(XingDunC2CDeletionPolicy.validID(id))
        val body = mutableMapOf<String, Any>("peer_user_id" to id)
        if (requestWindow) {
            body["send_window"] = 1
            body["revoke_version"] = 1
        }
        val item = read(body)
        val state = parse(id, item)
        if (!requestWindow || state != "active" || !item.has("send_window_ms")) return Peer(state)
        val raw = item.getAsJsonPrimitive("send_window_ms")
        require(raw.isNumber && raw.asString.matches(Regex("[1-9][0-9]{0,4}")))
        val millis = raw.asLong
        require(millis in 1L..60_000L)
        val proof = if (millis > 5000L) IMSendQueue.Proof(item.string("send_grant_id"), item.string("send_grant_key")) else null
        return Peer(state, millis, proof)
    }

    suspend fun check(ids: List<String>, read: suspend (Map<String, Any>) -> JsonObject): String {
        require(ids.size in 1..32 && ids.all(XingDunC2CDeletionPolicy::validID) && ids.distinct() == ids)
        if (ids.size == 1) return single(ids.single(), false, read).state
        val data = try {
            read(mapOf("peer_user_ids" to ids))
        } catch (error: XingDunApiException) {
            // Only the legacy missing-single-target response indicates absence of this contract.
            if (error.httpStatus !in listOf(200, 400) || error.businessCode != 400 || error.message != "单聊目标无效") throw error
            var firstAnswer = 0L
            for (id in ids) {
                val state = check(listOf(id), read)
                if (state != "active") return state
                val now = System.nanoTime()
                if (id == ids.first()) firstAnswer = now
                if (now - firstAnswer !in 0L until 1_000_000_000L) return "unavailable"
            }
            return "active"
        }
        val results = data.getAsJsonArray("results")
        require(results.size() == ids.size)
        val states = ids.mapIndexed { index, id ->
            val row = results[index]
            if (row.isJsonNull) "unavailable" else parse(id, row.asJsonObject)
        }
        return states.firstOrNull { it != "active" } ?: "active"
    }
}
