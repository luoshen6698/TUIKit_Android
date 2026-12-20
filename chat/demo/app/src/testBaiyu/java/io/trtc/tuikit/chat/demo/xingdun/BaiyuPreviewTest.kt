package io.trtc.tuikit.chat.demo.xingdun

import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunPrivacyConsentStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BaiyuPreviewTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun previewHasNoPublishedIdentityOrRoutes() {
        assertTrue(BuildConfig.BRAND_PREVIEW)
        assertEquals("com.baiyu365.app", BuildConfig.APPLICATION_ID)
        assertTrue(listOf(BuildConfig.XINGDUN_API_BASE_URL, BuildConfig.XINGDUN_APP_CODE,
            BuildConfig.BACKUP_HOSTS, BuildConfig.CENTRAL_HOST, BuildConfig.INVITE_HOST,
            BuildConfig.INVITE_SCHEME, BuildConfig.AGREEMENT_URL, BuildConfig.PRIVACY_URL,
            BuildConfig.AGREEMENT_VERSION, BuildConfig.PRIVACY_VERSION).all { it.isEmpty() })
    }

    @Test fun noReceiptCanAuthorizeAnUnconfiguredBrand() {
        val store = XingDunPrivacyConsentStore(files.root)
        val receipt = files.newFile("xingdun-privacy-consent")
        assertFalse(store.hasConsent())
        receipt.writeText("2026.12.20")
        assertFalse(store.hasConsent())
        assertTrue(runCatching { store.accept() }.exceptionOrNull() is IllegalStateException)
        assertEquals("2026.12.20", receipt.readText())
    }
}
