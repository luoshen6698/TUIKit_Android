package io.trtc.tuikit.chat.demo.xingdun.session

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunCommunicationFeedback
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupRuntime
import com.google.gson.JsonObject
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.widget.Toast
import android.os.SystemClock
import com.tencent.imsdk.v2.V2TIMUserStatus
import com.tencent.imsdk.v2.V2TIMUserFullInfo
import com.tencent.imsdk.v2.V2TIMValueCallback
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue
import android.util.Log
import androidx.annotation.StringRes
import com.tencent.mmkv.MMKV
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMSDKListener
import com.tencent.qcloud.tuicore.TUILogin
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.contact.ContactStore
import io.trtc.tuikit.atomicxcore.api.login.LoginListener
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.common.AppConstants
import io.trtc.tuikit.chat.demo.xingdun.call.XingDunCallSessionInitializer
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunC2CDeletionRepository
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunC2CDeletionPolicy
import io.trtc.tuikit.chat.demo.xingdun.features.hasPendingFriendRequest
import io.trtc.tuikit.chat.demo.xingdun.launch.XingDunLaunchActivity
import io.trtc.tuikit.chat.demo.xingdun.launch.XingDunStartupRecoveryPolicy
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunStoredSession
import io.trtc.tuikit.chat.demo.xingdun.push.XingDunPushManager
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunRouter
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps UserSig renewal on the current task and owns the only terminal-login redirect. */
internal object XingDunCredentialRecoveryCoordinator {
    private const val TRANSIENT_RETRY_MILLIS = 30_000L
    private const val TRANSPORT_DISCONNECTED = "transport_disconnected"
    private const val TAG = "CredentialRecovery"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = XingDunCredentialRecoveryGate()
    private val authenticatedWakeupSessionGate = XingDunAuthenticatedWakeupSessionGate()
    private val mutableState = MutableStateFlow(XingDunCredentialRecoveryState.NORMAL)
    val state: StateFlow<XingDunCredentialRecoveryState> = mutableState.asStateFlow()

    private lateinit var appContext: Context
    private var foreground = false
    private var installedSigExpiry: Long? = null
    private var scheduledRefreshJob: Job? = null
    private var recoveryJob: Job? = null

    private val mutableConnection = MutableStateFlow(XingDunIMConnection.OFFLINE)
    val connection = mutableConnection.asStateFlow()
    private var loginListener: LoginListener? = null
    private var transportListener: V2TIMSDKListener? = null
    private var owner: XingDunUiSession? = null
    private var health = XingDunIMConnectionHealth()
    private var transportRetry: Job? = null
    private var watchdog: Job? = null
    private var transportProbe: Job? = null
    private var networkLost = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private fun ownsSession(): Boolean {
        val expected = owner ?: return false
        val current = XingDunSessionManager.currentUiSession() ?: return false
        return expected.sameIMLogin(current)
    }

    private fun nativeReady(): Boolean {
        val expected = owner ?: return false
        val sdk = V2TIMManager.getInstance()
        return ownsSession() && sdk.loginStatus == V2TIMManager.V2TIM_STATUS_LOGINED &&
            sdk.loginUser == expected.timUserId && LoginStore.shared.sdkAppID == expected.sdkAppId &&
            TUILogin.getLoginUser() == expected.timUserId
    }

    private fun disconnected(authentication: Boolean = false, connecting: Boolean = false) {
        IMSendQueue.current?.invalidatePeers()
        health.lost(authentication)
        mutableConnection.value = if (connecting) XingDunIMConnection.CONNECTING else XingDunIMConnection.OFFLINE
        scheduleTransportRetry()
    }

    private fun checkConnection(): Boolean {
        if (gate.current() != XingDunCredentialRecoveryState.NORMAL || !ownsSession()) return false
        if ((networkLost || !nativeReady()) && !health.disconnected) disconnected()
        if (!health.disconnected) mutableConnection.value = XingDunIMConnection.ONLINE
        return !health.disconnected
    }

    private fun requireLogin(reason: String) {
        if (owner == null || XingDunTenantSessionCoordinator.isLeaving()) return
        disconnected(authentication = true)
        beginRefresh(reason)
    }

    private fun startWatchdog() {
        if (!foreground || owner == null || watchdog?.isActive == true) return
        watchdog = scope.launch {
            while (foreground) {
                delay(30_000)
                if (checkConnection()) {
                    IMSendQueue.current?.wakeWaitingSends()
                    if (scheduledRefreshJob?.isActive != true) scheduleProactiveRefresh()
                } else scheduleTransportRetry()
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        networkLost = manager.activeNetwork == null
        val tracker = DefaultNetworkTracker<Network>()
        manager.activeNetwork?.let { tracker.available(it) }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                val sender = this
                scope.launch {
                    if (networkCallback !== sender || !tracker.lost(network)) return@launch
                    networkLost = true
                    transportProbe?.cancel()
                    disconnected()
                }
            }

            override fun onAvailable(network: Network) {
                val sender = this
                scope.launch {
                    if (networkCallback !== sender || !foreground) return@launch
                    networkLost = false
                    if (tracker.available(network)) {
                        transportProbe?.cancel()
                        disconnected(connecting = true)
                    }
                    if (!checkConnection()) recoverTransport()
                }
            }
        }
        networkCallback = callback
        runCatching { manager.registerDefaultNetworkCallback(callback) }.onFailure {
            networkCallback = null
            networkLost = false
        }
    }

    private fun stopWatchdog() {
        networkLost = false
        transportProbe?.cancel()
        transportProbe = null
        watchdog?.cancel()
        watchdog = null
        networkCallback?.let { callback ->
            runCatching { appContext.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
    }

    private fun observeLogin() {
        val login = object : LoginListener() {
            override fun onKickedOffline() = dispatch { XingDunCredentialRecoveryCoordinator.onKickedOffline() }
            override fun onLoginExpired() = dispatch { requireLogin("expired_callback") }
            private fun dispatch(action: () -> Unit) {
                val sender = this
                scope.launch {
                    if (loginListener === sender) action()
                }
            }
        }
        loginListener = login
        LoginStore.shared.addLoginListener(login)
    }

    private val friendListener = object : com.tencent.imsdk.v2.V2TIMFriendshipListener() {
        private fun changed() { scope.launch { IMSendQueue.current?.invalidatePeers() } }
        override fun onBlackListAdd(users: List<com.tencent.imsdk.v2.V2TIMFriendInfo>?) = changed()
        override fun onBlackListDeleted(ids: List<String>?) = changed()
        override fun onFriendListAdded(users: List<com.tencent.imsdk.v2.V2TIMFriendInfo>?) = changed()
        override fun onFriendListDeleted(ids: List<String>?) = changed()
        override fun onFriendInfoChanged(users: List<com.tencent.imsdk.v2.V2TIMFriendInfo>?) {
            scope.launch { users.orEmpty().forEach { profileChanged(it.userID, it.userProfile) } }
        }
    }

    private fun profileChanged(id: String?, info: V2TIMUserFullInfo?) {
        val custom = info?.customInfo
        val state = custom?.get("XYFState") ?: custom?.get("Tag_Profile_Custom_XYFState")
        IMSendQueue.current?.peerProfileChanged(id, state?.decodeToString())
    }

    private suspend fun acknowledgeRevocation(expected: XingDunUiSession, proof: IMSendQueue.Proof) {
        try {
            withContext(Dispatchers.IO) {
                val (stamp, session) = XingDunSessionManager.readMessageSessionSnapshot() ?: return@withContext
                if (stamp.authenticationGeneration != expected.authenticationGeneration ||
                    session.timUserId != expected.timUserId || session.sdkAppId != expected.sdkAppId ||
                    !session.companyCode.equals(expected.companyCode, ignoreCase = true) ||
                    session.companyId != expected.companyId || session.outboxGeneration != expected.outboxGeneration ||
                    XingDunTenantBoundary.identity(session)?.key != expected.tenantKey ||
                    XingDunSessionManager.currentMessageReadStamp() != stamp) return@withContext
                XingDunSessionManager.apiClient().post<com.google.gson.JsonObject>(session, "message/c2cRevokeAck",
                    mapOf("grant_id" to proof.id, "grant_key" to proof.key), com.google.gson.JsonObject::class.java)
                Unit
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* The grant is already invalid here. The server can wait for expiry. */ }
    }

    private suspend fun groupSendRestriction(conversation: String, cachedGroup: Boolean): String? {
        val id = conversation.removePrefix("group_")
        val before = XingDunSessionManager.currentUiSession()
        val revision = health.revision
        val unavailable = R.string.xingdun_group_sending_permission_unavailable
        suspend fun read(): Int? {
            check(before != null && ownsSession() && before.sameIMLogin(checkNotNull(XingDunSessionManager.currentUiSession())))
            val restriction = if (cachedGroup) {
                val until = XingDunGroupRuntime.currentUserMuteUntil(id)
                R.string.xingdun_group_personally_muted.takeIf { until > XingDunGroupRuntime.serverSeconds() }
            } else {
                XingDunGroupRuntime.load(id).sendRestrictionAt(XingDunGroupRuntime.serverSeconds())
            }
            check(ownsSession() && before.sameIMLogin(checkNotNull(XingDunSessionManager.currentUiSession())))
            return restriction
        }
        val reason = try {
            read()
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            // A handover invalidates the SDK member snapshot. Only retry the read,
            // never retry a mute decision or assume a failed check grants access.
            val current = XingDunSessionManager.currentUiSession()
            if (before == null || current == null || !before.sameIMLogin(current) ||
                !canRetryGroupRead(error, revision != health.revision || before.apiBaseUrl != current.apiBaseUrl)) {
                XingDunCommunicationFeedback.notice(error, unavailable)
            } else {
                try {
                    if (!checkConnection()) withTimeoutOrNull(10_000L) { connection.first { it == XingDunIMConnection.ONLINE } }
                    else delay(500)
                    if (checkConnection()) read() else unavailable
                } catch (cancel: CancellationException) { throw cancel }
                catch (retryFailure: Exception) { XingDunCommunicationFeedback.notice(retryFailure, unavailable) }
            }
        }
        return reason?.let { appContext.getString(it) }
    }

    private fun observeTransport() {
        stopObservingTransport()
        val expected = XingDunSessionManager.currentUiSession() ?: return
        owner = expected
        health = XingDunIMConnectionHealth()
        IMSendQueue.bind(IMSendQueue(scope, ::checkConnection, recover = { code ->
            if (code == 6208) onKickedOffline() else requireLogin("send_rejected")
        }, restriction = { conversation ->
            XingDunC2CDeletionRepository.sendRestriction(appContext, listOf(conversation))
        }, textRestriction = { conversation ->
            XingDunC2CDeletionRepository.sendRestriction(appContext, listOf(conversation), requestWindow = true)
        }, acknowledge = { proof -> acknowledgeRevocation(expected, proof) }, eligiblePeer = { conversation ->
            val id = conversation.removePrefix("c2c_")
            val contacts = ContactStore.shared.state
            foreground && ownsSession() && contacts.blackList.value.none { it.userID == id } &&
                contacts.friendList.value.any { it.userID == id }
        }, onGroupDenied = { reason ->
            Toast.makeText(appContext, reason, Toast.LENGTH_LONG).show()
        }, outgoingRequest = { conversation ->
            val peer = XingDunC2CDeletionPolicy.peer(conversation, expected.timUserId)
            val session = XingDunSessionManager.currentSession()
            if (peer == null || session == null || session.timUserId != expected.timUserId ||
                session.companyId != expected.companyId || session.companyCode != expected.companyCode ||
                session.sdkAppId != expected.sdkAppId || session.outboxGeneration != expected.outboxGeneration ||
                XingDunSessionManager.currentUiSession()?.let(expected::sameIMLogin) != true) false
            else {
                val result = XingDunSessionManager.apiClient().getNullable<JsonObject>(
                    session, "user/searchForFriend", mapOf("keyword" to peer), JsonObject::class.java,
                )
                XingDunSessionManager.currentUiSession()?.let(expected::sameIMLogin) == true &&
                    hasPendingFriendRequest(result, peer)
            }
        }, forwardRestriction = { conversations ->
            XingDunC2CDeletionRepository.sendRestriction(appContext, conversations).reason
        }, groupRestriction = { conversation ->
            groupSendRestriction(conversation, cachedGroup = false)
        }, cachedGroupMemberRestriction = { conversation ->
            groupSendRestriction(conversation, cachedGroup = true)
        }, timing = { stage, nanos ->
            if (Log.isLoggable("IMSendQueue", Log.DEBUG)) Log.d("IMSendQueue", "$stage us=${nanos / 1000}")
        }, onWaiting = {
            Toast.makeText(appContext, R.string.xingdun_im_disconnected_notice, Toast.LENGTH_SHORT).show()
        }))
        IMSendQueue.current?.enableTextRecovery(appContext,
            expected.outboxOwner, { ownsSession() && XingDunSessionManager.currentUiSession()?.outboxOwner == expected.outboxOwner }) {
            Toast.makeText(appContext, R.string.xingdun_outbox_failure, Toast.LENGTH_LONG).show()
        }
        V2TIMManager.getFriendshipManager().addFriendListener(friendListener)
        observeLogin()
        val listener = object : V2TIMSDKListener() {
            override fun onSelfInfoUpdated(info: V2TIMUserFullInfo?) = dispatch { profileChanged(null, info) }
            override fun onUserInfoChanged(list: MutableList<V2TIMUserFullInfo>?) = dispatch {
                list.orEmpty().forEach { profileChanged(it.userID, it) }
            }
            override fun onUserSigExpired() = dispatch { requireLogin("usersig_callback") }
            override fun onKickedOffline() = dispatch { XingDunCredentialRecoveryCoordinator.onKickedOffline() }
            override fun onConnecting() = update(false, connecting = true)
            override fun onConnectFailed(code: Int, error: String?) {
                if (code == 6208) onKickedOffline() else update(false)
            }
            override fun onConnectSuccess() = update(true)

            private fun dispatch(action: () -> Unit) {
                val sender = this
                scope.launch {
                    if (transportListener === sender) action()
                }
            }

            private fun update(connected: Boolean, connecting: Boolean = false) = dispatch {
                if (connected && !networkLost && health.connected(nativeReady())) {
                    if (gate.current() == XingDunCredentialRecoveryState.NORMAL) resumeTransport()
                } else if (!connected || !health.needsLogin) {
                    disconnected(connecting = connecting)
                }
            }
        }
        transportListener = listener
        V2TIMManager.getInstance().addIMSDKListener(listener)
    }

    private fun resumeTransport() {
        cancelTransportRetry()
        mutableConnection.value = XingDunIMConnection.ONLINE
        IMSendQueue.current?.resume()
        if (scheduledRefreshJob?.isActive != true) scheduleProactiveRefresh()
    }

    private fun recoverTransport() {
        if (transportProbe?.isActive == true || !health.disconnected || !foreground || networkLost ||
            !ownsSession() || gate.current() != XingDunCredentialRecoveryState.NORMAL) return
        val expected = owner ?: return
        val connectionHealth = health
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        fun current() = foreground && owner === expected && connectionHealth === health && ownsSession() &&
            !networkLost && manager?.activeNetwork != null && gate.current() == XingDunCredentialRecoveryState.NORMAL
        transportProbe = scope.launch {
            val action = connectionHealth.verifyTransport(current = ::current, usable = {
                val session = XingDunSessionManager.currentSession()
                val now = System.currentTimeMillis()
                session != null && nativeReady() && session.accessExpiresAtMillis > now &&
                    !XingDunCredentialRefreshPolicy.shouldRefresh(
                        XingDunCredentialRefreshPolicy.effectiveExpiry(installedSigExpiry, session.userSigExpiresAtMillis), now
                    )
            }, probe = { querySelfOnline(expected.timUserId) })
            when (action) {
                TransportAction.RESUME -> resumeTransport()
                TransportAction.REFRESH -> beginRefresh(TRANSPORT_DISCONNECTED)
                TransportAction.IGNORE -> Unit
            }
        }
    }

    private fun scheduleTransportRetry() {
        if (!foreground || owner == null || !health.disconnected || transportRetry?.isActive == true) return
        transportRetry = scope.launch {
            retryDisconnectedTransport(
                disconnected = { foreground && health.disconnected && owner != null },
                attempt = ::recoverTransport,
            )
        }
    }

    private fun cancelTransportRetry() {
        transportProbe?.cancel()
        transportProbe = null
        transportRetry?.cancel()
        transportRetry = null
    }

    private fun stopObservingTransport() {
        XingDunGroupRuntime.clear()
        if (owner != null) V2TIMManager.getFriendshipManager().removeFriendListener(friendListener)
        cancelTransportRetry()
        stopWatchdog()
        owner = null
        installedSigExpiry = null
        mutableConnection.value = XingDunIMConnection.OFFLINE
        IMSendQueue.current?.close()
        loginListener?.let { LoginStore.shared.removeLoginListener(it) }
        loginListener = null
        transportListener?.let { V2TIMManager.getInstance().removeIMSDKListener(it) }
        transportListener = null
    }

    fun initialize(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
    }

    fun onIMLoginRequiredAfterWakeup() {
        if (XingDunSessionManager.currentSession() != null) {
            beginRefresh("push_wakeup")
        }
    }

    private fun onKickedOffline() {
        redirectToLogin(R.string.demo_force_offline)
    }

    fun onAppForeground() {
        foreground = true
        startWatchdog()
        if (checkConnection()) IMSendQueue.current?.resume()
        scheduleTransportRetry()
        scheduleProactiveRefresh()
    }

    fun onAppBackground() {
        foreground = false
        IMSendQueue.current?.invalidatePeers()
        stopWatchdog()
        cancelTransportRetry()
        scheduledRefreshJob?.cancel()
        scheduledRefreshJob = null
    }

    /** Marks a fresh server authentication followed by verified IM login, not proof reuse. */
    fun onAuthenticated() {
        recoveryJob?.cancel()
        recoveryJob = null
        gate.markAuthenticated()
        observeTransport()
        startWatchdog()
        checkConnection()
        val authenticated = XingDunSessionManager.currentSession()
        installedSigExpiry = authenticated?.userSigExpiresAtMillis
        recordAuthenticatedWakeupSession(authenticated)
        mutableState.value = XingDunCredentialRecoveryState.NORMAL
        scheduleProactiveRefresh()
    }

    fun onAuthenticationStarted(): Long {
        stopObservingTransport()
        authenticatedWakeupSessionGate.clear()
        val ticket = gate.markAuthenticating()
        observeLogin()
        recoveryJob?.cancel()
        recoveryJob = null
        scheduledRefreshJob?.cancel()
        scheduledRefreshJob = null
        mutableState.value = XingDunCredentialRecoveryState.AUTHENTICATING
        return ticket
    }

    fun onAuthenticationFailed(ticket: Long? = null) {
        if (!gate.completeAuthenticationFailure(ticket)) return
        stopObservingTransport()
        authenticatedWakeupSessionGate.clear()
        mutableState.value = XingDunCredentialRecoveryState.NORMAL
    }

    fun ownsAuthentication(ticket: Long): Boolean = gate.ownsAuthentication(ticket)

    fun isRefreshing(): Boolean = gate.current() == XingDunCredentialRecoveryState.REFRESHING

    /**
     * Waits for an existing wakeup recovery without starting another authentication request.
     * A non-null result proves recent authentication in this process, not merely cached credentials.
     * Call before onAuthenticationStarted(), which intentionally invalidates this proof.
     */
    suspend fun awaitAuthenticatedWakeupSession(): XingDunStoredSession? = withContext(Dispatchers.Main.immediate) {
        mutableState.first { it != XingDunCredentialRecoveryState.REFRESHING }
        if (gate.current() != XingDunCredentialRecoveryState.NORMAL) return@withContext null
        authenticatedWakeupSessionGate.authenticatedSession(
            currentSession = XingDunSessionManager.currentSession(),
            imSdkAppId = LoginStore.shared.sdkAppID,
            imUserId = TUILogin.getLoginUser(),
            imIsLoggedIn = V2TIMManager.getInstance().loginStatus == V2TIMManager.V2TIM_STATUS_LOGINED,
            nowElapsedMillis = SystemClock.elapsedRealtime(),
            nowEpochMillis = System.currentTimeMillis(),
        )
    }

    fun onSessionLeaving() {
        gate.tryBeginRedirect()
        mutableState.value = XingDunCredentialRecoveryState.REDIRECTING
        stopObservingTransport()
        recoveryJob?.cancel()
        scheduledRefreshJob?.cancel()
        authenticatedWakeupSessionGate.beginSessionLeave()
    }

    fun onSessionCleared() {
        authenticatedWakeupSessionGate.finishSessionLeave()
    }

    fun redirectToLogin(@StringRes noticeResId: Int = R.string.demo_login_expired, ticket: Long? = null) {
        if (!gate.tryBeginRedirect(ticket)) return
        authenticatedWakeupSessionGate.clear()
        Log.w(TAG, "redirect reason=${if (noticeResId == R.string.demo_force_offline) "kicked" else "credential_rejected"}")
        recoveryJob?.cancel()
        recoveryJob = null
        mutableState.value = XingDunCredentialRecoveryState.REDIRECTING
        scheduledRefreshJob?.cancel()
        scheduledRefreshJob = null
        XingDunTenantSessionCoordinator.endInvalidSession()
        appContext.startActivity(Intent(appContext, XingDunLaunchActivity::class.java).apply {
            putExtra(XingDunLaunchActivity.EXTRA_NOTICE_RES_ID, noticeResId)
            putExtra(XingDunLaunchActivity.EXTRA_DISABLE_AUTO_RESTORE, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        })
    }

    private fun beginRefresh(reason: String) {
        if (!::appContext.isInitialized || XingDunTenantSessionCoordinator.isLeaving()) return
        if (reason != "push_wakeup" && !ownsSession()) return
        if (reason == TRANSPORT_DISCONNECTED && !health.disconnected) return
        if (networkLost && owner != null) {
            if (!health.disconnected) disconnected()
            return
        }
        val ticket = gate.tryBeginRefresh() ?: return
        authenticatedWakeupSessionGate.clear()
        scheduledRefreshJob?.cancel()
        scheduledRefreshJob = null
        mutableState.value = XingDunCredentialRecoveryState.REFRESHING
        recoveryJob = scope.launch {
            try {
                when (val outcome = recoverOnCurrentTask()) {
                    is RecoveryOutcome.Success -> completeRefresh(outcome.session, ticket)
                    is RecoveryOutcome.Terminal -> redirectToLogin(outcome.noticeResId, ticket)
                    is RecoveryOutcome.Transient -> {
                        Log.w(TAG, "Credential renewal deferred ($reason): ${outcome.error.javaClass.simpleName}")
                        retryAfterTransientFailure(ticket, transportOnly = reason == TRANSPORT_DISCONNECTED)
                    }
                }
            } finally {
                // A cancelled owner must not leave the UI permanently in REFRESHING.
                if (gate.completeRefresh(ticket)) {
                    mutableState.value = XingDunCredentialRecoveryState.NORMAL
                }
            }
        }
    }

    private suspend fun recoverOnCurrentTask(): RecoveryOutcome {
        val previous = XingDunSessionManager.currentSession()
            ?: return if (XingDunSessionManager.hasStoredSession()) {
                RecoveryOutcome.Transient(IOException("Stored session is temporarily unavailable"))
            } else {
                RecoveryOutcome.Terminal(R.string.demo_login_expired)
            }
        val refreshed = when (val result = refreshCredentialWithFallback()) {
            is RefreshResult.Success -> result.session
            is RefreshResult.Terminal -> return RecoveryOutcome.Terminal(result.noticeResId)
            is RefreshResult.Transient -> return RecoveryOutcome.Transient(result.error)
        }
        if (!sameIdentity(previous, refreshed)) {
            return RecoveryOutcome.Terminal(R.string.xingdun_error_company_mismatch)
        }

        if (owner != null && !ownsSession()) return RecoveryOutcome.Transient(IOException("Session changed"))
        val sdk = V2TIMManager.getInstance()
        if (sdk.loginStatus == V2TIMManager.V2TIM_STATUS_LOGINED &&
            (sdk.loginUser != refreshed.timUserId || LoginStore.shared.sdkAppID != refreshed.sdkAppId)
        ) return RecoveryOutcome.Transient(IOException("Another IM identity is active"))
        // Once the business credential rotates, an older native login cannot release pending sends.
        val loginRevision = health.revision
        val loginResult = withTimeoutOrNull(30_000L) { loginToIM(refreshed) to Unit }
            ?: run {
                disconnected(authentication = true)
                return RecoveryOutcome.Transient(IOException("IM recovery timed out"))
            }
        val loginFailure = loginResult.first
        if (loginFailure != null) {
            if (loginFailure is IMLoginException && loginFailure.code == 6208) {
                return RecoveryOutcome.Terminal(R.string.demo_force_offline)
            }
            disconnected(authentication = true)
            return RecoveryOutcome.Transient(loginFailure)
        }
        if (!XingDunSessionManager.matchesCurrentIMIdentity(refreshed.sdkAppId, refreshed.timUserId)) {
            return RecoveryOutcome.Terminal(R.string.xingdun_error_company_mismatch)
        }
        if (owner == null) observeTransport()
        val confirming = health
        val revision = confirming.revision
        val online = nativeReady() && (!health.disconnected || health.connectedSince(loginRevision) ||
            querySelfOnline(refreshed.timUserId))
        if (confirming !== health || !ownsSession()) {
            return RecoveryOutcome.Transient(IOException("IM login changed"))
        }
        if (!health.confirmLogin(revision, online, !networkLost && nativeReady(), loginRevision)) {
            // A newer loss is authoritative. Never overwrite a newer rejection or
            // convert a failed transport probe into a permanent credential failure.
            if (!health.disconnected) disconnected()
            return RecoveryOutcome.Transient(IOException("IM login not confirmed"))
        }
        return RecoveryOutcome.Success(refreshed)
    }

    private suspend fun querySelfOnline(userId: String): Boolean = withTimeoutOrNull(5_000L) {
        suspendCancellableCoroutine { continuation ->
            V2TIMManager.getInstance().getUserStatus(listOf(userId), object : V2TIMValueCallback<List<V2TIMUserStatus>> {
                override fun onSuccess(values: List<V2TIMUserStatus>?) {
                    if (continuation.isActive) continuation.resume(values.orEmpty().any {
                        it.userID == userId && it.statusType == V2TIMUserStatus.V2TIM_USER_STATUS_ONLINE
                    })
                }

                override fun onError(code: Int, desc: String?) {
                    if (continuation.isActive) continuation.resume(false)
                }
            })
        }
    } ?: false

    private suspend fun refreshCredentialWithFallback(): RefreshResult {
        return try {
            // Renew the complete session, not just UserSig. This also rolls
            // the refresh credential while active, without re-authenticating with a password.
            val session = XingDunSessionManager.restore(
                preferCachedCredentials = false,
                retainCachedCredentialsOnFailure = false,
            ) ?: return if (XingDunSessionManager.hasStoredSession()) {
                RefreshResult.Transient(IOException("Stored session is temporarily unavailable"))
            } else {
                RefreshResult.Terminal(R.string.demo_login_expired)
            }
            RefreshResult.Success(session)
        } catch (error: Throwable) {
            if (error is XingDunApiException && error.reason == "login_ip_restricted") {
                return RefreshResult.Terminal(R.string.xingdun_login_ip_restricted)
            }
            if (error is CancellationException) throw error
            // Only restore's explicit rejection clears a session. A malformed or
            // temporarily unavailable response must not revoke local authentication.
            RefreshResult.Transient(error)
        }
    }

    private suspend fun loginToIM(session: XingDunStoredSession): Throwable? =
        suspendCancellableCoroutine { continuation ->
            XingDunTenantSessionCoordinator.loginToIM(
                appContext,
                session.sdkAppId,
                session.timUserId,
                session.userSig,
                object : CompletionHandler {
                    override fun onSuccess() {
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun onFailure(code: Int, desc: String) {
                        if (continuation.isActive) {
                            continuation.resume(IMLoginException(code, desc))
                        }
                    }
                },
            )
        }

    private fun completeRefresh(session: XingDunStoredSession, ticket: Long) {
        if (!gate.completeRefresh(ticket)) return
        cancelTransportRetry()
        startWatchdog()
        mutableConnection.value = XingDunIMConnection.ONLINE
        installedSigExpiry = session.userSigExpiresAtMillis
        recordAuthenticatedWakeupSession(session)
        XingDunCallSessionInitializer.initialize(
            appContext,
            session.sdkAppId,
            session.timUserId,
            session.userSig,
        )
        XingDunPushManager.syncDeviceRegistration()
        MMKV.defaultMMKV().encode(AppConstants.KEY_LOGIN_USER, session.timUserId)
        mutableState.value = XingDunCredentialRecoveryState.NORMAL
        IMSendQueue.current?.resume()
        XingDunRouter.consumePendingRoute()
        scheduleProactiveRefresh(afterRenewal = true)
    }

    private fun recordAuthenticatedWakeupSession(session: XingDunStoredSession?) {
        authenticatedWakeupSessionGate.clear()
        if (session == null || XingDunSessionManager.currentSession() != session || !isLoggedInto(session) ||
            V2TIMManager.getInstance().loginStatus != V2TIMManager.V2TIM_STATUS_LOGINED
        ) {
            return
        }
        authenticatedWakeupSessionGate.recordAuthenticated(session, SystemClock.elapsedRealtime())
    }

    private fun retryAfterTransientFailure(ticket: Long, transportOnly: Boolean) {
        if (!gate.completeRefresh(ticket)) return
        mutableState.value = XingDunCredentialRecoveryState.NORMAL
        if (!foreground) return
        if (networkLost || health.disconnected || !nativeReady()) {
            disconnected()
            return
        }
        cancelTransportRetry()
        mutableConnection.value = XingDunIMConnection.ONLINE
        IMSendQueue.current?.resume()
        scheduledRefreshJob = scope.launch {
            delay(TRANSIENT_RETRY_MILLIS)
            if (foreground) {
                if (transportOnly) scheduleProactiveRefresh() else beginRefresh("transient_retry")
            }
        }
    }

    private fun scheduleProactiveRefresh(afterRenewal: Boolean = false) {
        scheduledRefreshJob?.cancel()
        scheduledRefreshJob = null
        if (!foreground || owner == null || health.disconnected || gate.current() != XingDunCredentialRecoveryState.NORMAL) return
        val session = XingDunSessionManager.currentSession() ?: return
        if (!isLoggedInto(session)) return
        val now = System.currentTimeMillis()
        val expiry = XingDunCredentialRefreshPolicy.effectiveExpiry(installedSigExpiry, session.userSigExpiresAtMillis)
        val wait = XingDunCredentialRefreshPolicy.delayUntilRefresh(expiry, now)
        if (wait == 0L && !afterRenewal) {
            beginRefresh("proactive_foreground")
            return
        }
        val expected = owner
        scheduledRefreshJob = scope.launch {
            delay(if (wait > 0L) wait else TRANSIENT_RETRY_MILLIS)
            if (!foreground || owner !== expected || !ownsSession()) return@launch
            scheduledRefreshJob = null
            // A concurrent business refresh can replace the credential while this timer sleeps.
            scheduleProactiveRefresh()
        }
    }

    private fun isLoggedInto(session: XingDunStoredSession): Boolean =
        LoginStore.shared.sdkAppID == session.sdkAppId && TUILogin.getLoginUser() == session.timUserId

    private fun sameIdentity(first: XingDunStoredSession, second: XingDunStoredSession): Boolean =
        first.sdkAppId == second.sdkAppId &&
            first.timUserId == second.timUserId &&
            first.companyCode.equals(second.companyCode, ignoreCase = true) &&
            first.companyId == second.companyId

    private sealed interface RecoveryOutcome {
        data class Success(val session: XingDunStoredSession) : RecoveryOutcome
        data class Terminal(@StringRes val noticeResId: Int) : RecoveryOutcome
        data class Transient(val error: Throwable) : RecoveryOutcome
    }

    private sealed interface RefreshResult {
        data class Success(val session: XingDunStoredSession) : RefreshResult
        data class Terminal(@StringRes val noticeResId: Int) : RefreshResult
        data class Transient(val error: Throwable) : RefreshResult
    }

    private class IMLoginException(val code: Int, description: String) :
        Exception("IM login failed ($code): $description")
}

internal suspend fun retryDisconnectedTransport(
    disconnected: () -> Boolean,
    attempt: () -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) },
) {
    var round = 0
    while (disconnected()) {
        wait(XingDunStartupRecoveryPolicy.retryDelayMillis(round))
        if (!disconnected()) return
        attempt()
        round = (round + 1).coerceAtMost(3)
    }
}


internal fun canRetryGroupRead(error: Exception, changed: Boolean): Boolean =
    io.trtc.tuikit.chat.demo.xingdun.network.XingDunChatRoutes.transient(error) ||
        (changed && error is IllegalStateException)
