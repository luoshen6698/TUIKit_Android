package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.trtc.tuikit.chat.uikit.components.config.GroupCreationPolicy
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.util.UUID

internal fun JsonObject.creationPolicy(scope: String): GroupCreationPolicy {
    val capacity = get("capacity").asString.toInt()
    val reserved = get("reserved").asString.toInt()
    val automatic = get("auto_friend")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
    require(capacity in 2..6000 && reserved in 1..2 && reserved <= capacity)
    require(automatic.isEmpty() || reserved == 2)
    return GroupCreationPolicy(capacity - reserved, automatic, scope, get("creation_idempotent")?.asBoolean == true)
}

internal data class GroupImport(
    val state: String,
    val total: Int,
    val joined: Int,
    val pending: List<String>,
    val failed: List<String>
)

internal data class CreatedGroup(val groupID: String, val progress: GroupImport?) {
    companion object {
        fun parse(data: JsonObject, owner: String, groupID: String? = null): CreatedGroup {
            val id = data.get("group_id").asString
            require(id.isNotBlank() && (groupID == null || id == groupID))
            require(data.get("owner_user_id").asString == owner)
            val progress = data.get("member_import")?.takeUnless { it.isJsonNull }?.asJsonObject?.let { value ->
                val state = value.get("state").asString
                val total = value.get("total").asString.toInt()
                val joined = value.get("joined").asString.toInt()
                val pending = value.getAsJsonArray("pending_user_ids").map { it.asString }
                val failed = value.getAsJsonArray("failed_user_ids").map { it.asString }
                val remaining = pending + failed
                require(state in setOf("completed", "pending", "partial"))
                require(total in 0..6000 && joined in 0..total)
                require(remaining.none { it.isBlank() } && remaining.distinct().size == total - joined &&
                    remaining.size == total - joined)
                require(state != "completed" || joined == total)
                GroupImport(state, total, joined, pending, failed)
            }
            return CreatedGroup(id, progress)
        }
    }
}

internal suspend fun readGroupImport(
    client: XingDunApiClient,
    session: XingDunStoredSession,
    groupID: String? = null,
    requestID: String? = null,
    retry: Boolean = false,
): CreatedGroup {
    require((groupID == null) != (requestID == null) && (!retry || groupID != null))
    val result = client.post<JsonObject>(session, if (retry) "team/create-retry" else "team/create-progress",
        if (groupID != null) mapOf("group_id" to groupID) else mapOf("client_request_id" to requestID),
        JsonObject::class.java)
    return CreatedGroup.parse(result, session.timUserId, groupID)
}

internal class UncertainCreation : Exception()
internal class CreationStorageUnavailable : Exception()

/** One persisted receipt per account and intent. Persist only hashes and a random key, never the contact list. */
internal class GroupCreationReceipts(
    private val read: (String) -> String?,
    private val commit: (String, String?) -> Boolean,
) {
    data class Receipt(val key: String, val value: String) {
        val id get() = value.substringAfter(':')
        val replayable get() = value.startsWith("1:")
    }

    private val busy = mutableSetOf<String>()

    // A terminated activity can recover its last unacknowledged result without reselecting contacts.
    // This path is read-only on the server, including on 404 and 409.
    suspend fun resume(account: String, query: suspend (String) -> CreatedGroup): Pair<Receipt, CreatedGroup>? {
        val key = read("last:$account") ?: return null
        if (!key.startsWith("$account:")) return null
        val receipt = Receipt(key, read(key) ?: return null)
        try {
            return receipt to query(receipt.id)
        } catch (error: XingDunApiException) {
            when (error.businessCode) {
                404 -> return null
                422 -> { forget(receipt); return null }
                else -> throw UncertainCreation()
            }
        }
    }

    @Synchronized fun forget(receipt: Receipt) {
        if (read(receipt.key) == receipt.value) {
            val pointer = "last:" + receipt.key.substringBefore(':')
            if (read(pointer) == receipt.key) commit(pointer, null)
            commit(receipt.key, null)
        }
    }

    suspend fun submit(
        key: String,
        idempotent: Boolean,
        query: suspend (String) -> CreatedGroup,
        prepare: () -> Unit = {},
        create: suspend (String) -> CreatedGroup,
    ): Pair<Receipt, CreatedGroup> {
        if (!synchronized(this) { busy.add(key) }) throw UncertainCreation()
        try {
            val previous = read(key)
            val receipt = Receipt(key, previous ?: ((if (idempotent) "1:" else "0:") +
                UUID.randomUUID().toString().replace("-", "")))
            if (previous != null) {
                try {
                    return receipt to query(receipt.id)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    when ((error as? XingDunApiException)?.businessCode) {
                        422 -> { forget(receipt); throw error }
                        // Only an explicit repeat on a server that supports the same durable key may write.
                        404 -> if (!idempotent || !receipt.replayable) throw UncertainCreation()
                        else -> throw UncertainCreation()
                    }
                }
            }
            prepare() // A local avatar failure cannot leave an unsent operation in doubt.
            if (!commit(key, receipt.value) || !commit("last:" + key.substringBefore(':'), key)) {
                throw CreationStorageUnavailable()
            }
            try {
                return receipt to create(receipt.id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if ((error as? XingDunApiException)?.businessCode == 422) {
                    forget(receipt)
                    throw error
                }
                // Never POST a second create on timeout. Query exactly this request even on an invalid response.
                try {
                    return receipt to query(receipt.id)
                } catch (lookup: CancellationException) {
                    throw lookup
                } catch (lookup: Exception) {
                    val code = (lookup as? XingDunApiException)?.businessCode
                    if (code == 422) { forget(receipt); throw lookup }
                    if (code == 404 && error is XingDunApiException && error.businessCode == 400) throw error
                    throw UncertainCreation()
                }
            }
        } finally {
            synchronized(this) { busy.remove(key) }
        }
    }

    companion object {
        private fun digest(value: JsonArray) = MessageDigest.getInstance("SHA-256")
            .digest(value.toString().toByteArray()).joinToString("") { "%02x".format(it) }

        fun account(tenant: String, appID: Int, owner: String) =
            digest(JsonArray().apply { add(tenant); add(appID); add(owner) })

        fun key(tenant: String, appID: Int, owner: String, name: String, contacts: List<String>): String {
            val account = account(tenant, appID, owner)
            val canonical = JsonArray().apply {
                add(account); add(name.trim())
                contacts.distinct().sorted().forEach { add(it) }
            }
            return "$account:" + digest(canonical)
        }
    }
}

internal suspend fun inviteInBatches(ids: List<String>, send: suspend (List<String>) -> Unit) {
    require(ids.isNotEmpty() && ids.none { it.isBlank() })
    for (batch in ids.distinct().chunked(100)) send(batch)
}
