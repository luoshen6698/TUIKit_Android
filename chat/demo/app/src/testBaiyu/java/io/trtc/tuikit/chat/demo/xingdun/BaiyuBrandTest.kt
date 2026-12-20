package io.trtc.tuikit.chat.demo.xingdun

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunLegalDocuments
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunPrivacyConsentStore
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunClientReleaseIdentity
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunQRCodeParser
import java.io.IOException
import java.net.URI
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BaiyuBrandTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun directoryUsesRealBrandAndPackage() {
        val identity = XingDunClientReleaseIdentity.current()
        assertEquals("baiyu", identity["app"])
        assertEquals("com.baiyu365.app", identity["client_package"])
        assertEquals("https", URI(BuildConfig.XINGDUN_API_BASE_URL).scheme)
        assertEquals(URI(BuildConfig.XINGDUN_API_BASE_URL).host, BuildConfig.CENTRAL_HOST)
        assertTrue(XingDunClientReleaseIdentity.acceptsBrand("baiyu"))
        assertFalse(XingDunClientReleaseIdentity.acceptsBrand("xuyinfang"))
        assertFalse(XingDunClientReleaseIdentity.acceptsBrand(null))
    }

    @Test fun unassignedInviteDomainStillAllowsScopedQrWithoutPublishingOtherBrandsLinks() {
        val payload = """{"version":1,"type":"xingdun_invite","code":"xc2345","company_code":"xyf01","url":"https://example.org","deep_link":"xingdun://invite"}"""
        val qr = XingDunQRCodeParser.inAppInvitation(payload, "xc2345", "xyf01")
        assertFalse(qr.contains("url") || qr.contains("deep_link"))
        assertEquals(XingDunQRCodeParser.parse(payload), XingDunQRCodeParser.parse(qr))
        assertThrows(IllegalArgumentException::class.java) { XingDunQRCodeParser.inAppInvitation(payload, "xc2345", "different") }
        assertThrows(IllegalArgumentException::class.java) { XingDunQRCodeParser.inAppInvitation(payload, "xc2346", "xyf01") }
    }

    @Test fun anotherBrandCannotForceThisPackageToUpdate() {
        val result = JsonObject().apply {
            addProperty("platform", "android")
            addProperty("app", "baiyu")
        }
        XingDunClientReleaseIdentity.verifyUpdate(result)
        result.add("latest_version", JsonObject().apply { addProperty("app_code", "xuyinfang") })
        assertThrows(IOException::class.java) { XingDunClientReleaseIdentity.verifyUpdate(result) }
        result.remove("latest_version")
        result.addProperty("app", "xingdun")
        assertThrows(IOException::class.java) { XingDunClientReleaseIdentity.verifyUpdate(result) }
    }

    @Test fun localPagesAreDistinctAndReceiptIsBoundToTheirRevision() {
        val receipt = files.newFile("xingdun-privacy-consent")
        val store = XingDunPrivacyConsentStore(files.root)
        assertFalse(store.hasConsent())
        for (privacy in listOf(false, true)) {
            val url = XingDunLegalDocuments.url(privacy)
            assertEquals(privacy, XingDunLegalDocuments.documentType(url + "#section-1"))
            assertNotEquals("www.xuyinfang365.bid", URI(url).host)
            if (BuildConfig.LOCAL_DOCUMENT_REVISION.isNotEmpty()) {
                assertEquals("appassets.androidplatform.net", URI(url).host)
                assertEquals("/" + XingDunLegalDocuments.assetPath(privacy), URI(url).path)
            }
        }
        receipt.writeText("baiyu:old")
        assertFalse(store.hasConsent())
        store.accept()
        assertTrue(XingDunPrivacyConsentStore(files.root).hasConsent())
    }
}
