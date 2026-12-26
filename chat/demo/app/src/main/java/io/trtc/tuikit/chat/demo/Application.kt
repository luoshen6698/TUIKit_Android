package io.trtc.tuikit.chat.demo

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.tencent.mmkv.MMKV
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunPrivacyConsentStore
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunDeferredSdkInitializers
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionRegistry
import io.trtc.tuikit.chat.uikit.components.chatsetting.config.ChatSettingActionConfig
import io.trtc.tuikit.chat.uikit.components.chatsetting.config.ChatSettingCustomAction
import io.trtc.tuikit.chat.uikit.components.chatsetting.config.ChatSettingScene
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.common.AppConstants
import io.trtc.tuikit.chat.demo.xingdun.launch.XingDunEnterpriseAccessActivity
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunCustomMessagePresentation
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunConversationPreviewResolver
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunForegroundNotificationManager
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunFeatureActivity
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunLocalMessageMarkRepository
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAvatarGlideLoader
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBusinessActionHandler
import io.trtc.tuikit.chat.demo.xingdun.push.XingDunPushManager
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunRouter
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunCredentialRecoveryCoordinator
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunReadReceiptFeatureSynchronizer
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunTenantSessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import io.trtc.tuikit.chat.uikit.components.messagelist.config.MessageLocalMarkConfig

import java.io.InputStream

class Application : Application() {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var enterpriseRefreshJob: Job? = null
    private var startedActivityCount = 0
    private var hasObservedFirstForeground = false

    var servicesInitialized = false
        private set

    override fun onCreate() {
        super.onCreate()
        if (XingDunPrivacyConsentStore(noBackupFilesDir).hasConsent()) {
            initializeAfterPrivacyConsent()
        }
    }

    fun initializeAfterPrivacyConsent(): Boolean {
        if (servicesInitialized) return true
        return try {
            check(XingDunPrivacyConsentStore(noBackupFilesDir).hasConsent())
            initializeServices()
            servicesInitialized = true
            Log.i("XingDunConsent", "stage=services outcome=ready")
            true
        } catch (error: Exception) {
            Log.e("XingDunConsent", "stage=services outcome=failed error=${error.javaClass.simpleName}")
            false
        }
    }

    private fun initializeServices() {
        Glide.get(this).registry.replace(GlideUrl::class.java, InputStream::class.java, XingDunAvatarGlideLoader.Factory)
        MMKV.initialize(this)
        XingDunDeferredSdkInitializers.initialize(this)
        com.tencent.qcloud.tuikit.tuicallkit.manager.bridge.Initializer().init(this)
        XingDunSessionManager.initialize(this)
        XingDunTenantSessionCoordinator.initialize(this)
        XingDunCredentialRecoveryCoordinator.initialize(this)
        XingDunRouter.initialize(this)
        XingDunPushManager.initialize(this)
        XingDunCustomMessagePresentation.registerGlobalSummaries()
        XingDunConversationPreviewResolver.register()
        XingDunForegroundNotificationManager.initialize(this)
        MessageLocalMarkConfig.provider = XingDunLocalMessageMarkRepository::isMarked
        BusinessActionRegistry.handler = XingDunBusinessActionHandler(this)
        ChatSettingActionConfig.setCustomActionProvider { actionContext ->
            val groupID = actionContext.groupID
            if (actionContext.scene == ChatSettingScene.GROUP && !groupID.isNullOrBlank()) {
                listOf(
                    ChatSettingCustomAction(
                        title = actionContext.context.getString(R.string.xingdun_report_group),
                        onClick = { context ->
                            XingDunFeatureActivity.startReport(
                                context = context,
                                targetType = "team",
                                targetID = groupID,
                                displayName = actionContext.displayName ?: groupID,
                                displayID = actionContext.displayID ?: groupID
                            )
                        }
                    )
                )
            } else {
                emptyList()
            }
        }

        applyLanguageFromSettings()

        XingDunReadReceiptFeatureSynchronizer.apply(XingDunSessionManager.currentEnterprise())

        registerEnterpriseForegroundRefresh()
    }

    private fun applyLanguageFromSettings() {
        val languageTag = MMKV.defaultMMKV().decodeString(AppConstants.KEY_APP_LANGUAGE, "").orEmpty()
        val targetLocales = if (languageTag.isBlank()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(languageTag)
        }
        if (AppCompatDelegate.getApplicationLocales() != targetLocales) {
            AppCompatDelegate.setApplicationLocales(targetLocales)
        }
    }

    private fun registerEnterpriseForegroundRefresh() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                val enteringForeground = startedActivityCount == 0
                startedActivityCount += 1
                if (!enteringForeground) return
                XingDunCredentialRecoveryCoordinator.onAppForeground()
                if (!hasObservedFirstForeground) {
                    hasObservedFirstForeground = true
                    return
                }
                refreshEnterpriseAfterForeground()
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                if (startedActivityCount == 0) {
                    XingDunCredentialRecoveryCoordinator.onAppBackground()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private var refreshingCompany: String? = null
    private var lastForegroundRefresh: Pair<String, Long>? = null

    private fun refreshEnterpriseAfterForeground() {
        val enterprise = XingDunSessionManager.currentEnterprise() ?: return
        val company = enterprise.companyCode
        val now = android.os.SystemClock.elapsedRealtime()
        if (enterpriseRefreshJob?.isActive == true && refreshingCompany == company) return
        if (lastForegroundRefresh?.let { it.first == company && now - it.second in 0L until 60_000L } == true) return
        refreshingCompany = company
        enterpriseRefreshJob = applicationScope.launch {
            runCatching { XingDunSessionManager.refreshSelectedEnterprise(fromForeground = true) }
                .onSuccess { if (it?.companyCode == company) lastForegroundRefresh = company to now }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    if (company == XingDunSessionManager.currentEnterprise()?.companyCode && !XingDunSessionManager.shouldRetainCachedEnterprise(error)) {
                        redirectToEnterpriseSelection()
                    }
                }
        }
    }

    private fun redirectToEnterpriseSelection() {
        XingDunTenantSessionCoordinator.switchEnterprise(::openEnterpriseSelection)
    }

    private fun openEnterpriseSelection() {
        startActivity(Intent(this, XingDunEnterpriseAccessActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        })
    }

}
