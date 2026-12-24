package io.trtc.tuikit.chat.demo.xingdun.features

import com.google.gson.JsonObject

/** A cursor proves coverage only for this exact login, group and set of message IDs.
 * Always ask the server before treating an ID as visible. Never reuse a negative answer.
 */
internal class XingDunGroupDeletionRanges(private val now: () -> Long = System::nanoTime) {
    private data class Key(val owner: String, val group: String, val ids: Set<String>)
    private data class Page(val cursor: String, val deleted: Set<String>, val started: Long)
    private val pages = linkedMapOf<Key, Page>()
    private val format = Regex("[a-f0-9]{64}:(0|[1-9][0-9]{0,17})")

    suspend fun read(owner: String, group: String, ids: Set<String>, current: () -> Boolean,
                     request: suspend (String) -> JsonObject): Set<String> {
        val key = Key(owner, group, ids.toSet())
        val start = now()
        val previous = synchronized(pages) { pages[key] }
        val prior = previous?.takeIf { start - it.started in 0L until 30_000_000_000L }
        val reply = try { request(prior?.cursor.orEmpty()) } catch (e: Exception) {
            synchronized(pages) { if (pages[key] === previous) pages.remove(key) }
            throw e
        }
        try {
            check(current())
            val legacy = reply.size() == 2
            val fields = if (legacy) reply else JsonObject().apply {
                require(reply.keySet() == setOf("group_id", "message_ids", "cursor", "reset"))
                add("group_id", reply["group_id"])
                add("message_ids", reply["message_ids"])
            }
            val deleted = XingDunGroupDeletionPolicy.deleted(group, key.ids, fields)
            val page = if (legacy) null else {
                val cursor = reply.getAsJsonPrimitive("cursor").also { require(it.isString) }.asString
                val reset = reply.getAsJsonPrimitive("reset").also { require(it.isBoolean) }.asBoolean
                require(format.matches(cursor))
                if (reset) Page(cursor, deleted, start) else {
                    require(prior != null && prior.cursor.take(64) == cursor.take(64))
                    val diff = cursor.substring(65).toLong() - prior.cursor.substring(65).toLong()
                    require(diff in 0L..100L && deleted.size.toLong() <= diff)
                    Page(cursor, prior.deleted + deleted, prior.started)
                }
            }
            synchronized(pages) {
                check(current() && pages[key] === previous)
                pages.remove(key)
                if (page != null) {
                    if (pages.size >= 16) pages.remove(pages.keys.first())
                    pages[key] = page
                }
            }
            return page?.deleted ?: deleted
        } catch (e: Exception) {
            synchronized(pages) { if (pages[key] === previous) pages.remove(key) }
            throw XingDunDeletionReads.Rejected()
        }
    }
}
