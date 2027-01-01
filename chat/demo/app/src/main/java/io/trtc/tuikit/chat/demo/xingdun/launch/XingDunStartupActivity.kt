package io.trtc.tuikit.chat.demo.xingdun.launch

import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.Button
import android.widget.Toast
import android.widget.ScrollView
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tencent.mmkv.MMKV
import com.tencent.qcloud.tuicore.TUILogin
import com.tencent.qcloud.tuikit.tuicallkit.TUICallKitImpl
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunTenantSessionCoordinator
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.atomicxcore.api.call.CallStore
import io.trtc.tuikit.atomicxcore.api.call.CallParticipantStatus
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.Application
import io.trtc.tuikit.chat.demo.common.AppConstants
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunPrivacyConsentStore
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunLegalActivity
import io.trtc.tuikit.chat.demo.main.MainActivity
import io.trtc.tuikit.chat.demo.xingdun.call.XingDunCallSessionInitializer
import io.trtc.tuikit.chat.demo.xingdun.main.XingDunMessageFirstFramePreloader
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunStoredSession
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunVersionCheckResult
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunVersionGate
import io.trtc.tuikit.chat.demo.xingdun.push.XingDunPushManager
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunNotificationIntentReader
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunRouter
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunCredentialRecoveryCoordinator
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunCredentialRecoveryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlin.coroutines.resume

/**
 * Hands off from the system splash to a lightweight status view while the existing enterprise,
 * version, session and IM startup work runs. Enterprise and authentication remain fallbacks.
 */
class XingDunStartupActivity : AppCompatActivity() {

    private var hasRouted = false
    private var timeoutJob: Job? = null
    private lateinit var startupStatusView: TextView
    private lateinit var retryButton: Button
    private val retrySignals = Channel<Unit>(Channel.CONFLATED)
    private var recoveryStartedAt = 0L
    private var recoveringConnection = false
    private var waitingToRetry = false
    private var waitingForPolicy = false
    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // A connection can return while the failed attempt is still unwinding.
            // The conflated channel wakes the next backoff without starting a second login.
            retrySignals.trySend(Unit)
        }
    }
    private var incomingCallLaunch = false
    private var authenticationTicket: Long? = null
    private val startupStartedAt = SystemClock.elapsedRealtime()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        setTheme(R.style.TravelAuthTheme)
        super.onCreate(savedInstanceState)
        // A vendor push URI is an envelope, not an enterprise invitation. Preserve its extras
        // for the account-scoped notification reader after consent/authentication.
        val entry = intent
        if (entry?.component?.className == "com.tencent.qcloud.tim.push.TIMPushOpenActivity" ||
            (entry?.data?.scheme == "pushscheme" && entry.data?.host == "com.tencent.qcloud.uniapp" &&
                entry.data?.path == "/detail")) {
            intent = Intent(entry).apply { data = null }
        }
        val hasConsent = XingDunPrivacyConsentStore(noBackupFilesDir).hasConsent()
        val servicesReady = (application as Application).servicesInitialized
        val queuedNotification = hasConsent && servicesReady && intent?.data == null &&
            XingDunNotificationIntentReader.readAndStage(intent, "startup")
        if (queuedNotification && !XingDunSessionManager.updateRequired() &&
            XingDunSessionManager.currentSession()?.let(::hasIncomingCall) != true
        ) {
            val conversation = XingDunRouter.takeConversationIntent(this, requireExistingNavigation = true)
            if (conversation != null) {
                val main = MainActivity.reuseMainIntent(this, MainActivity.TAB_MESSAGES)
                if (main != null) {
                    startActivities(arrayOf(main, conversation))
                    finish()
                } else {
                    routeToHome(conversation)
                }
                return
            }
        }
        XingDunRouter.markStartupPending()
        setContentView(R.layout.xingdun_activity_startup_loading)
        startupStatusView = findViewById(R.id.xingdun_startup_status)
        retryButton = findViewById<Button>(R.id.xingdun_startup_retry).apply {
            setOnClickListener { retrySignals.trySend(Unit) }
        }
        splashScreen.setKeepOnScreenCondition { false }

        when {
            !hasConsent -> showFirstLaunchPrivacyDialog()
            servicesReady -> continueStartup(readNotification = false)
            else -> startAfterConsent()
        }
    }

    private fun showFirstLaunchPrivacyDialog() {
        startupStatusView.setText(R.string.xingdun_first_privacy_title)
        findViewById<View>(R.id.xingdun_startup_progress).visibility = View.GONE
        val agreement = Button(this).apply {
            setText(R.string.xingdun_user_agreement_link)
            setOnClickListener { XingDunLegalActivity.openFromConsent(this@XingDunStartupActivity, false) }
        }
        val privacy = Button(this).apply {
            setText(R.string.xingdun_privacy_policy_link)
            setOnClickListener { XingDunLegalActivity.openFromConsent(this@XingDunStartupActivity, true) }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(TextView(context).apply {
                setText(R.string.ta_first_privacy_body)
                textSize = 12f
            })
            addView(agreement)
            addView(privacy)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.xingdun_first_privacy_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setCancelable(false)
            .setNegativeButton(R.string.xingdun_first_privacy_decline) { _, _ -> finishAndRemoveTask() }
            .setPositiveButton(R.string.xingdun_first_privacy_accept, null)
            .create()
        dialog.setOnShowListener {
            val accept = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val actions = listOf(accept, dialog.getButton(AlertDialog.BUTTON_NEGATIVE), agreement, privacy)
            accept.setOnClickListener {
                actions.forEach { it.isEnabled = false }
                accept.setText(R.string.xingdun_first_privacy_saving)
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { XingDunPrivacyConsentStore(noBackupFilesDir).accept() }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w("XingDunConsent", "stage=save outcome=failed error=${error.javaClass.simpleName}")
                        accept.setText(R.string.xingdun_first_privacy_accept)
                        actions.forEach { it.isEnabled = true }
                        Toast.makeText(this@XingDunStartupActivity, R.string.xingdun_first_privacy_save_failed, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    Log.i("XingDunConsent", "stage=save outcome=saved")
                    dialog.dismiss()
                    startAfterConsent()
                }
            }
        }
        dialog.show()
    }

    private fun startAfterConsent() {
        val progress = findViewById<View>(R.id.xingdun_startup_progress)
        progress.visibility = View.VISIBLE
        retryButton.visibility = View.GONE
        startupStatusView.setText(R.string.xingdun_first_privacy_starting)
        startupStatusView.doOnPreDraw {
            // Some SDK setup runs on the main thread. Draw the status before starting it.
            startupStatusView.post {
                if (isFinishing || isDestroyed) return@post
                if ((application as Application).initializeAfterPrivacyConsent()) {
                    retryButton.setOnClickListener { retrySignals.trySend(Unit) }
                    continueStartup()
                } else {
                    progress.visibility = View.GONE
                    startupStatusView.setText(R.string.xingdun_first_privacy_start_failed)
                    retryButton.setOnClickListener { startAfterConsent() }
                    retryButton.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun continueStartup(readNotification: Boolean = true) {
        if (intent?.data != null) {
            routeToEnterpriseAccess()
            return
        }

        // Keep the destination account-scoped while the existing authenticated startup runs.
        if (readNotification) XingDunNotificationIntentReader.readAndStage(intent, "startup")

        incomingCallLaunch = XingDunIncomingCallLaunchPolicy.hasCallHint(intent?.getStringExtra("ext")) ||
            XingDunSessionManager.currentSession()?.let(::hasIncomingCall) == true
        updateStartupStatus(R.string.xingdun_startup_checking_account)
        logStartup("entry")

        lifecycleScope.launch {
            try {
                recoveryStartedAt = SystemClock.elapsedRealtime()
                // One deadline for the whole launch, including all backoff intervals.
                timeoutJob = launch {
                    for (at in listOf(XingDunStartupRecoveryPolicy.CONNECTING_MILLIS, XingDunStartupRecoveryPolicy.PROMPT_MILLIS)) {
                        delay(at - (SystemClock.elapsedRealtime() - recoveryStartedAt))
                        if (!isStartupActive() || incomingCallLaunch || waitingForPolicy) continue
                        // A slow first request may still be in flight at the deadline.
                        if (!waitingToRetry && XingDunSessionManager.hasStoredSession()) recoveringConnection = true
                        if (recoveringConnection) renderRecovery()
                    }
                }
                var failures = 0
                while (isStartupActive()) {
                    awaitForeground(Lifecycle.State.STARTED)
                    waitingToRetry = false
                    if (recoveringConnection) renderRecovery() else retryButton.visibility = View.GONE
                    while (retrySignals.tryReceive().isSuccess) { /* Discard a prior retry signal. */ }
                    try {
                        prepareAuthenticatedStartup()
                        break
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (error is io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException &&
                            error.reason == "login_ip_restricted") {
                            XingDunCredentialRecoveryCoordinator.redirectToLogin(R.string.xingdun_login_ip_restricted)
                            break
                        }
                        failStartupAuthentication()
                        if (!isStartupActive() ||
                            XingDunCredentialRecoveryCoordinator.state.value == XingDunCredentialRecoveryState.REDIRECTING
                        ) break
                        // Fail closed while retaining the account. Only a confirmed rejection
                        // may route to sign-in; a failed connection is not a logout event.
                        Log.w("XingDunStartup", "stage=session_recovery outcome=retry failure=${error.javaClass.simpleName}")
                        waitingToRetry = true
                        val notice = (error as? StartupRetryException)?.noticeResId
                            ?: XingDunAuthenticationErrorPresenter.recovery(error)
                            ?: R.string.xingdun_startup_recovering_session
                        recoveringConnection = notice == R.string.xingdun_startup_recovering_session
                        if (recoveringConnection) {
                            renderRecovery()
                        } else {
                            if (incomingCallLaunch) updateStartupStatus(notice)
                            else startupStatusView.text = XingDunAuthenticationErrorPresenter.text(this@XingDunStartupActivity, notice, error)
                            retryButton.isEnabled = true
                            retryButton.visibility = View.VISIBLE
                        }
                        if (notice == R.string.xingdun_force_update || notice == R.string.xingdun_force_update_url_invalid) {
                            // Recheck on user action, returning from an update or a network change.
                            retrySignals.receive()
                        } else {
                            withTimeoutOrNull(XingDunStartupRecoveryPolicy.retryDelayMillis(failures++)) {
                                retrySignals.receive()
                            }
                        }
                    }
                }
            } finally {
                failStartupAuthentication()
            }
        }
    }

    private suspend fun prepareAuthenticatedStartup() = coroutineScope {
        var enterprise = XingDunSessionManager.currentEnterprise()
        if (enterprise == null) {
            if (XingDunSessionManager.hasStoredSession()) throw StartupRetryException()
            updateStartupStatus(R.string.xingdun_startup_loading_enterprise)
            enterprise = runCatching { XingDunSessionManager.attemptSimpleEnterprise() }.getOrNull()
        }
        if (enterprise == null) {
            if (!isStartupActive()) return@coroutineScope
            routeToEnterpriseAccess()
            return@coroutineScope
        }

        val startupSession = XingDunSessionManager.currentSession()
        if (startupSession == null) {
            if (XingDunSessionManager.hasStoredSession()) throw StartupRetryException()
            routeToAuthentication()
            return@coroutineScope
        }

        // The push wakeup owner may already be restoring this exact account. Join its verified
        // result instead of rotating the session and logging into IM a second time.
        val wakeupSession = XingDunCredentialRecoveryCoordinator.awaitAuthenticatedWakeupSession()
        if (!isStartupActive() ||
            XingDunCredentialRecoveryCoordinator.state.value == XingDunCredentialRecoveryState.REDIRECTING
        ) return@coroutineScope
        if (wakeupSession == null) authenticationTicket = XingDunCredentialRecoveryCoordinator.onAuthenticationStarted()
        logStartup(if (wakeupSession != null) "reuse_verified_wakeup" else "restore_begin")

        if (!recoveringConnection) updateStartupStatus(R.string.xingdun_startup_checking_account)
        val validationIsFresh = startupValidationIsFresh(enterprise.companyCode)
        // These checks still gate normal app access, but must not cover a valid incoming call.
        val enterpriseRefresh = async {
            if (validationIsFresh) Result.success(enterprise)
            else startupResult("enterprise") { XingDunSessionManager.refreshSelectedEnterprise() }
        }
        val versionCheck = async {
            if (validationIsFresh) null
            else startupResult("version") { XingDunSessionManager.checkVersion() }
        }
        if (!validationIsFresh && XingDunStartupRecoveryPolicy.awaitPilotDirectory(
                enterprise,
                incomingCall = { incomingCallLaunch || hasIncomingCall(startupSession) },
                authenticatedWakeup = wakeupSession != null,
                refresh = enterpriseRefresh,
            )
        ) {
            if (!isStartupActive() || authenticationTicket?.let {
                    XingDunCredentialRecoveryCoordinator.ownsAuthentication(it)
                } != true
            ) return@coroutineScope
            if (!XingDunSessionManager.matchesCurrentIMIdentity(startupSession.sdkAppId, startupSession.timUserId)) {
                throw StartupRetryException()
            }
        }
        val restoredSession = (if (wakeupSession != null) Result.success(wakeupSession)
            else startupResult("restore") { XingDunSessionManager.restore(preferCachedCredentials = true) })
            .getOrThrow()
        if (!isStartupActive()) return@coroutineScope
        if (restoredSession == null) {
            if (XingDunSessionManager.hasStoredSession()) throw StartupRetryException()
            failStartupAuthentication()
            routeToAuthentication(R.string.xingdun_session_expired)
            return@coroutineScope
        }
        if (authenticationTicket?.let { !XingDunCredentialRecoveryCoordinator.ownsAuthentication(it) } == true) {
            return@coroutineScope
        }

        if (!recoveringConnection) updateStartupStatus(R.string.xingdun_connecting_im)
        val imLoginFailure = if (wakeupSession != null) 0 else {
            withTimeoutOrNull(IM_LOGIN_TIMEOUT_MILLIS) { loginToIM(restoredSession) }
                ?: R.string.xingdun_startup_recovering_session
        }
        logStartup("im_ready")
        if (!isStartupActive()) {
            return@coroutineScope
        }
        if (authenticationTicket?.let { !XingDunCredentialRecoveryCoordinator.ownsAuthentication(it) } == true) {
            return@coroutineScope
        }
        if (imLoginFailure == R.string.demo_force_offline) {
            XingDunCredentialRecoveryCoordinator.redirectToLogin(R.string.demo_force_offline)
            return@coroutineScope
        }
        if (imLoginFailure != 0) {
            throw StartupRetryException(imLoginFailure)
        }
        if (!XingDunSessionManager.matchesCurrentIMIdentity(restoredSession.sdkAppId, restoredSession.timUserId) ||
            LoginStore.shared.sdkAppID != restoredSession.sdkAppId ||
            TUILogin.getLoginUser() != restoredSession.timUserId
        ) {
            throw StartupRetryException(R.string.xingdun_error_company_mismatch)
        }

        MMKV.defaultMMKV().encode(AppConstants.KEY_LOGIN_USER, restoredSession.timUserId)
        if (wakeupSession == null) {
            XingDunCredentialRecoveryCoordinator.onAuthenticated()
            authenticationTicket = null
        }
        val callReady = if (incomingCallLaunch || hasIncomingCall(restoredSession)) {
            withTimeoutOrNull(5_000) {
                XingDunCallSessionInitializer.awaitReady(
                    this@XingDunStartupActivity,
                    restoredSession.sdkAppId,
                    restoredSession.timUserId,
                    restoredSession.userSig,
                )
            } == true
        } else {
            XingDunCallSessionInitializer.initialize(
                this@XingDunStartupActivity,
                restoredSession.sdkAppId,
                restoredSession.timUserId,
                restoredSession.userSig,
            )
            false
        }
        logStartup("call_ready")
        XingDunPushManager.syncDeviceRegistration()
        if (callReady && incomingCallLaunch && !hasIncomingCall(restoredSession)) {
            withTimeoutOrNull(2_000) {
                combine(CallStore.shared.observerState.selfInfo, CallStore.shared.observerState.activeCall) { _, _ ->
                    hasIncomingCall(restoredSession)
                }.first { it }
            }
        }
        awaitIncomingCallIfPresent(restoredSession)
        if (!isStartupActive()) return@coroutineScope

        waitingForPolicy = true
        retryButton.visibility = View.GONE
        val enterpriseResult: Result<*>
        val versionResult: Result<XingDunVersionCheckResult>?
        try {
            if (!enterpriseRefresh.isCompleted) updateStartupStatus(R.string.xingdun_startup_loading_enterprise)
            enterpriseResult = enterpriseRefresh.await()
            if (!versionCheck.isCompleted) updateStartupStatus(R.string.xingdun_checking_version)
            versionResult = versionCheck.await()
        } finally {
            waitingForPolicy = false
        }
        awaitIncomingCallIfPresent(restoredSession)
        if (!isStartupActive()) return@coroutineScope
        val enterpriseRefreshError = enterpriseResult.exceptionOrNull()
        if (enterpriseRefreshError != null &&
            !XingDunSessionManager.shouldRetainCachedEnterprise(enterpriseRefreshError)
        ) {
            // A changed/unreadable configuration must be revalidated, not erase the account.
            throw enterpriseRefreshError
        }
        // A transient failure keeps the existing offline startup behavior, but can
        // never lift a previously confirmed requirement for this installed build.
        if (XingDunSessionManager.updateRequired() && versionResult?.getOrNull()?.isForce != true) {
            throw StartupRetryException(R.string.xingdun_force_update)
        }
        versionResult?.getOrNull()?.takeIf { it.hasUpdate }?.let {
            timeoutJob?.cancel()
            retryButton.visibility = View.GONE
            if (!awaitUpdateDecision(it)) {
                throw StartupRetryException(R.string.xingdun_force_update)
            }
        }
        if (!validationIsFresh && enterpriseResult.isSuccess && versionResult?.isSuccess == true) {
            markStartupValidationFresh(enterprise.companyCode)
        }
        if (!isStartupActive()) return@coroutineScope
        incomingCallLaunch = false
        timeoutJob?.cancel()
        retryButton.visibility = View.GONE
        if (!XingDunRouter.hasReadyStartupConversation()) {
            updateStartupStatus(R.string.xingdun_startup_loading_messages)
            XingDunMessageFirstFramePreloader.preload(this@XingDunStartupActivity, restoredSession)
        }
        awaitIncomingCallIfPresent(restoredSession)
        // Do not pull an app back over the user's foreground app after a slow recovery.
        awaitForeground(Lifecycle.State.RESUMED)
        if (!isStartupActive() || !XingDunSessionManager.matchesCurrentIMIdentity(
                restoredSession.sdkAppId, restoredSession.timUserId,
            ) || LoginStore.shared.sdkAppID != restoredSession.sdkAppId ||
            TUILogin.getLoginUser() != restoredSession.timUserId
        ) {
            if (isStartupActive()) throw StartupRetryException()
            return@coroutineScope
        }
        routeToHome()
    }

    private suspend fun awaitUpdateDecision(result: XingDunVersionCheckResult): Boolean {
        val version = result.latestVersion ?: if (result.isForce) {
            throw StartupRetryException(R.string.xingdun_force_update_url_invalid)
        } else return true
        val uri = version.downloadUrl?.trim()?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?.takeIf { it.scheme == "https" && !it.host.isNullOrBlank() }
        if (uri == null) {
            if (result.isForce) throw StartupRetryException(R.string.xingdun_force_update_url_invalid)
            return true
        }
        awaitForeground(Lifecycle.State.RESUMED)
        return suspendCancellableCoroutine { continuation ->
            fun complete(proceed: Boolean) {
                if (continuation.isActive) continuation.resume(proceed)
            }
            val dialog = AlertDialog.Builder(this)
                .setTitle(if (result.isForce) R.string.xingdun_force_update else R.string.xingdun_update_available)
                .setCancelable(!result.isForce)
                .apply {
                    if (!result.isForce) setNegativeButton(R.string.xingdun_update_later) { _, _ -> complete(true) }
                }
                .setOnCancelListener { complete(!result.isForce) }
                .createUpdateDialog(result.isForce,
                    listOfNotNull(version.versionName ?: version.versionCode, version.updateLog).joinToString("\n\n")
                ) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        .onFailure { Toast.makeText(this, R.string.auth_update_open_failed, Toast.LENGTH_LONG).show() }
                    complete(!result.isForce)
                }
            continuation.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
            dialog.show()
        }
    }

    override fun onStart() {
        super.onStart()
        val manager = getSystemService(ConnectivityManager::class.java)
        networkCallbackRegistered = runCatching {
            manager.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                networkCallback,
            )
            true
        }.getOrDefault(false)
        if (waitingToRetry) retrySignals.trySend(Unit)
    }

    override fun onStop() {
        if (networkCallbackRegistered) {
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        super.onStop()
    }

    private class StartupRetryException(
        @StringRes val noticeResId: Int = R.string.xingdun_startup_recovering_session,
    ) : Exception()

    private suspend fun awaitForeground(minimum: Lifecycle.State) {
        if (lifecycle.currentState.isAtLeast(minimum)) return
        suspendCancellableCoroutine<Unit> { continuation ->
            val observer = object : LifecycleEventObserver {
                override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: Lifecycle.Event) {
                    if (source.lifecycle.currentState.isAtLeast(minimum)) {
                        source.lifecycle.removeObserver(this)
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }
            continuation.invokeOnCancellation { runOnUiThread { lifecycle.removeObserver(observer) } }
            lifecycle.addObserver(observer)
        }
    }

    private fun hasIncomingCall(session: XingDunStoredSession): Boolean {
        val self = CallStore.shared.observerState.selfInfo.value
        val call = CallStore.shared.observerState.activeCall.value
        return XingDunIncomingCallLaunchPolicy.canHandOff(
            identityMatches = XingDunSessionManager.matchesCurrentIMIdentity(session.sdkAppId, session.timUserId) &&
                LoginStore.shared.sdkAppID == session.sdkAppId && TUILogin.getLoginUser() == session.timUserId &&
                self.id == session.timUserId,
            callId = call.callId,
            selfIsCallee = call.inviterId != session.timUserId,
            isWaitingOrAccepted = self.status == CallParticipantStatus.Waiting || self.status == CallParticipantStatus.Accept,
            hasMediaType = call.mediaType != null,
        )
    }

    private suspend fun awaitIncomingCallIfPresent(session: XingDunStoredSession) {
        val hasCall = hasIncomingCall(session)
        if (!hasCall && !incomingCallLaunch) return
        incomingCallLaunch = true
        timeoutJob?.cancel()
        updateStartupStatus(R.string.xingdun_startup_connecting_call)
        logStartup(if (hasCall) "call_handoff" else "call_return")
        // Use the SDK's restored call and UI; never infer an acceptance from notification data.
        if (hasCall) TUICallKitImpl.createInstance(this).queryOfflineCall()
        val activityState = MutableStateFlow(lifecycle.currentState)
        val observer = LifecycleEventObserver { _, _ -> activityState.value = lifecycle.currentState }
        lifecycle.addObserver(observer)
        try {
            val incomingCall = combine(
                CallStore.shared.observerState.selfInfo,
                CallStore.shared.observerState.activeCall,
            ) { _, _ -> hasIncomingCall(session) }
            XingDunIncomingCallLaunchPolicy.awaitNormalStartup(
                incomingCall,
                activityState.map { it.isAtLeast(Lifecycle.State.RESUMED) },
            )
        } finally {
            lifecycle.removeObserver(observer)
        }
        logStartup("call_finished")
    }

    private fun failStartupAuthentication() {
        authenticationTicket?.let { XingDunCredentialRecoveryCoordinator.onAuthenticationFailed(it) }
        authenticationTicket = null
    }

    private suspend fun <T> startupResult(phase: String, block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            logStartup(phase)
        }
    }

    private fun logStartup(phase: String) {
        Log.i("XingDunStartup", "stage=call_startup phase=$phase elapsed_ms=${SystemClock.elapsedRealtime() - startupStartedAt} call_hint=$incomingCallLaunch")
    }

    private suspend fun loginToIM(session: XingDunStoredSession): Int =
        suspendCancellableCoroutine { continuation ->
            XingDunTenantSessionCoordinator.loginToIM(
                this,
                session.sdkAppId,
                session.timUserId,
                session.userSig,
                object : CompletionHandler {
                    override fun onSuccess() {
                        if (continuation.isActive) continuation.resume(0)
                    }

                    override fun onFailure(code: Int, desc: String) {
                        android.util.Log.w("XingDunLogin", "stage=startup_im code=$code")
                        if (continuation.isActive) {
                            continuation.resume(XingDunAuthenticationErrorPresenter.startupIMFailure(code, desc))
                        }
                    }
                },
            )
        }

    private fun routeToHome(
        conversation: Intent? = XingDunRouter.takeConversationIntent(this, requireExistingNavigation = false),
    ) {
        val main = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_TARGET_TAB, if (conversation != null || recoveringConnection) MainActivity.TAB_MESSAGES else MainActivity.TAB_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        routeOnce(main, conversation)
    }

    private fun routeToAuthentication(noticeResId: Int = 0) {
        routeOnce(
            Intent(this, XingDunLaunchActivity::class.java).apply {
                if (noticeResId != 0) putExtra(XingDunLaunchActivity.EXTRA_NOTICE_RES_ID, noticeResId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        )
    }

    private fun routeToEnterpriseAccess() {
        routeOnce(
            Intent(this, XingDunLaunchActivity::class.java).apply {
                data = intent?.data
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        )
    }

    private fun routeOnce(target: Intent, conversation: Intent? = null) {
        if (hasRouted || isFinishing || isDestroyed) return
        hasRouted = true
        timeoutJob?.cancel()
        timeoutJob = null
        waitingToRetry = false
        if (conversation == null) {
            startActivity(target)
        } else {
            startActivities(arrayOf(target, conversation))
            XingDunRouter.markMainReady()
            finish()
        }
    }

    private fun isStartupActive(): Boolean = !hasRouted && !isFinishing && !isDestroyed &&
        XingDunCredentialRecoveryCoordinator.state.value != XingDunCredentialRecoveryState.REDIRECTING

    private fun renderRecovery() {
        val phase = XingDunStartupRecoveryPolicy.phase(SystemClock.elapsedRealtime() - recoveryStartedAt)
        updateStartupStatus(when (phase) {
            XingDunStartupRecoveryPolicy.Phase.RESTORING -> R.string.xingdun_restoring_session
            XingDunStartupRecoveryPolicy.Phase.CONNECTING -> R.string.xingdun_startup_connecting_server
            XingDunStartupRecoveryPolicy.Phase.PROMPT -> R.string.xingdun_startup_recovering_session
        })
        retryButton.isEnabled = waitingToRetry
        retryButton.visibility = if (phase == XingDunStartupRecoveryPolicy.Phase.PROMPT && !incomingCallLaunch) View.VISIBLE else View.GONE
    }

    private fun updateStartupStatus(@StringRes messageResId: Int) {
        if (::startupStatusView.isInitialized) startupStatusView.setText(
            if (incomingCallLaunch) R.string.xingdun_startup_connecting_call else messageResId,
        )
    }

    private fun startupValidationIsFresh(companyCode: String): Boolean {
        val preferences = MMKV.defaultMMKV()
        return XingDunVersionGate.canReuseStartupValidation(
            required = XingDunSessionManager.updateRequired(),
            scope = validationScope(companyCode),
            savedScope = preferences.decodeString(KEY_STARTUP_VALIDATION_SCOPE),
            validatedAt = preferences.decodeLong(KEY_STARTUP_VALIDATED_AT, 0L),
            now = System.currentTimeMillis(),
        )
    }

    private fun markStartupValidationFresh(companyCode: String) {
        MMKV.defaultMMKV().apply {
            encode(KEY_STARTUP_VALIDATION_SCOPE, validationScope(companyCode))
            encode(KEY_STARTUP_VALIDATED_AT, System.currentTimeMillis())
        }
    }

    private fun clearStartupValidation() {
        MMKV.defaultMMKV().apply {
            removeValueForKey(KEY_STARTUP_VALIDATION_SCOPE)
            removeValueForKey(KEY_STARTUP_VALIDATED_AT)
        }
    }

    private fun validationScope(companyCode: String): String = buildString {
        append(companyCode.trim().lowercase())
        append('|')
        append(XingDunSessionManager.versionScope)
    }

    companion object {
        private const val IM_LOGIN_TIMEOUT_MILLIS = 30_000L
        private const val KEY_STARTUP_VALIDATION_SCOPE = "xingdun.startup.validation.scope"
        private const val KEY_STARTUP_VALIDATED_AT = "xingdun.startup.validation.validated_at"
    }
}
