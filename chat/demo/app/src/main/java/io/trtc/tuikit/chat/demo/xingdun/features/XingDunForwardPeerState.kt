package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException

/** A response belongs only to the target list of this explicit send. No stored grants. */
internal object XingDunForwardPeerState {
    data class Peer(val state: String, val windowMillis: Long? = null)

    private fun parse(id: String, item: JsonObject): String {
        val target = item.getAsJsonPrimitive("peer_user_id")
        val state = item.getAsJsonPrimitive("state")
        require(target.isString && target.asString == id && state.isString)
        return state.asString
    }

    /** Only a direct foreground text may ask for a lease. Forward selections never request one. */
    suspend fun single(id: String, requestWindow: Boolean, read: suspend (Map<String, Any>) -> JsonObject): Peer {
        require(XingDunC2CDeletionPolicy.validID(id))
        val body = mutableMapOf<String, Any>("peer_user_id" to id)
        if (requestWindow) body["send_window"] = 1
        val item = read(body)
        val state = parse(id, item)
        if (!requestWindow || state != "active" || !item.has("send_window_ms")) return Peer(state)
        val raw = item.getAsJsonPrimitive("send_window_ms")
        require(raw.isNumber && raw.asString.matches(Regex("[1-9][0-9]{0,3}")))
        val millis = raw.asLong
        require(millis in 1L..5000L)
        return Peer(state, millis)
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
