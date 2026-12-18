package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Only a confirmed mandatory decision survives a launch failure. Never persist a URL
 * or turn a timeout, partial document, or an old build's decision into a new approval. */
internal class XingDunVersionGate(
    private val readRequired: () -> Boolean,
    private val writeRequired: (Boolean) -> Unit,
    private val fetch: suspend () -> JsonObject,
) {
    private val requests = XingDunRequestCoalescer<Unit, XingDunVersionCheckResult>()
    private val gson = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()

    fun required() = readRequired()

    suspend fun check(): XingDunVersionCheckResult {
        // The HTTP call itself runs inside this deadline. Cancelling its continuation
        // also cancels DNS/TLS/response work through executeCancellable.
        return withTimeoutOrNull(BUDGET_MS) {
            requests.run(Unit) {
                val data = fetch()
                currentCoroutineContext().ensureActive()
                val mandatory = data.flag("is_force") == true || data.flag("force_update") == true ||
                    data.flag("below_minimum") == true || data.get("update_type")?.asString == "required"
                if (mandatory) writeRequired(true)
                if (!mandatory) {
                    val hasUpdate = data.flag("has_update") ?: throw IOException("Missing version decision")
                    val expectedType = if (hasUpdate) "optional" else "none"
                    if (data.flag("is_force") != false ||
                        listOf("force_update", "below_minimum").any { data.has(it) && data.flag(it) == null } ||
                        (data.has("update_type") && data.get("update_type").asString != expectedType)
                    ) throw IOException("Invalid version decision")
                }
                val result = gson.fromJson(data, XingDunVersionCheckResult::class.java)
                if (!mandatory && result.hasUpdate && result.latestVersion == null) {
                    throw IOException("Missing update metadata")
                }
                if (!mandatory && required()) writeRequired(false)
                if (mandatory) result.copy(hasUpdate = true, isForce = true) else result
            }
        } ?: throw SocketTimeoutException("Version check deadline")
    }

    private fun JsonObject.flag(key: String): Boolean? = get(key)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
    }?.asBoolean

    companion object {
        const val BUDGET_MS = 4_000L
        private const val STARTUP_VALIDATION_TTL_MILLIS = 5 * 60 * 1000L

        fun canReuseStartupValidation(
            required: Boolean,
            scope: String,
            savedScope: String?,
            validatedAt: Long,
            now: Long,
        ) = !required && savedScope == scope && validatedAt > 0 &&
            now - validatedAt in 0..STARTUP_VALIDATION_TTL_MILLIS
    }
}
