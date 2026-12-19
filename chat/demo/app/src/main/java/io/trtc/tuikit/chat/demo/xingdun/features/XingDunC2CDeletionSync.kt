package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import android.util.Log
import com.tencent.imsdk.v2.V2TIMCallback
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMMessage
import com.tencent.imsdk.v2.V2TIMSDKListener
import com.tencent.imsdk.v2.V2TIMValueCallback
import com.google.gson.JsonObject
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** SDK events initiate a shared account read. Never enumerate conversations on failure. */
internal object XingDunC2CDeletionSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hints = ConcurrentHashMap.newKeySet<String>()
    private var initialized = false
    @Volatile private var active = false
    private var timer: Job? = null
    private lateinit var delta: XingDunC2CDeletionDelta

    fun owner() = XingDunSessionManager.currentUiSession()?.let {
        XingDunMessageDisplayScope(it.accountKey, it.authenticationGeneration, it.timUserId)
    }

    fun ready(account: XingDunMessageDisplayScope) = ::delta.isInitialized && delta.ready(account)

    fun allowVisibleCheck(account: XingDunMessageDisplayScope) =
        ::delta.isInitialized && delta.allowVisibleCheck(account)

    suspend fun ensure(account: XingDunMessageDisplayScope, force: Boolean = false, event: Boolean = false): Boolean {
        if (!::delta.isInitialized) return false
        val synced = delta.sync(account, force, event)
        check(owner() == account)
        return synced
    }

    @Synchronized fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val appContext = context.applicationContext
        delta = XingDunC2CDeletionDelta(::owner, { expected, cursor, reason ->
            val session = requireNotNull(XingDunSessionManager.currentSession())
            check(expected == owner() && XingDunC2CDeletionRepository.accountKey(session) == expected.account)
            XingDunSessionManager.apiClient().post(session, "message/c2cDeletionDelta",
                mapOf("cursor" to cursor), JsonObject::class.java, deletionReason = reason)
        }, { expected, changes, cursor ->
            XingDunSessionManager.commitIfAuthenticationGeneration(expected.generation) {
                check(expected == owner())
                XingDunC2CDeletionRepository.rememberPage(appContext, expected.account, changes, cursor)
            }
        }, restore = { expected ->
            XingDunC2CDeletionRepository.resumeCursor(appContext, expected.account)
        }, onRetry = ::schedule, onComplete = { expected, startedAt, notify ->
            if (expected == owner()) {
                schedule(expected, XingDunC2CDeletionDelta.PERIOD_MS)
                XingDunGroupDeletionRepository.releaseDirectHints(expected, startedAt)
                if (notify) {
                    XingDunConversationPreviewResolver.clear()
                    SearchMessageVisibility.invalidate()
                }
            }
        })
        V2TIMManager.getInstance().addIMSDKListener(object : V2TIMSDKListener() {
            override fun onConnectSuccess() { refresh(force = true) }
        })
    }

    @Synchronized fun foreground(active: Boolean) {
        this.active = active
        timer?.cancel()
        timer = null
        if (active) {
            delta.enterForeground()
            owner()?.let { schedule(it, delta.nextDelay(it)) }
        }
    }

    // Re-arm from the actual completion time, including recovery after a background interval.
    @Synchronized private fun schedule(expected: XingDunMessageDisplayScope, wait: Long) {
        if (!active || expected != owner()) return
        timer?.cancel()
        timer = scope.launch {
            delay(wait)
            if (active && expected == owner()) refresh()
        }
    }

    fun refresh(force: Boolean = false, event: Boolean = false) {
        val expected = owner() ?: return
        if (!force && !event && ready(expected)) return
        scope.launch {
            try {
                ensure(expected, force, event)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { Log.w("XDC2CDeletion", "Account reconciliation deferred") }
        }
    }

    // SDK revocation has no conversation field. Do not turn a group recall into a tenant check.
    fun onRecall(messageID: String?) {
        if (messageID == null || !XingDunC2CDeletionPolicy.validID(messageID)) return
        val expected = owner() ?: return
        V2TIMManager.getMessageManager().findMessages(listOf(messageID), object : V2TIMValueCallback<List<V2TIMMessage>> {
            override fun onSuccess(value: List<V2TIMMessage>?) {
                if (expected != owner() || value.orEmpty().any { it.msgID == messageID && !it.groupID.isNullOrBlank() }) return
                refresh(event = true)
            }
            override fun onError(code: Int, desc: String?) {
                if (expected == owner()) refresh(event = true)
            }
        })
    }

    fun onHint(context: Context, conversationID: String, values: Map<String, String>, control: V2TIMMessage? = null) {
        val user = XingDunSessionManager.currentUiSession() ?: return
        val expected = XingDunMessageDisplayScope(user.accountKey, user.authenticationGeneration, user.timUserId)
        val account = user.scopeKey
        val peer = XingDunC2CDeletionPolicy.peer(conversationID, user.timUserId) ?: return
        if (control != null && (control.userID != peer || !control.groupID.isNullOrBlank())) return
        val ids = XingDunAutoDeletePolicy.remoteDeletedIDs(values["message_ids"])
            .filter(XingDunC2CDeletionPolicy::validID).toSet()
        if (ids.isEmpty() || ids.size > 100 || expected != owner()) return
        if (XingDunC2CDeletionRepository.deletedIDs(context, conversationID).containsAll(ids)) {
            if (control != null) scope.launch { if (expected == owner()) deleteLocally(control, account, peer) }
            return
        }
        val key = "$account:$conversationID:${ids.sorted()}"
        if (!hints.add(key)) return
        val deadline = System.currentTimeMillis() + 11_000L
        XingDunGroupDeletionRepository.holdDirectHint(expected, conversationID, ids, delta.unsupported(expected))
        scope.launch {
            try {
                ensureAccount(account)
                if (ensure(expected, event = true)) {
                    val confirmed = XingDunC2CDeletionRepository.deletedIDs(context, conversationID).intersect(ids)
                    deleteIDs(confirmed, account, peer)
                    if (control != null) deleteLocally(control, account, peer)
                } // Otherwise leave the hint pending until the shared retry or an active chat read.
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { Log.w("XDC2CDeletion", "Deletion hint awaits authoritative confirmation") }
            finally {
                try { delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L)) }
                finally { hints.remove(key) }
            }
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
        messages.filter { it.msgID in ids }.forEach { deleteLocally(it, account, peer) }
    }

    private suspend fun deleteLocally(message: V2TIMMessage, account: String, peer: String) {
        if (!XingDunC2CDeletionPolicy.validID(message.msgID.orEmpty()) ||
            !XingDunC2CDeletionPolicy.canCleanLocal(account, XingDunSessionManager.currentUiSession(),
                LoginStore.shared.sdkAppID, V2TIMManager.getInstance().loginUser, peer, message.userID,
                message.groupID, message.sender)) return
        suspendCancellableCoroutine<Unit> { continuation ->
            V2TIMManager.getMessageManager().deleteMessageFromLocalStorage(message, object : V2TIMCallback {
                override fun onSuccess() { if (continuation.isActive) continuation.resume(Unit) }
                override fun onError(code: Int, desc: String?) {
                    if (continuation.isActive) continuation.resume(Unit) // Persistent tombstones remain for retry.
                }
            })
        }
    }

    private fun ensureAccount(account: String) { check(XingDunSessionManager.currentUiSession()?.scopeKey == account) { "Session changed" } }
}
