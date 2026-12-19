package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Only positive marks survive process death. A cursor never outlives the complete set it covers.
 * All consumers share one account read. Events arriving during a read require one subsequent read.
 */
internal class XingDunC2CDeletionDelta(
    private val current: () -> XingDunMessageDisplayScope?,
    private val fetch: suspend (XingDunMessageDisplayScope, String) -> JsonObject,
    private val persist: (XingDunMessageDisplayScope, Map<String, Set<String>>) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onComplete: (XingDunMessageDisplayScope, Long, Boolean) -> Unit = { _, _, _ -> },
) {
    private data class State(
        val owner: XingDunMessageDisplayScope,
        val cursor: String = "",
        val through: Long = 0,
        val expires: Long = 0,
        val retryAt: Long = 0,
        val unsupported: Boolean = false,
    )

    private val lock = Mutex()
    private val serial = AtomicLong()
    @Volatile private var state: State? = null

    fun ready(owner: XingDunMessageDisplayScope): Boolean =
        state?.let { it.owner == owner && it.cursor.isNotEmpty() && clock() < it.expires } == true

    fun unsupported(owner: XingDunMessageDisplayScope): Boolean =
        state?.let { it.owner == owner && it.unsupported } == true

    suspend fun sync(owner: XingDunMessageDisplayScope, force: Boolean = false, event: Boolean = false): Boolean {
        val requested = serial.incrementAndGet()
        val observed = state
        return lock.withLock {
            check(current() == owner)
            val base = state?.takeIf { it.owner == owner } ?: State(owner)
            val now = clock()
            if (base.retryAt > now && (base.unsupported || !force || observed !== state)) return@withLock false
            if (ready(owner) && (base.through >= requested || !event && (!force || observed !== state))) return@withLock true
            try {
                if (event || force) delay(120) // Gather SDK reconnect, revocation and control bursts.
                check(current() == owner)
                val through = serial.get()
                val startedAt = System.currentTimeMillis()
                var cursor = base.cursor
                val seen = hashSetOf(cursor)
                do {
                    val page = fetch(owner, cursor)
                    check(current() == owner)
                    require(page.keySet() == setOf("cursor", "has_more", "items"))
                    val next = string(page, "cursor")
                    require(next.isNotBlank() && next.toByteArray().size <= 128)
                    val more = page["has_more"]
                    require(more.isJsonPrimitive && more.asJsonPrimitive.isBoolean)
                    val rows = page["items"].asJsonArray
                    require(rows.size() <= 100 && (!more.asBoolean || rows.size() > 0))
                    require((!more.asBoolean && rows.size() == 0 && next == cursor) || seen.add(next))
                    val changes = linkedMapOf<String, Set<String>>()
                    var total = 0
                    for (item in rows) {
                        val row = item.asJsonObject
                        require(row.keySet() == setOf("peer_user_id", "message_ids"))
                        val peer = string(row, "peer_user_id")
                        require(XingDunC2CDeletionPolicy.validID(peer) && peer != owner.selfUserID && peer !in changes)
                        val values = row["message_ids"].asJsonArray
                        total += values.size()
                        require(values.size() > 0 && total <= 100)
                        changes[peer] = values.mapTo(linkedSetOf()) {
                            require(it.isJsonPrimitive && it.asJsonPrimitive.isString)
                            it.asString.also { id -> require(XingDunC2CDeletionPolicy.validID(id)) }
                        }
                    }
                    if (changes.isNotEmpty()) persist(owner, changes)
                    check(current() == owner)
                    cursor = next
                } while (more.asBoolean)
                val notify = !ready(owner)
                state = State(owner, cursor, through, clock() + PERIOD_MS)
                onComplete(owner, startedAt, notify)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                check(current() == owner)
                val legacy = error is XingDunApiException && !error.isUnauthorized && error.httpStatus in listOf(404, 405)
                // Retry from the last completed cursor. Never interpret a failed read as zero deletions.
                state = base.copy(expires = Long.MIN_VALUE, retryAt = clock() + if (legacy) PERIOD_MS else 15_000L, unsupported = legacy)
                false
            }
        }
    }

    private fun string(row: JsonObject, key: String): String {
        val value = row[key]
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString
    }

    companion object { const val PERIOD_MS = 300_000L }
}
