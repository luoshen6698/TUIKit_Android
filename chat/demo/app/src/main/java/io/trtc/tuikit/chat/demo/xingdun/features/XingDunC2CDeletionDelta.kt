package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import java.io.IOException

/**
 * A durable cursor is only a starting point. Visibility always waits for a fresh, complete read.
 * All consumers share one account read. Events arriving during a read require one subsequent read.
 */
internal class XingDunC2CDeletionDelta(
    private val current: () -> XingDunMessageDisplayScope?,
    private val fetch: suspend (XingDunMessageDisplayScope, String, String) -> JsonObject,
    private val persist: (XingDunMessageDisplayScope, Map<String, Set<String>>, String) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val restore: (XingDunMessageDisplayScope) -> String = { "" },
    private val onRetry: (XingDunMessageDisplayScope, Long) -> Unit = { _, _ -> },
    private val onComplete: (XingDunMessageDisplayScope, Long, Boolean) -> Unit = { _, _, _ -> },
) {
    private data class State(
        val owner: XingDunMessageDisplayScope,
        val cursor: String = "",
        val through: Long = 0,
        val expires: Long = 0,
        val foreground: Long = 0,
        val retryAt: Long = 0,
        val unsupported: Boolean = false,
        val transient: Boolean = false,
        val failures: Int = 0,
    )

    private val lock = Mutex()
    private val serial = AtomicLong()
    private val foreground = AtomicLong()
    @Volatile private var state: State? = null

    // A real foreground transition needs one fresh proof, supplied by the SDK or first content page.
    // An in-flight read started before that transition cannot satisfy it.
    fun enterForeground() { foreground.incrementAndGet() }

    fun ready(owner: XingDunMessageDisplayScope): Boolean =
        state?.let { it.owner == owner && it.foreground == foreground.get() &&
            it.cursor.isNotEmpty() && clock() < it.expires } == true

    fun nextDelay(owner: XingDunMessageDisplayScope): Long {
        val current = state?.takeIf { it.owner == owner } ?: return PERIOD_MS
        // Delay a stale timer until the SDK or first content screen starts the resume read.
        if (current.foreground != foreground.get() && current.failures == 0) return PERIOD_MS
        return (maxOf(current.retryAt, current.expires) - clock()).coerceIn(1L, PERIOD_MS)
    }

    fun allowVisibleCheck(owner: XingDunMessageDisplayScope): Boolean =
        state?.let { it.owner == owner && (it.unsupported || it.transient && it.failures >= 2) } == true

    fun unsupported(owner: XingDunMessageDisplayScope): Boolean =
        state?.let { it.owner == owner && it.unsupported } == true

    suspend fun sync(owner: XingDunMessageDisplayScope, force: Boolean = false, event: Boolean = false): Boolean {
        val requested = serial.incrementAndGet()
        val observed = state
        return lock.withLock {
            check(current() == owner)
            val base = state?.takeIf { it.owner == owner } ?: State(owner)
            val now = clock()
            if (base.retryAt > now) return@withLock false
            if (ready(owner) && (base.through >= requested || !event && (!force || observed !== state))) return@withLock true
            try {
                if (event || force) delay(120) // Gather SDK reconnect, revocation and control bursts.
                check(current() == owner)
                val epoch = foreground.get()
                val through = serial.get()
                val startedAt = System.currentTimeMillis()
                var cursor = base.cursor.ifEmpty { restore(owner) }
                val reason = when {
                    base.failures > 0 -> "retry"
                    event -> "event"
                    base.cursor.isEmpty() -> "init"
                    now >= base.expires -> "timer"
                    else -> "resume"
                }
                val seen = hashSetOf(cursor)
                do {
                    check(current() == owner)
                    val page = fetch(owner, cursor, reason)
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
                    if (next != cursor) persist(owner, changes, next)
                    check(current() == owner)
                    cursor = next
                } while (more.asBoolean)
                val notify = !ready(owner)
                state = State(owner, cursor, through, clock() + PERIOD_MS, foreground = epoch)
                if (epoch != foreground.get()) return@withLock false
                onComplete(owner, startedAt, notify)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                check(current() == owner)
                val legacy = error is XingDunApiException && !error.isUnauthorized && error.httpStatus in listOf(404, 405)
                // A denial, malformed cursor page or disk failure never authorizes an alternate read.
                val transient = error is IOException || error is XingDunApiException &&
                    !error.isUnauthorized && (error.httpStatus ?: 0) in 500..599
                // Force, reconnect and hint paths share the same retry window.
                val wait = if (legacy) 300_000L else retryDelay(base.failures)
                state = base.copy(expires = Long.MIN_VALUE, retryAt = clock() + wait, unsupported = legacy,
                    transient = transient, failures = base.failures + 1)
                onRetry(owner, wait)
                false
            }
        }
    }

    private fun string(row: JsonObject, key: String): String {
        val value = row[key]
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString
    }

    companion object {
        const val PERIOD_MS = 600_000L
        fun retryDelay(failures: Int): Long = RETRIES[failures.coerceAtMost(RETRIES.lastIndex)]
        private val RETRIES = longArrayOf(2_000L, 10_000L, 30_000L, 60_000L)
    }
}
