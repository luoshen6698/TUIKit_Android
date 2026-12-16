package io.trtc.tuikit.chat.demo.xingdun.session

import com.tencent.mmkv.MMKV
import io.trtc.tuikit.chat.demo.common.AppConstants
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.uikit.components.config.AppBuilderConfig

internal object XingDunReadReceiptFeaturePolicy {
    fun canView(role: String?, mode: Int?): Boolean = when (mode) {
            1 -> role in listOf("owner", "administrator", "member")
            2 -> role == "owner" || role == "administrator"
            else -> false
        }

    fun resolve(
        configuration: XingDunBootstrapConfiguration?,
        persistedFallback: Boolean
    ): Boolean = configuration?.features?.readReceipt ?: persistedFallback
}

internal object XingDunReadReceiptFeatureSynchronizer {
    private val viewers = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun updateGroupViewer(conversationID: String, scope: String?, role: String?, mode: Int?) {
        if (scope == null || scope != XingDunSessionManager.currentUiSession()?.scopeKey) return
        val allowed = XingDunReadReceiptFeaturePolicy.canView(role, mode)
        if (allowed) viewers[conversationID] = scope else viewers.remove(conversationID, scope)
    }

    fun apply(configuration: XingDunBootstrapConfiguration?) {
        val preferences = MMKV.defaultMMKV()
        val enabled = XingDunReadReceiptFeaturePolicy.resolve(
            configuration = configuration,
            persistedFallback = preferences.decodeBool(AppConstants.KEY_ENABLE_READ_RECEIPT, false)
        )
        AppBuilderConfig.enableReadReceipt = true
        AppBuilderConfig.canViewGroupReadReceipts = { id ->
            val current = XingDunSessionManager.currentUiSession()
            enabled && current != null && current.features.readReceipt == true && viewers[id] == current.scopeKey
        }
        preferences.encode(AppConstants.KEY_ENABLE_READ_RECEIPT, enabled)
    }

    fun reset() {
        viewers.clear()
        AppBuilderConfig.enableReadReceipt = false
        MMKV.defaultMMKV().encode(AppConstants.KEY_ENABLE_READ_RECEIPT, false)
    }
}
