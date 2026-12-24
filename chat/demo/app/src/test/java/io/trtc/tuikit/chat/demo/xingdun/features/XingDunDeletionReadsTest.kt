package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.Gson
import com.google.gson.JsonObject
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageQuoteInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageSenderInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class XingDunDeletionReadsTest {
    private fun json(vararg values: Pair<String, Any?>) = Gson().toJsonTree(mapOf(*values)).asJsonObject
    private fun reply(path: String, body: Map<String, Any>): JsonObject =
        if (path.endsWith("deletionSync")) json("results" to body["queries"]) else Gson().toJsonTree(body - "delta_version" - "cursor").asJsonObject

    @Test fun groupDeltaRequiresSameOwnerAndRangeAndResetsAfterGaps() = runBlocking {
        var owner = "A"
        val ids = (1..100).map { "id$it" }
        val tag = "a".repeat(64) + ":"
        var now = 1L
        val ranges = XingDunGroupDeletionRanges { now }
        suspend fun read(from: String, to: String, reset: Boolean, deleted: List<String>, group: String = "g",
                         range: List<String> = ids) = ranges.read(owner, group, range.toSet(), { true }) {
            assertEquals(from, it)
            json("group_id" to group, "message_ids" to deleted, "cursor" to to, "reset" to reset)
        }
        assertEquals(9, read("", tag+9, true, ids.take(9)).size)
        assertEquals(ids.take(17).toSet(), read(tag+9, tag+17, false, ids.slice(9..16), range=ids.reversed()))
        assertTrue(runCatching { read(tag+17, tag+16, false, emptyList()) }.isFailure)
        assertTrue(runCatching { read("", tag+18, false, emptyList()) }.isFailure)
        assertTrue(runCatching { read("", tag+18, true, listOf("foreign")) }.isFailure)
        read("", tag+19, true, emptyList())
        assertTrue(runCatching { read(tag+19, tag+120, false, emptyList()) }.isFailure)
        read("", tag+120, true, ids.take(17))
        read("", tag+1, true, emptyList(), group="other")
        read("", tag+1, true, emptyList(), range=ids.take(10))
        now += 30_000_000_000L
        read("", tag+121, true, ids.take(17))
        owner = "B"
        assertTrue(read("", tag+1, true, emptyList()).isEmpty())
    }

    @Test fun groupCheckpointsReachSingleGroupRequestAndOldReplyDiscardsProgress() = runBlocking {
        val seen = mutableListOf<Any?>()
        val cursor = "b".repeat(64)+":1"
        val batch = XingDunDeletionReads(this, { "A" }) { _, path, body ->
            assertEquals("message/groupDeleted", path)
            assertEquals(1, body["delta_version"])
            seen += body["cursor"]
            if (seen.size == 1) json("group_id" to "g", "message_ids" to listOf("m"), "cursor" to cursor, "reset" to true)
            else reply(path, body)
        }
        repeat(3) { assertEquals(setOf("m"), batch.query("group_g", setOf("m"))) }
        assertEquals(listOf("",cursor,""), seen)
    }

    @Test fun simultaneousBodyPreviewAndMixedTargetsUseOneReadAndReturnOnlyMatchingIDs() = runBlocking {
        val calls = mutableListOf<String>()
        val batch = XingDunDeletionReads(this, { "account" }) { _, path, body ->
            calls.add(path)
            reply(path, body)
        }
        val rows = listOf("group_g" to setOf("A", "B"), "group_g" to setOf("B", "C"),
            "c2c_p" to setOf("Z"), "c2c_q" to setOf("Q"))
        val actual = rows.map { (id, ids) -> async { batch.query(id, ids) } }.awaitAll()
        assertEquals(rows.map { it.second }, actual)
        assertEquals(listOf("message/deletionSync"), calls)
        batch.query("c2c_p", setOf("Z"))
        assertEquals("message/c2cDeleted", calls.last())
        assertEquals(2, calls.size)
    }

    @Test fun deniedOrMismatchedItemNeverGrantsAnotherScopeOrFallsBack() = runBlocking {
        var calls = 0
        val batch = XingDunDeletionReads(this, { "A" }) { _, _, _ ->
            calls++
            json("results" to listOf(null, json("group_id" to "wrong", "message_ids" to listOf("1")),
                json("group_id" to "C", "message_ids" to listOf("1")),
                json("group_id" to "D", "message_ids" to listOf("fake"))))
        }
        val actual = listOf("c2c_A", "group_B", "group_C", "group_D").map {
            async { runCatching { batch.query(it, setOf("1")) } }
        }.awaitAll()
        assertEquals(setOf("1"), actual[2].getOrThrow())
        listOf(0, 1, 3).forEach { assertTrue(actual[it].exceptionOrNull() is XingDunDeletionReads.Rejected) }
        assertEquals(1, calls)
    }

    @Test fun onlyUnsupportedRouteFallsBackAndSessionChangesRejectLateData() = runBlocking {
        for (status in listOf(404, 405, 401, 403, 429, 503)) {
            var owner = "A"
            val paths = mutableListOf<String>()
            val batch = XingDunDeletionReads(this, { owner }) { _, path, body ->
                paths.add(path)
                if (path.endsWith("deletionSync")) throw XingDunApiException(null, status, "failure")
                if ("later" in (body["message_ids"] as List<*>)) owner = "B"
                reply(path, body)
            }
            val results = listOf("group_g", "c2c_p").map { async { runCatching { batch.query(it, setOf("1")) } } }.awaitAll()
            val fallback = status in listOf(404, 405)
            assertEquals(if (fallback) 3 else 1, paths.size)
            assertTrue(results.all { it.isSuccess == fallback })
            assertTrue(runCatching { batch.query("group_g", setOf("later")) }.isFailure)
        }
    }

    @Test fun requestSizeBoundsAndExactInFlightOverlap() = runBlocking {
        for ((count, size, expected) in listOf(Triple(32, 1, 1), Triple(33, 1, 2), Triple(5, 100, 1), Triple(6, 100, 2))) {
            var calls = 0
            val batch = XingDunDeletionReads(this, { "A" }) { _, path, body ->
                calls++
                val requests = (body["queries"] as? List<*>) ?: listOf(body)
                assertTrue(requests.size <= 32)
                assertTrue(requests.sumOf { ((it as Map<*, *>)["message_ids"] as List<*>).size } <= 500)
                reply(path, body)
            }
            val ids = (1..size).mapTo(mutableSetOf()) { "M$it" }
            val results = (1..count).map { async { batch.query("group_G$it", ids) } }.awaitAll()
            assertTrue(results.all { it == ids })
            assertEquals(expected, calls)
        }
    }

    private fun own(id: String, status: MessageStatus) = MessageInfo(msgID = id,
        from = MessageSenderInfo(userID = "self"), isSentBySelf = true, status = status)

    @Test fun localOnlyExemptionExpiresAndNeverCoversImportedHistoryHintsQuotesOrPins() {
        val checks = XingDunDeletionCandidates(45_000)
        fun due(rows: List<MessageInfo>, now: Long, pins: Set<String> = emptySet()) =
            checks.due(rows, "self", pins, now, { it.msgID == "control" }, { it == "D" })
        val pending = listOf("A", "B", "C", "D").map { own(it, MessageStatus.SENDING) }
        assertTrue(due(pending, 10).isEmpty())
        val sent = pending.map { it.copy(status = MessageStatus.SEND_SUCCESS) } +
            own("control", MessageStatus.SEND_SUCCESS) +
            own("history", MessageStatus.SEND_SUCCESS).copy(quoteInfo = MessageQuoteInfo(msgID = "B"))
        assertEquals(setOf("B", "C", "D", "history"), due(sent, 100, setOf("C")))
        assertTrue("A" in due(sent, 101, setOf("A")))
        assertTrue("A" in due(sent, 45_100))
        checks.clear()
        assertTrue("A" in due(sent, 110))
    }

    @Test fun denialNeverBecomesAConfirmedDeletionAndOlderResponsesCannotReleaseIt() {
        val state = XingDunGroupDeletionVisibilityState { 100L }
        state.checked("A", setOf("M"))
        assertTrue(state.hold("A", setOf("M"), 0))
        assertFalse(state.canDisplay("A", "M", false, false, false))
        assertFalse(state.release("A", setOf("M"), 99))
        assertFalse(state.isPending("B", "M"))
        assertTrue(state.release("A", setOf("M"), 101))
        assertTrue(state.canDisplay("A", "M", false, false, false))
        assertFalse(state.canDisplay("A", "M", true, false, false))
    }

    @Test fun localTextBurstSkipsInitialScanButRechecksAllAtMissedEventWindow() {
        val checks = XingDunDeletionCandidates(60_000)
        val rows = mutableListOf<MessageInfo>()
        fun due(time: Long) = checks.due(rows, "self", emptySet(), time, { false }, { false })
        repeat(10) {
            rows.add(own("A$it", MessageStatus.SENDING))
            assertTrue(due(100L + it).isEmpty())
            rows[rows.lastIndex] = rows.last().copy(status = MessageStatus.SEND_SUCCESS)
            assertTrue(due(101L + it).isEmpty())
        }
        assertEquals(10, due(61_000).size)
    }
}
