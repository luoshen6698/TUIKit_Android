package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import android.util.Log
import com.tencent.imsdk.v2.V2TIMCallback
import com.tencent.imsdk.v2.V2TIMConversationResult
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMMessage
import com.tencent.imsdk.v2.V2TIMSDKListener
import com.tencent.imsdk.v2.V2TIMValueCallback
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Reconnect/foreground repair checks actual history IDs, not just the last control envelope. */
internal object XingDunC2CDeletionSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hints = ConcurrentHashMap.newKeySet<String>()
    private var scanning = false
    private var initialized = false
    @Volatile private var lastScanOwner: String? = null
    private var rescan = false

    @Synchronized fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val appContext = context.applicationContext
        V2TIMManager.getInstance().addIMSDKListener(object : V2TIMSDKListener() {
            override fun onConnectSuccess() { refresh(appContext, force = true) }
        })
    }

    @Synchronized fun refresh(context: Context, force: Boolean = false) {
        val account = XingDunSessionManager.currentUiSession()?.scopeKey ?: return
        if (!force && lastScanOwner == account) return
        if (scanning) {
            rescan = true
            return
        }
        scanning = true
        lastScanOwner = account
        val appContext = context.applicationContext
        scope.launch {
            try {
                var sequence = 0L
                do {
                    ensureAccount(account)
                    val page = conversationPage(sequence)
                    val self = XingDunSessionManager.currentUiSession()?.timUserId ?: break
                    val peers = page.conversationList.orEmpty().filter {
                        XingDunC2CDeletionPolicy.peer(it.conversationID, self) != null
                    }
                    for (batch in peers.chunked(5)) {
                        // Keep SDK history reads sequential. Only the tenant reconciliation is batched.
                        val snapshots = batch.mapNotNull { conversation ->
                            ensureAccount(account)
                            try { conversation.conversationID to history(conversation.userID) }
                            catch (error: CancellationException) { throw error }
                            catch (_: Exception) { lastScanOwner = null; null }
                        }
                        coroutineScope {
                            snapshots.map { (id, messages) -> async {
                                ensureAccount(account)
                                try { reconcile(appContext, id, messages, account) }
                                catch (error: CancellationException) { throw error }
                                catch (_: Exception) { lastScanOwner = null; Log.w("XDC2CDeletion", "History reconciliation deferred") }
                            } }.awaitAll()
                        }
                    }
                    val next = page.nextSeq
                    if (page.isFinished || next == sequence) break
                    sequence = next
                } while (true)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { lastScanOwner = null; Log.w("XDC2CDeletion", "Deletion reconciliation deferred") }
            finally {
                synchronized(this@XingDunC2CDeletionSync) {
                    scanning = false
                    if (rescan) {
                        rescan = false
                        refresh(appContext, force = true)
                    }
                }
            }
        }
    }

    fun onHint(context: Context, conversationID: String, values: Map<String, String>, control: V2TIMMessage? = null) {
        val user = XingDunSessionManager.currentUiSession() ?: return
        val account = user.scopeKey
        val peer = XingDunC2CDeletionPolicy.peer(conversationID, user.timUserId) ?: return
        if (control != null && (control.userID != peer || !control.groupID.isNullOrBlank())) return
        val ids = XingDunAutoDeletePolicy.remoteDeletedIDs(values["message_ids"])
            .filter(XingDunC2CDeletionPolicy::validID).toSet()
        if (ids.isEmpty()) return
        val key = "$account:$conversationID:${ids.sorted()}"
        if (!hints.add(key)) return
        val deadline = System.currentTimeMillis() + 11_000L
        XingDunGroupDeletionRepository.holdHint(conversationID, ids)
        scope.launch {
            try {
                for (chunk in ids.chunked(100)) {
                    for ((attempt, wait) in listOf(0L, 1_000L, 2_000L, 4_000L, 4_000L).withIndex()) {
                        delay(wait)
                        ensureAccount(account)
                        try {
                            val confirmed = XingDunC2CDeletionRepository.check(context, conversationID, chunk.toSet())
                            deleteIDs(confirmed, account, peer)
                            if (confirmed.containsAll(chunk)) break
                        } catch (error: CancellationException) { throw error }
                        catch (_: Exception) { if (attempt == 4) throw IllegalStateException("Deferred deletion") }
                    }
                }
                if (control != null) deleteLocally(control, account)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { Log.w("XDC2CDeletion", "Deletion hint awaits authoritative confirmation") }
            finally {
                try { delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L)) }
                finally { hints.remove(key) }
            }
        }
    }

    private suspend fun reconcile(context: Context, conversationID: String, messages: List<V2TIMMessage>, account: String) {
        val candidates = messages.flatMap { message ->
            val custom = message.customElem?.data?.toString(Charsets.UTF_8)?.let { XingDunCustomMessageParser.parse(it) }
            when {
                custom?.type == "remote_delete" -> XingDunAutoDeletePolicy.remoteDeletedIDs(custom.values["message_ids"])
                custom?.isControl == true -> emptySet()
                else -> setOf(message.msgID.orEmpty())
            }
        }.filter(XingDunC2CDeletionPolicy::validID).toSet()
        if (candidates.isEmpty()) return
        candidates.chunked(100).forEach { chunk ->
            ensureAccount(account)
            XingDunC2CDeletionRepository.check(context, conversationID, chunk.toSet())
        }
        val confirmed = XingDunC2CDeletionRepository.deletedIDs(context, conversationID)
        for (message in messages) {
            val custom = message.customElem?.data?.toString(Charsets.UTF_8)?.let { XingDunCustomMessageParser.parse(it) }
            if (message.msgID in confirmed || custom?.type == "remote_delete") deleteLocally(message, account)
        }
    }

    private suspend fun deleteIDs(ids: Set<String>, account: String, peer: String) {
        if (ids.isEmpty()) return
        ensureAccount(account)
        val messages = suspendCancellableCoroutine<List<V2TIMMessage>> { continuation ->
            V2TIMManager.getMessageManager().findMessages(ids.toList(), object : V2TIMValueCallback<List<V2TIMMessage>> {
                override fun onSuccess(value: List<V2TIMMessage>?) {
                    if (continuation.isActive) continuation.resume(value.orEmpty())
                }
                override fun onError(code: Int, desc: String?) {
                    if (continuation.isActive) continuation.resume(emptyList())
                }
            })
        }
        messages.filter { it.msgID in ids && it.userID == peer && it.groupID.isNullOrBlank() }.forEach { deleteLocally(it, account) }
    }

    private suspend fun deleteLocally(message: V2TIMMessage, account: String) {
        ensureAccount(account)
        suspendCancellableCoroutine<Unit> { continuation ->
            V2TIMManager.getMessageManager().deleteMessageFromLocalStorage(message, object : V2TIMCallback {
                override fun onSuccess() { if (continuation.isActive) continuation.resume(Unit) }
                override fun onError(code: Int, desc: String?) {
                    if (continuation.isActive) continuation.resume(Unit) // Persistent tombstones remain for retry.
                }
            })
        }
    }

    private suspend fun conversationPage(sequence: Long): V2TIMConversationResult = suspendCancellableCoroutine { continuation ->
        V2TIMManager.getConversationManager().getConversationList(sequence, 100, object : V2TIMValueCallback<V2TIMConversationResult> {
            override fun onSuccess(value: V2TIMConversationResult?) {
                if (!continuation.isActive) return
                if (value == null) continuation.resumeWithException(IllegalStateException("Missing conversation page"))
                else continuation.resume(value)
            }
            override fun onError(code: Int, desc: String?) {
                if (continuation.isActive) continuation.resumeWithException(IllegalStateException("Conversation scan failed"))
            }
        })
    }

    private suspend fun history(peer: String): List<V2TIMMessage> = suspendCancellableCoroutine { continuation ->
        V2TIMManager.getMessageManager().getC2CHistoryMessageList(peer, 100, null, object : V2TIMValueCallback<List<V2TIMMessage>> {
            override fun onSuccess(value: List<V2TIMMessage>?) { if (continuation.isActive) continuation.resume(value.orEmpty()) }
            override fun onError(code: Int, desc: String?) {
                if (continuation.isActive) continuation.resumeWithException(IllegalStateException("History scan failed"))
            }
        })
    }

    private fun ensureAccount(account: String) { check(XingDunSessionManager.currentUiSession()?.scopeKey == account) { "Session changed" } }
}
