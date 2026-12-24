package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonArray
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunChatRoutes
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunTenantBoundary
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility

/** Only server-confirmed C2C tombstones are persisted here; group/auto-delete state is separate. */
internal object XingDunC2CDeletionRepository {
    private val listeners = CopyOnWriteArraySet<(String) -> Unit>()
    private var applicationContext: Context? = null
    private var markerStore: XingDunC2CDeletionMarkerStore? = null

    fun initialize(context: Context) {
        applicationContext = context.applicationContext
        SearchMessageVisibility.setDeletedProvider(::isDeleted)
        SearchMessageVisibility.setProvider { conversationID, messages ->
            filterMessages(context.applicationContext, conversationID, messages)
        }
    }

    suspend fun sendRestriction(context: Context, conversations: List<String>, requestWindow: Boolean = false): IMSendQueue.PeerCheck {
        fun unavailable() = IMSendQueue.PeerCheck(context.getString(io.trtc.tuikit.chat.app.R.string.xd_peer_unavailable))
        val owner = XingDunSessionManager.currentUiSession() ?: return unavailable()
        fun checkOwner() {
            val current = checkNotNull(XingDunSessionManager.currentUiSession())
            check(owner.sameIMLogin(current))
            if (owner.apiBaseUrl != current.apiBaseUrl) throw IOException("Tenant route changed")
        }
        val result = try {
            withContext(Dispatchers.IO) {
                val ids = conversations.map { requireNotNull(XingDunC2CDeletionPolicy.peer(it, owner.timUserId)) }
                val session = XingDunSessionManager.currentSession() ?: error("Missing session")
                checkOwner()
                check(session.timUserId == owner.timUserId && session.sdkAppId == owner.sdkAppId &&
                    session.companyCode == owner.companyCode && session.companyId == owner.companyId &&
                    session.outboxGeneration == owner.outboxGeneration)
                if (session.apiBaseUrl != owner.apiBaseUrl) throw IOException("Tenant route changed")
                val read: suspend (Map<String, Any>) -> JsonObject = { body ->
                    checkOwner()
                    XingDunSessionManager.apiClient().post(session, "message/c2cPeerState", body + ("reason_version" to 1), JsonObject::class.java)
                }
                if (requestWindow) XingDunForwardPeerState.single(ids.single(), true, read)
                else XingDunForwardPeerState.Peer(XingDunForwardPeerState.check(ids, read))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            // Never retry a business denial, Retry-After, or a TLS/protocol failure.
            val transient = XingDunChatRoutes.transient(error) ||
                (error.javaClass == IOException::class.java && error.cause == null)
            when {
                transient -> XingDunForwardPeerState.Peer("temporary")
                error is IOException || error is XingDunApiException && error.httpStatus in listOf(502, 503, 504) ->
                    XingDunForwardPeerState.Peer("network")
                else -> null
            }
        }
        val current = XingDunSessionManager.currentUiSession() ?: return unavailable()
        if (!owner.sameIMLogin(current)) return unavailable()
        val changedRoute = owner.apiBaseUrl != current.apiBaseUrl
        if (result?.state == "active" && !changedRoute) {
            return IMSendQueue.PeerCheck(null, result.windowMillis, proof = result.proof)
        }
        if (result?.state == "temporary" || (result?.state == "active" && changedRoute)) {
            val reason = context.getString(io.trtc.tuikit.chat.app.R.string.xingdun_network_error)
            if (conversations.size == 1) return IMSendQueue.PeerCheck(reason, transientNotice = {
                android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_SHORT).show()
            })
            return IMSendQueue.PeerCheck(reason)
        }
        val reason = context.getString(when (result?.state) {
            "deactivated" -> io.trtc.tuikit.chat.app.R.string.xd_peer_deactivated
            "recipient_rejected" -> io.trtc.tuikit.chat.uikit.R.string.message_input_peer_rejected
            "self_blocked" -> io.trtc.tuikit.chat.app.R.string.xd_peer_self_blocked
            "network" -> io.trtc.tuikit.chat.app.R.string.xingdun_network_error
            else -> io.trtc.tuikit.chat.app.R.string.xd_peer_unavailable
        })
        android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_SHORT).show()
        return IMSendQueue.PeerCheck(reason, reasonShown = true)
    }

    fun isDeleted(conversationID: String, messageID: String): Boolean = applicationContext
        ?.let { messageID in deletedIDs(it, conversationID) } == true

    fun accountKey(): String? = XingDunSessionManager.currentUiSession()?.accountKey

    internal fun accountKey(session: io.trtc.tuikit.chat.demo.xingdun.network.XingDunStoredSession): String? {
        val tenant = XingDunTenantBoundary.identity(session)?.key ?: return null
        return JsonArray().apply {
            add(session.apiBaseUrl.trimEnd('/')); add(tenant); add(session.timUserId)
        }.toString()
    }

    fun deletedIDs(context: Context, conversationID: String): Set<String> {
        val session = XingDunSessionManager.currentUiSession() ?: return emptySet()
        val peer = XingDunC2CDeletionPolicy.peer(conversationID, session.timUserId) ?: return emptySet()
        return markers(context).read(peer)
    }

    internal fun displayDeletedIDs(context: Context, conversationID: String, self: String, account: String): Set<String> {
        val peer = XingDunC2CDeletionPolicy.peer(conversationID, self) ?: return emptySet()
        return markers(context).readForAccount(peer, account)
    }

    fun resumeCursor(context: Context, account: String) = markers(context).resumeCursor(account)

    fun rememberPage(context: Context, account: String, changes: Map<String, Set<String>>, cursor: String) =
        markers(context).rememberPage(account, changes, cursor)

    suspend fun check(context: Context, conversationID: String, messageIDs: Set<String>,
                      strict: Boolean = false, visible: Boolean = false): Set<String> = withContext(Dispatchers.IO) {
        val expected = checkNotNull(XingDunC2CDeletionSync.owner())
        val peer = requireNotNull(XingDunC2CDeletionPolicy.peer(conversationID, expected.selfUserID))
        if (!strict && (XingDunC2CDeletionSync.ready(expected) || XingDunC2CDeletionSync.ensure(expected))) {
            check(expected == XingDunC2CDeletionSync.owner())
            return@withContext markers(context).readForAccount(peer, expected.account).intersect(messageIDs)
        }
        check(expected == XingDunC2CDeletionSync.owner())
        val known = deletedIDs(context, conversationID).intersect(messageIDs)
        val missing = messageIDs - known
        if (missing.isEmpty()) return@withContext known
        // Search, pins and conversation previews never fan out when the account read fails.
        if (!strict && !visible) return@withContext known
        check(strict || XingDunC2CDeletionSync.allowVisibleCheck(expected))
        val deleted = XingDunGroupDeletionRepository.readScoped(conversationID, missing) {
            requests(context).check(peer, missing)
        }
        check(expected == XingDunC2CDeletionSync.owner())
        XingDunGroupDeletionRepository.directVerified(expected, conversationID, missing)
        known + deleted
    }

    suspend fun delete(context: Context, conversationID: String, messageID: String) {
        val expected = checkNotNull(XingDunC2CDeletionSync.owner())
        withContext(Dispatchers.IO) {
            check(expected == XingDunC2CDeletionSync.owner())
            requests(context).delete(peer(conversationID), messageID)
        }
    }

    suspend fun filterMessages(context: Context, conversationID: String, messages: List<MessageInfo>,
                               strict: Boolean = false): List<MessageInfo> {
        if (!conversationID.startsWith("c2c_")) return messages
        val owner = XingDunC2CDeletionSync.owner() ?: return emptyList()
        val candidates = SearchMessageVisibility.candidateIDs(messages).filter(XingDunC2CDeletionPolicy::validID).toSet()
        if (strict) require(messages.all { it.msgID in candidates && it.quoteInfo?.msgID?.let { id -> id in candidates } != false })
        try { candidates.chunked(100).forEach {
            check(owner == XingDunC2CDeletionSync.owner())
            check(context, conversationID, it.toSet(), strict = strict)
        } }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // Browsing retains known history offline. Forwarding requires a fresh successful read.
            if (strict) throw error
        }
        if (owner != XingDunC2CDeletionSync.owner()) return emptyList()
        val deleted = displayDeletedIDs(context, conversationID, owner.selfUserID, owner.account)
        val synced = XingDunC2CDeletionSync.ready(owner)
        val visible = SearchMessageVisibility.redactQuotes(conversationID, messages.filterNot {
            it.msgID in deleted || XingDunGroupDeletionRepository.isPending(conversationID, it.msgID) ||
                (!synced && !XingDunGroupDeletionRepository.directChecked(conversationID, it.msgID))
        })
        return if (owner == XingDunC2CDeletionSync.owner()) visible else emptyList()
    }

    fun addListener(listener: (String) -> Unit) { listeners += listener }
    fun removeListener(listener: (String) -> Unit) { listeners -= listener }

    private fun peer(conversationID: String): String {
        val session = XingDunSessionManager.currentSession() ?: error("Missing session")
        return XingDunC2CDeletionPolicy.peer(conversationID, session.timUserId) ?: error("Not a direct conversation")
    }

    // One coordinator per process ensures rapid repeated taps do not issue duplicate mutations.
    private var coordinator: XingDunC2CDeletionRequests? = null
    @Synchronized private fun requests(context: Context): XingDunC2CDeletionRequests {
        coordinator?.let { return it }
        val appContext = context.applicationContext
        return XingDunC2CDeletionRequests(
            account = ::accountKey,
            query = { peer, ids -> XingDunDeletionReads.shared.query("c2c_$peer", ids) },
            remove = { peer, messageID ->
                val session = XingDunSessionManager.currentSession() ?: error("Missing session")
                val response = XingDunSessionManager.apiClient().post<JsonObject>(
                    session, "message/c2cDelete",
                    mapOf("peer_user_id" to peer, "message_server_id" to messageID), JsonObject::class.java,
                )
                XingDunC2CDeletionPolicy.validateDeleted(peer, messageID, response)
            },
            remember = { account, peer, ids -> markers(appContext).remember(account, peer, ids) },
            session = XingDunSessionManager::currentAuthenticationGeneration,
            confirmed = { account, peer, id -> id in markers(appContext).readForAccount(peer, account) },
            commit = { generation, action ->
                XingDunSessionManager.commitIfAuthenticationGeneration(generation as Long, action)
            },
        ).also { coordinator = it }
    }

    @Synchronized private fun markers(context: Context): XingDunC2CDeletionMarkerStore {
        markerStore?.let { return it }
        return XingDunC2CDeletionMarkerStore(context, ::accountKey) { conversationID ->
            XingDunConversationPreviewResolver.clear()
            SearchMessageVisibility.invalidate()
            XingDunPinnedMessageRepository.onC2CDeletion(conversationID)
            listeners.forEach { it(conversationID) }
        }.also { markerStore = it }
    }
}
