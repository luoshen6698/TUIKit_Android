package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A short collection window only. A new read never borrows a completed "not deleted" answer. */
internal class XingDunDeletionReads(
    private val scope: CoroutineScope,
    private val currentOwner: () -> String?,
    private val post: suspend (String, String, Map<String, Any>) -> JsonObject,
) {
    private class Read(val conversation: String, val ids: Set<String>) {
        val answer = CompletableDeferred<Set<String>>()
    }

    private class Row(val conversation: String) {
        val group = conversation.startsWith("group_")
        val target = conversation.substringAfter('_')
        val ids = linkedSetOf<String>()
        val reads = mutableListOf<Read>()
        fun body(): Map<String, Any> = mapOf(
            (if (group) "group_id" else "peer_user_id") to target, "message_ids" to ids.toList(),
        )
        fun parse(data: JsonObject): Set<String> =
            if (group) XingDunGroupDeletionPolicy.deleted(target, ids, data)
            else XingDunC2CDeletionPolicy.deletedIDs(target, ids, data)
    }

    private val ranges = XingDunGroupDeletionRanges()
    private val pending = mutableMapOf<String, MutableList<Read>>()

    suspend fun query(conversation: String, ids: Set<String>): Set<String> {
        val owner = checkNotNull(currentOwner())
        val read = Read(conversation, ids.toSet())
        require(ids.size in 1..100)
        val first = synchronized(pending) {
            pending.getOrPut(owner) { mutableListOf() }.apply { add(read) }.size == 1
        }
        if (first) scope.launch {
            delay(24)
            val queued = synchronized(pending) { pending.remove(owner).orEmpty() }
            flush(owner, queued.filter { it.answer.isActive })
        }
        try {
            return read.answer.await().also { check(owner == currentOwner()) }
        } finally {
            read.answer.cancel()
        }
    }

    private suspend fun flush(owner: String, queued: List<Read>) {
        val rows = linkedMapOf<String, Row>()
        var count = 0
        for (read in queued) {
            val previous = rows[read.conversation]
            val added = read.ids.count { it !in previous?.ids.orEmpty() }
            if ((previous == null && rows.size == 32) || count + added > 500 ||
                previous != null && previous.ids.size + added > 100) {
                send(owner, rows.values.toList())
                rows.clear()
                count = 0
            }
            val row = rows.getOrPut(read.conversation) { Row(read.conversation) }
            count += read.ids.count { it !in row.ids }
            row.ids.addAll(read.ids)
            row.reads.add(read)
        }
        if (rows.isNotEmpty()) send(owner, rows.values.toList())
    }

    private suspend fun send(owner: String, rows: List<Row>) {
        try {
            check(owner == currentOwner())
            if (rows.size == 1) {
                val row = rows.single()
                val path = if (row.group) "message/groupDeleted" else "message/c2cDeleted"
                if (row.group) {
                    val deleted = ranges.read(owner, row.target, row.ids, { currentOwner() == owner }) { cursor ->
                        post(owner, path, row.body() + mapOf("delta_version" to 1, "cursor" to cursor))
                    }
                    row.reads.forEach { it.answer.complete(deleted.intersect(it.ids)) }
                } else resolve(owner, row, post(owner, path, row.body()))
                return
            }
            val data = try {
                post(owner, "message/deletionSync", mapOf("queries" to rows.map(Row::body)))
            } catch (error: XingDunApiException) {
                if (error.isUnauthorized || error.httpStatus !in listOf(404, 405)) throw error
                for (row in rows) send(owner, listOf(row))
                return
            }
            if (data.keySet() != setOf("results") || !data["results"].isJsonArray) throw Rejected()
            val results = data.getAsJsonArray("results")
            if (results.size() != rows.size) throw Rejected()
            rows.forEachIndexed { index, row ->
                val result = results[index]
                resolve(owner, row, result.takeIf { it.isJsonObject }?.asJsonObject)
            }
        } catch (error: Exception) {
            rows.forEach { row -> row.reads.forEach { it.answer.completeExceptionally(error) } }
        }
    }

    private fun resolve(owner: String, row: Row, result: JsonObject?) {
        check(owner == currentOwner())
        val deleted = try { row.parse(requireNotNull(result)) }
        catch (_: Exception) {
            row.reads.forEach { it.answer.completeExceptionally(Rejected()) }
            return
        }
        row.reads.forEach { it.answer.complete(deleted.intersect(it.ids)) }
    }

    /** Denial is a temporary display hold, never a durable deletion or a reason to retry another route. */
    internal class Rejected : Exception("Deletion scope unavailable")

    companion object {
        private fun ownerKey() = XingDunSessionManager.currentUiSession()?.let {
            "${it.sdkAppId}|${it.companyCode}|${it.scopeKey}"
        }
        val shared by lazy {
            XingDunDeletionReads(CoroutineScope(SupervisorJob() + Dispatchers.IO),
                { ownerKey() }) { owner, path, body ->
                val session = requireNotNull(XingDunSessionManager.currentSession())
                check(owner == ownerKey())
                val fallback = path == "message/c2cDeleted" &&
                    XingDunC2CDeletionSync.owner()?.let(XingDunC2CDeletionSync::allowVisibleCheck) == true
                XingDunSessionManager.apiClient().post(session, path, body, JsonObject::class.java,
                    deletionReason = if (fallback) "legacy" else null)
            }
        }
    }
}
