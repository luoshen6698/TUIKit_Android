package io.trtc.tuikit.chat.demo.xingdun.legal

import io.trtc.tuikit.chat.app.BuildConfig
/** Android uses its own public Chinese documents, independently of tenant and iOS URLs. */
object XingDunLegalDocuments {
    const val USER_AGREEMENT_VERSION = BuildConfig.AGREEMENT_VERSION
    const val PRIVACY_POLICY_VERSION = BuildConfig.PRIVACY_VERSION
    const val PRIVACY_FILE = "xingdun-privacy-policy-android.html"
    const val AGREEMENT_FILE = "xingdun-user-agreement-android.html"

    fun fileName(privacy: Boolean) = if (privacy) PRIVACY_FILE else AGREEMENT_FILE
    fun url(privacy: Boolean) = if (privacy) BuildConfig.PRIVACY_URL else BuildConfig.AGREEMENT_URL
    fun assetPath(privacy: Boolean) = "legal/" + fileName(privacy)

    fun documentType(value: String): Boolean? = if (BuildConfig.BRAND_PREVIEW) null else when (value.substringBefore('#')) {
        url(true) -> true
        url(false) -> false
        else -> null
    }
}
