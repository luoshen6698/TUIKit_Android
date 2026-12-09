package io.trtc.tuikit.chat.demo.xingdun.session

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import com.tencent.mmkv.MMKV
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMSDKListener
import com.tencent.qcloud.tuicore.TUILogin
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.common.AppConstants
import io.trtc.tuikit.chat.demo.xingdun.call.XingDunCallSessionInitializer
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
    private var scheduledRefreshJob: Job? = null
    private var recoveryJob: Job? = null

    private var transportListener: V2TIMSDKListener? = null
    private var transportDisconnected = false
    private var transportRetry: Job? = null

    private fun observeTransport() {
        stopObservingTransport()
        val listener = object : V2TIMSDKListener() {
            override fun onConnecting() = update(false)
            override fun onConnectFailed(code: Int, error: String?) = update(false)
            override fun onConnectSuccess() = update(true)

            private fun update(connected: Boolean) {
                val sender = this
                scope.launch {
                    if (transportListener !== sender) return@launch
                    transportDisconnected = !connected
                    if (connected) cancelTransportRetry() else scheduleTransportRetry()
                }
            }
        }
        transportListener = listener
        V2TIMManager.getInstance().addIMSDKListener(listener)
    }

    private fun scheduleTransportRetry() {
        if (!foreground || !transportDisconnected || transportRetry?.isActive == true) return
        transportRetry = scope.launch {
            retryDisconnectedTransport(
                disconnected = { foreground && transportDisconnected },
                attempt = {
                    val online = appContext.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
                    if (online && gate.current() == XingDunCredentialRecoveryState.NORMAL) {
                        beginRefresh(TRANSPORT_DISCONNECTED)
                    }
                },
            )
        }
    }

    private fun cancelTransportRetry() {
        transportRetry?.cancel()
        transportRetry = null
    }

    private fun stopObservingTransport() {
        cancelTransportRetry()
        transportDisconnected = false
        transportListener?.let { V2TIMManager.getInstance().removeIMSDKListener(it) }
        transportListener = null
    }

    fun initialize(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
    }

    fun onLoginExpired() {
        beginRefresh("expired_callback")
    }

    fun onUserSigExpired() {
        beginRefresh("usersig_callback")
    }

    fun onIMLoginRequiredAfterWakeup() {
        if (XingDunSessionManager.currentSession() != null) {
            beginRefresh("push_wakeup")
        }
    }

    fun onKickedOffline() {
        redirectToLogin(R.string.demo_force_offline)
    }

    fun onAppForeground() {
        foreground = true
        if (transportListener != null && V2TIMManager.getInstance().loginStatus == V2TIMManager.V2TIM_STATUS_LOGOUT) {
            transportDisconnected = true
        }
        scheduleTransportRetry()
        scheduleProactiveRefresh()
    }

    fun onAppBackground() {
        foreground = false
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
        recordAuthenticatedWakeupSession(XingDunSessionManager.currentSession())
        mutableState.value = XingDunCredentialRecoveryState.NORMAL
        scheduleProactiveRefresh()
    }

    fun onAuthenticationStarted(): Long {
        stopObservingTransport()
        authenticatedWakeupSessionGate.clear()
        val ticket = gate.markAuthenticating()
        recoveryJob?.cancel()
        recoveryJob = null
        scheduledRefreshJob?.cancel()
        scheduledRefreshJob = null
        mutableState.value = XingDunCredentialRecoveryState.AUTHENTICATING
        return ticket
    }

    fun onAuthenticationFailed(ticket: Long? = null) {
        if (!gate.completeAuthenticationFailure(ticket)) return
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
        XingDunTenantSessionCoordinator.logout {
            appContext.startActivity(Intent(appContext, XingDunLaunchActivity::class.java).apply {
                putExtra(XingDunLaunchActivity.EXTRA_NOTICE_RES_ID, noticeResId)
                putExtra(XingDunLaunchActivity.EXTRA_DISABLE_AUTO_RESTORE, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
        }
    }

    private fun beginRefresh(reason: String) {
        if (!::appContext.isInitialized) return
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

        val loginResult = withTimeoutOrNull(30_000L) { loginToIM(refreshed) to Unit }
            ?: return RecoveryOutcome.Transient(IOException("IM recovery timed out"))
        val loginFailure = loginResult.first
        if (loginFailure != null) {
            return RecoveryOutcome.Transient(loginFailure)
        }
        if (!XingDunSessionManager.matchesCurrentIMIdentity(refreshed.sdkAppId, refreshed.timUserId) ||
            LoginStore.shared.sdkAppID != refreshed.sdkAppId ||
            TUILogin.getLoginUser() != refreshed.timUserId
        ) {
            return RecoveryOutcome.Terminal(R.string.xingdun_error_company_mismatch)
        }
        return RecoveryOutcome.Success(refreshed)
    }

    private suspend fun refreshCredentialWithFallback(): RefreshResult {
        return try {
            // Renew the complete session, not just the one-hour UserSig. This also rolls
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
        XingDunRouter.consumePendingRoute()
        scheduleProactiveRefresh()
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
        scheduledRefreshJob = scope.launch {
            delay(TRANSIENT_RETRY_MILLIS)
            if (foreground) {
                if (transportOnly) scheduleProactiveRefresh() else beginRefresh("transient_retry")
            }
        }
    }

    private fun scheduleProactiveRefresh() {
        scheduledRefreshJob?.cancel()
        scheduledRefreshJob = null
        if (!foreground || gate.current() != XingDunCredentialRecoveryState.NORMAL) return
        val session = XingDunSessionManager.currentSession() ?: return
        if (!isLoggedInto(session)) return
        val now = System.currentTimeMillis()
        if (XingDunCredentialRefreshPolicy.shouldRefresh(session.userSigExpiresAtMillis, now)) {
            beginRefresh("proactive_foreground")
            return
        }
        scheduledRefreshJob = scope.launch {
            delay(XingDunCredentialRefreshPolicy.delayUntilRefresh(session.userSigExpiresAtMillis, now))
            if (foreground) beginRefresh("proactive_timer")
        }
    }

    private fun isLoggedInto(session: XingDunStoredSession): Boolean =
        LoginStore.shared.sdkAppID == session.sdkAppId && TUILogin.getLoginUser() == session.timUserId

    private fun sameIdentity(first: XingDunStoredSession, second: XingDunStoredSession): Boolean =
        first.sdkAppId == second.sdkAppId &&
            first.timUserId == second.timUserId &&
            first.companyCode.equals(second.companyCode, ignoreCase = true) &&
            first.companyId == second.companyId

    private fun isTransient(error: Throwable): Boolean = when (error) {
        is IOException -> true
        is XingDunApiException -> error.httpStatus == 429 ||
            error.businessCode == 429 ||
            (error.httpStatus ?: 0) >= 500 ||
            (error.businessCode ?: 0) >= 500
        is IMLoginException -> true
        else -> false
    }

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
