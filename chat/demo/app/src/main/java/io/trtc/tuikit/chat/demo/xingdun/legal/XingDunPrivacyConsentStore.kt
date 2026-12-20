package io.trtc.tuikit.chat.demo.xingdun.legal

import io.trtc.tuikit.chat.app.BuildConfig
import java.io.File

/** Use Context.noBackupFilesDir so a fresh installation cannot restore an old consent. */
class XingDunPrivacyConsentStore(directory: File) {
    private val receipt = File(directory, "xingdun-privacy-consent")

    fun hasConsent(): Boolean = CURRENT_VERSION.isNotBlank() && runCatching { receipt.readText() == CURRENT_VERSION }.getOrDefault(false)

    fun accept() {
        check(CURRENT_VERSION.isNotBlank())
        receipt.parentFile?.mkdirs()
        receipt.writeText(CURRENT_VERSION)
        check(hasConsent()) { "Privacy consent could not be saved" }
    }

    companion object {
        // An old local text must never authorize a later public document, or vice versa.
        val CURRENT_VERSION = if (BuildConfig.LOCAL_DOCUMENT_REVISION.isEmpty()) {
            XingDunLegalDocuments.PRIVACY_POLICY_VERSION
        } else {
            "${BuildConfig.XINGDUN_APP_CODE}:${BuildConfig.LOCAL_DOCUMENT_REVISION}"
        }
    }
}
