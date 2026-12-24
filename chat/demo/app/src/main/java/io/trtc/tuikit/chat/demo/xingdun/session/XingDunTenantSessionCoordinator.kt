package io.trtc.tuikit.chat.demo.xingdun.session

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.uikit.components.presence.UserPresence
import io.trtc.tuikit.chat.uikit.components.presence.UserPresenceStore
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.tencent.mmkv.MMKV
import com.tencent.qcloud.tuicore.TUILogin
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.common.AppConstants
import io.trtc.tuikit.chat.demo.xingdun.call.XingDunCallSessionInitializer
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunForegroundNotificationManager
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunRedpacketStatusLoader
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunAutoDeleteRepository
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunPinnedMessageRepository
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunMessageFavoriteRepository
import io.trtc.tuikit.chat.demo.xingdun.push.XingDunPushManager
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Serializes logout/switch cleanup so no old-tenant state survives into a new enterprise. */
internal object XingDunTenantSessionCoordinator {
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val logoutScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val imLogin = XingDunIMLoginCoordinator(::currentIMLogin) { delay, timeout ->
        val task = Runnable { timeout() }
        val cancel = { mainHandler.removeCallbacks(task) }
        mainHandler.postDelayed(task, delay)
        cancel
    }
    private val completions = mutableListOf<() -> Unit>()
    private var running = false
    private var clearEnterpriseRequested = false
    private lateinit var appContext: Context

    fun initialize(context: Context) {
        appContext = context.applicationContext
        UserPresenceStore.queryFriends = { ids, done ->
            val session = XingDunSessionManager.currentSession()
            if (session == null) done(null) else logoutScope.launch(Dispatchers.IO) {
                val result = runCatching {
                    val response = XingDunSessionManager.apiClient().get<JsonObject>(session, "friend/presence",
                        mapOf("user_ids" to ids.joinToString(",")), JsonObject::class.java)
                    response.getAsJsonArray("statuses").mapNotNull { entry ->
                        val row = entry.asJsonObject
                        val value = when (row.get("status")?.asString) {
                            "online" -> UserPresence.ONLINE
                            "offline" -> UserPresence.OFFLINE
                            else -> return@mapNotNull null
                        }
                        row.get("user_id")?.asString?.let { it to value }
                    }
                }
                done(result.getOrNull())
            }
        }
        UserPresenceStore.configureAccountScope {
            val session = XingDunSessionManager.currentSession()
            "${session?.companyCode.orEmpty()}:${XingDunSessionManager.currentAuthenticationGeneration()}"
        }
    }

    fun isLeaving(): Boolean = synchronized(lock) { running }

    private fun currentIMLogin(): XingDunIMLoginCoordinator.Login? {
        val (stamp, session) = readConsistentSessionSnapshot(
            XingDunSessionManager::currentMessageReadStamp, XingDunSessionManager::currentSession,
        ) ?: return null
        val tenant = XingDunTenantBoundary.identity(session) ?: return null
        return XingDunIMLoginCoordinator.Login(session.sdkAppId, session.timUserId, session.userSig,
            tenant.key, stamp.authenticationGeneration, session.outboxGeneration)
    }

    fun loginToIM(
        context: Context,
        sdkAppId: Int,
        userId: String,
        userSig: String,
        callback: CompletionHandler,
    ) {
        val generation = XingDunSessionManager.currentMessageReadStamp()?.authenticationGeneration
        logoutScope.launch {
            val ticket = imLogin.begin(sdkAppId, userId, userSig, generation) { error ->
                if (error == null) callback.onSuccess()
                else callback.onFailure(error.code, error.description.ifBlank {
                    appContext.getString(R.string.xingdun_im_connection_failed)
                })
            } ?: return@launch
            try {
                val previousAppId = LoginStore.shared.sdkAppID
                // AtomicX logout keeps the native IM SDK initialized for the previous application.
                if (previousAppId > 0 && previousAppId != sdkAppId) TUILogin.unInit()
                LoginStore.shared.login(context, sdkAppId, userId, userSig, object : CompletionHandler {
                    override fun onSuccess() {
                        logoutScope.launch { imLogin.finish(ticket, null) }
                    }

                    override fun onFailure(code: Int, desc: String) {
                        logoutScope.launch { imLogin.finish(ticket, XingDunIMLoginCoordinator.Failure(code, desc)) }
                    }
                })
            } catch (_: RuntimeException) {
                imLogin.finish(ticket, XingDunIMLoginCoordinator.Failure())
            }
        }
    }

    fun afterCleanup(action: () -> Unit) {
        synchronized(lock) {
            if (running) {
                completions += action
                return
            }
        }
        action()
    }

    fun endInvalidSession() {
        leaveTenant(clearEnterprise = false, onComplete = {}, invalidated = true)
    }

    fun logout(onComplete: () -> Unit = {}) {
        leaveTenant(clearEnterprise = false, onComplete)
    }

    fun switchEnterprise(onComplete: () -> Unit = {}) {
        leaveTenant(clearEnterprise = true, onComplete)
    }

    private fun leaveTenant(clearEnterprise: Boolean, onComplete: () -> Unit, invalidated: Boolean = false) {
        XingDunCredentialRecoveryCoordinator.onSessionLeaving()
        val shouldStart = synchronized(lock) {
            completions += onComplete
            clearEnterpriseRequested = clearEnterpriseRequested || clearEnterprise
            if (running) false else {
                running = true
                true
            }
        }
        if (!shouldStart) return
        logoutScope.launch { imLogin.cancel() }
        io.trtc.tuikit.chat.uikit.components.presence.UserPresenceStore.reset()
        io.trtc.tuikit.chat.uikit.pages.ChatPageView.resetTransientState()

        // Remove actionable call alerts as soon as this identity starts leaving, before network cleanup.
        XingDunCallSessionInitializer.reset()

        val departingSession = XingDunSessionManager.currentSession()
        suspend fun revokeDepartingSession() {
            try {
                if (departingSession != null) withTimeout(5_000) {
                    XingDunSessionManager.apiClient().revokeSession(departingSession)
                }
            } catch (_: Exception) { /* Offline logout still clears the local session. */ }
        }
        logoutScope.launch {
            // The old SID's server response must not delay the login screen.
            if (invalidated) launch { revokeDepartingSession() } else revokeDepartingSession()
            // Push captures the departing session before returning.
            XingDunPushManager.unregisterDevice {
                LoginStore.shared.logout(object : CompletionHandler {
                    override fun onSuccess() = finishCleanup()
                    override fun onFailure(code: Int, desc: String) = finishCleanup()
                })
            }
            if (invalidated) XingDunSessionManager.clear()
        }
    }

    private fun finishCleanup() {
        mainHandler.post {
            val clearEnterprise: Boolean
            val callbacks: List<() -> Unit>
            synchronized(lock) {
                clearEnterprise = clearEnterpriseRequested
                callbacks = completions.toList()
                completions.clear()
                clearEnterpriseRequested = false
                running = false
            }

            XingDunRouter.clearPendingRoute()
            XingDunRedpacketStatusLoader.clearTenantCache()
            XingDunAutoDeleteRepository.clearTenantCache()
            XingDunPinnedMessageRepository.clearTenantCache()
            XingDunMessageFavoriteRepository.clearTenantCache()
            XingDunForegroundNotificationManager.resetTenantState()
            XingDunCallSessionInitializer.reset()
            MMKV.defaultMMKV().encode(AppConstants.KEY_LOGIN_USER, "")
            if (clearEnterprise) {
                XingDunSessionManager.clearEnterpriseSelection()
            } else {
                XingDunSessionManager.clear()
            }
            XingDunPushManager.onSessionCleared()
            XingDunCredentialRecoveryCoordinator.onSessionCleared()
            callbacks.forEach { it() }
        }
    }
}
