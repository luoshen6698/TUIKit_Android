package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class XingDunGroupCreationTest {
    private val durable = mutableMapOf<String, String>()
    private fun receipts() = GroupCreationReceipts(durable::get) { key, value ->
        if (value == null) durable.remove(key) else durable[key] = value
        true
    }
    private fun response(json: String) = JsonParser.parseString(json).asJsonObject
    private fun failure(code: Int): Nothing = throw XingDunApiException(code, 200, "fixture")
    private val created = CreatedGroup("g" + "2".repeat(31), null)

    @Test fun capacityUsesCurrentTenantAndReservesDistinctService() {
        val policy = response("""{"capacity":1000,"reserved":2,"auto_friend":"cs","creation_idempotent":true}""")
            .creationPolicy("one")
        assertTrue(policy.idempotent)
        assertEquals("cs", policy.autoFriend)
        assertEquals(998, policy.limit)
        assertFalse(policy.accepts(999))
        assertTrue(policy.accepts(998))
        assertTrue(policy.accepts(200))
        assertFalse(policy.accepts(1))
        val other = response("""{"capacity":1000,"reserved":1,"auto_friend":""}""").creationPolicy("two")
        assertTrue(other.accepts(999))
        assertFalse(other.idempotent)
        assertTrue(response("""{"capacity":2,"reserved":1}""").creationPolicy("three").accepts(1))
        assertFalse(response("""{"capacity":2,"reserved":2}""").creationPolicy("four").accepts(0))
        listOf("""{"capacity":6001,"reserved":1}""", """{"capacity":2,"reserved":0}""",
            """{"capacity":1000,"reserved":1,"auto_friend":"cs"}""").forEach {
            assertTrue(runCatching { response(it).creationPolicy("bad") }.isFailure)
        }
    }

    @Test fun groupOwnerAndProgressMustMatch() {
        val old = response("""{"group_id":"@TGS#legacy","owner_user_id":"owner"}""")
        assertNull(CreatedGroup.parse(old, "owner").progress)
        val data = response("""{"group_id":"g123","owner_user_id":"owner","member_import":
            {"state":"partial","total":998,"joined":996,"pending_user_ids":["a"],"failed_user_ids":["b"]}}""")
        val progress = CreatedGroup.parse(data, "owner", "g123").progress!!
        assertEquals(996, progress.joined)
        assertEquals(listOf("a"), progress.pending)
        assertEquals(listOf("b"), progress.failed)
        assertTrue(runCatching { CreatedGroup.parse(data, "stranger") }.isFailure)
        assertTrue(runCatching { CreatedGroup.parse(data, "owner", "other") }.isFailure)
        val info = data.getAsJsonObject("member_import")
        info.addProperty("state", "completed")
        assertTrue(runCatching { CreatedGroup.parse(data, "owner") }.isFailure)
        info.addProperty("state", "partial")
        info.addProperty("joined", 997)
        assertTrue(runCatching { CreatedGroup.parse(data, "owner") }.isFailure)
    }

    @Test fun intentHashDoesNotExposeNamesAndSeparatesRequests() {
        val ids = listOf("alice", "bob", "c")
        fun intent(tenant: String = "tenant", sdk: Int = 1, owner: String = "owner",
                   group: String = "name", members: List<String> = ids) =
            GroupCreationReceipts.key(tenant, sdk, owner, group, members)
        assertEquals(intent(), intent(members = ids.reversed() + "alice"))
        assertTrue(intent().matches(Regex("[0-9a-f]{64}:[0-9a-f]{64}")))
        assertEquals(6, setOf(intent(), intent("other"), intent(sdk = 2), intent(owner = "x"),
            intent(group = "name2"), intent(members = ids.dropLast(1))).size)
    }

    @Test fun lostResponseReconcilesAndRestartOnlyLooksUpSameKey() = runBlocking {
        var writes = 0
        var firstId = ""
        val (receipt, result) = receipts().submit("one", true, { id ->
            assertEquals(firstId, id)
            created
        }) { id ->
            writes++
            firstId = id
            throw IOException()
        }
        assertEquals(created, result)
        assertTrue(receipt.id.matches(Regex("[a-f0-9]{32}")))
        val restored = receipts()
        val second = restored.submit("one", true, { id ->
            assertEquals(firstId, id)
            created
        }) { error("must not repeat") }
        assertEquals(receipt, second.first)
        assertEquals(1, writes)
        restored.forget(receipt)
        assertNull(durable["one"])
    }

    @Test fun unknownResultNeverReplaysAndExplicitRetryReusesDurableID() = runBlocking {
        val writes = mutableListOf<String>()
        suspend fun send(code: Int) = runCatching {
            receipts().submit("k", true, { failure(code) }) { writes += it; throw IOException() }
        }.exceptionOrNull()
        assertTrue(send(404) is UncertainCreation)
        assertEquals(1, writes.size)
        assertTrue(send(409) is UncertainCreation)
        assertEquals(1, writes.size)
        assertTrue(send(404) is UncertainCreation)
        assertEquals(2, writes.size)
        assertEquals(writes[0], writes[1])
        assertEquals(422, (send(422) as XingDunApiException).businessCode)
        assertTrue(durable.isEmpty())
    }

    @Test fun oldServerAndUnavailableStorageNeverTriggerUnsafeReplay() = runBlocking {
        var sent = 0
        val store = receipts()
        for (safe in listOf(false, true)) {
            val error = runCatching {
                store.submit("k", safe, { failure(404) }) { sent++; throw IOException() }
            }.exceptionOrNull()
            assertTrue(error is UncertainCreation)
        }
        assertEquals(1, sent)
        val denied = GroupCreationReceipts({ null }, { _, _ -> false })
        assertTrue(runCatching {
            denied.submit("one", true, { created }) { sent++; created }
        }.exceptionOrNull() is CreationStorageUnavailable)
        assertEquals(1, sent)
    }

    @Test fun restartFindsLastUnacknowledgedResultOnlyForSameTenantAccount() = runBlocking {
        val key = GroupCreationReceipts.key("one", 7, "owner", "group", listOf("a", "b"))
        val account = GroupCreationReceipts.account("one", 7, "owner")
        val request = receipts().submit(key, true, { error("unexpected") }) { created }
        assertNull(receipts().resume(GroupCreationReceipts.account("two", 7, "owner")) { error("wrong tenant") })
        assertNull(receipts().resume(GroupCreationReceipts.account("one", 7, "new")) { error("wrong owner") })
        assertNull(receipts().resume(account) { failure(404) })
        assertTrue(runCatching { receipts().resume(account) { failure(409) } }.exceptionOrNull() is UncertainCreation)
        assertEquals(request, receipts().resume(account) { id -> assertEquals(request.first.id, id); created })
        receipts().forget(request.first)
        assertNull(receipts().resume(account) { error("already acknowledged") })
    }

    @Test fun failedLocalAvatarDoesNotLeaveAnUnsentReceipt() = runBlocking {
        val error = runCatching {
            receipts().submit("one", true, { error("no lookup") }, prepare = { throw IOException() }) {
                error("no request")
            }
        }
        assertTrue(error.exceptionOrNull() is IOException)
        assertTrue(durable.isEmpty())
    }

    @Test fun doubleTapCannotWriteTwice() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = receipts()
        val first = async {
            store.submit("same", true, { error("unexpected") }) {
                started.complete(Unit)
                release.await()
                created
            }
        }
        started.await()
        val second = runCatching {
            store.submit("same", true, { error("unexpected") }) { error("duplicate") }
        }
        release.complete(Unit)
        assertTrue(second.exceptionOrNull() is UncertainCreation)
        assertEquals(created, first.await().second)
    }

    @Test fun existingGroupInvitesAreUniqueSequentialAndStopOnUncertainResponse() = runBlocking {
        for (count in listOf(1, 20, 21, 100, 101, 120, 121, 199, 998, 999, 5999)) {
            val members = (1..count).map { "user" + it }
            val batches = mutableListOf<List<String>>()
            inviteInBatches(members + members.take(4)) { batches.add(it) }
            assertTrue(batches.all { it.size in 1..100 })
            assertEquals(members, batches.flatten())
        }
        var sent = 0
        val error = runCatching {
            inviteInBatches((1..998).map { it.toString() }) {
                sent++
                if (sent == 2) throw IOException()
            }
        }
        assertTrue(error.isFailure)
        assertEquals(2, sent)
    }
}
