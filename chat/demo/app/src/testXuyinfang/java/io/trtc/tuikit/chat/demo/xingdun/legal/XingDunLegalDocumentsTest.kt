package io.trtc.tuikit.chat.demo.xingdun.legal

import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Test

class XingDunLegalDocumentsTest {
    @Test
    fun androidEntryPointsUseSeparateChineseWebsiteDocuments() {
        assertEquals("https://www.xuyinfang365.bid/xingdun-privacy-policy-android.html", XingDunLegalDocuments.url(true))
        assertEquals("https://www.xuyinfang365.bid/xingdun-user-agreement-android.html", XingDunLegalDocuments.url(false))
        assertEquals("2026.10.01", XingDunSessionManager.USER_AGREEMENT_VERSION)
        assertEquals("2026.12.20", XingDunSessionManager.PRIVACY_VERSION)
        assertEquals(XingDunLegalDocuments.USER_AGREEMENT_VERSION, XingDunSessionManager.USER_AGREEMENT_VERSION)
        assertEquals(XingDunLegalDocuments.PRIVACY_POLICY_VERSION, XingDunSessionManager.PRIVACY_VERSION)
        assertEquals(XingDunLegalDocuments.PRIVACY_POLICY_VERSION, XingDunPrivacyConsentStore.CURRENT_VERSION)
    }

    @Test
    fun completeAndroidDocumentsArePackagedForReadingBeforeNetworkAccess() {
        for (privacy in listOf(false, true)) {
            val html = File("../../../brands/xuyinfang/" + XingDunLegalDocuments.assetPath(privacy)).readText()
            val title = if (privacy) "叙音坊隐私政策" else "叙音坊用户协议"
            assertTrue(html.contains("<h1>$title</h1>"))
            assertTrue(html.contains("鹰潭得时利商贸有限公司"))
            assertTrue(html.contains("id=\"section-${if (privacy) 9 else 10}\""))
            assertTrue(!Regex("<(script|link|img)\\b", RegexOption.IGNORE_CASE).containsMatchIn(html))
            if (privacy) assertTrue(html.contains(XingDunLegalDocuments.PRIVACY_POLICY_VERSION.replace('.', '-')))
        }
    }

    @Test
    fun privacyPolicyCoversTheInstallationIdChatAlbumAndBundledPushProviders() {
        val html = File("../../../brands/xuyinfang/" + XingDunLegalDocuments.assetPath(true)).readText()
        for (term in listOf(
            "随机安装标识", "会话去重", "离线推送登记", "解除推送绑定",
            "聊天内置相册", "Android 12", "Android 13", "Android 14", "部分照片和视频",
            "Android 9", "MediaStore", "加速度传感器列表", "TIMPush", "华为推送 SDK", "华为软件技术有限公司",
            "sdk-data-security-0000001050042177", "小米推送", "OPPO 推送", "vivo 推送", "荣耀推送"
        )) assertTrue("Missing disclosure for $term", html.contains(term))
    }

    @Test
    fun consentAndPhotoPermissionsExplainTheActualAccessInBothLanguages() {
        for ((locale, terms) in mapOf(
            "values-zh" to listOf("随机安装标识", "华为推送", "加速度传感器列表", "聊天内置相册", "部分"),
            "values" to listOf("random installation ID", "Huawei Push", "accelerometer list", "chat gallery", "selected")
        )) {
            val dir = File("src/main/res/$locale")
            val summary = dir.resolve("travel_auth_strings.xml").readText().substringAfter("name=\"ta_first_privacy_body\">").substringBefore("</string>")
            val usage = dir.resolve("strings.xml").readText().substringAfter("name=\"xingdun_permission_photos_usage\">").substringBefore("</string>")
            for (term in terms) assertTrue("Missing $locale consent disclosure for $term", summary.contains(term))
            for (term in listOf("Android 12", "Android 13", "Android 14", "Android 9", terms.last())) {
                assertTrue("Missing $locale gallery disclosure for $term", usage.contains(term))
            }
        }
    }

    @Test
    fun documentLinksAndTableOfContentsStayInsideTheReader() {
        assertEquals(true, XingDunLegalDocuments.documentType(XingDunLegalDocuments.url(true)))
        assertEquals(false, XingDunLegalDocuments.documentType(XingDunLegalDocuments.url(false)))
        assertEquals(true, XingDunLegalDocuments.documentType(XingDunLegalDocuments.url(true) + "#section-5"))
        assertEquals(false, XingDunLegalDocuments.documentType(XingDunLegalDocuments.url(false) + "#section-12"))
    }

    @Test
    fun iosAndUntrustedDestinationsCannotReplaceAndroidDocuments() {
        for (value in listOf(
            "https://www.xuyinfang365.bid/xingdun-privacy-policy-en.html",
            "http://www.xuyinfang365.bid/xingdun-privacy-policy-android.html",
            "https://www.xuyinfang365.bid.evil.test/xingdun-privacy-policy-android.html",
            "https://www.xuyinfang365.bid@evil.test/xingdun-privacy-policy-android.html",
            XingDunLegalDocuments.url(true) + "?redirect=https://evil.test",
            "file:///android_asset/legal/xingdun-privacy-policy-android.html",
            "javascript:alert(1)"
        )) assertNull(value, XingDunLegalDocuments.documentType(value))
    }
}
