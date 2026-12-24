package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonArray
import com.google.gson.JsonElement

/** For directory display only. Never merge these rows into send pickers. */
internal data class RetainedContact(val id: String, val name: String, val avatar: String?, val blocked: Boolean)

internal fun retainedDirectory(reply: JsonElement, self: String): List<RetainedContact>? {
    if (reply.isJsonArray) return null // Legacy list. Read the existing own blacklist separately.
    val envelope = reply.asJsonObject
    val version = envelope.getAsJsonPrimitive("directory_version")
    require(version.isNumber && version.asString == "1")
    return retainedContacts(envelope.getAsJsonArray("contacts"), self, legacyBlacklist = false)
}

internal fun retainedContacts(rows: JsonArray, self: String, legacyBlacklist: Boolean = true): List<RetainedContact> =
    rows.mapNotNull { value ->
        val row = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
        fun text(key: String) = row[key]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.trim()?.takeIf { it.isNotEmpty() }
        val local = row["local_user_id"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toIntOrNull() ?: return@mapNotNull null
        val id = text("tim_user_id") ?: return@mapNotNull null
        if (local <= 0 || id == self || id != row["tim_user_id"].asString) return@mapNotNull null
        val blocked = legacyBlacklist || row.getAsJsonPrimitive("directory_blocked").also { require(it.isBoolean) }.asBoolean
        RetainedContact(id, text("remark") ?: text("nickname") ?: id,
            text("avatar")?.takeIf { it.startsWith("https://") }, blocked)
    }.distinctBy { it.id }
