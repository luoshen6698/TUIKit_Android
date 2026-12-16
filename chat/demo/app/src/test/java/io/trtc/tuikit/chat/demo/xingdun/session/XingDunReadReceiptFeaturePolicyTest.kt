package io.trtc.tuikit.chat.demo.xingdun.session

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunFeatures
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunReadReceiptFeaturePolicyTest {
    @Test
    fun groupReceiptViewerRequiresMembershipAndCurrentPermission() {
        for (role in listOf("owner", "administrator", "member")) {
            assertTrue(XingDunReadReceiptFeaturePolicy.canView(role, 1))
            assertFalse(XingDunReadReceiptFeaturePolicy.canView(role, 3))
            assertFalse(XingDunReadReceiptFeaturePolicy.canView(role, null))
        }
        assertTrue(XingDunReadReceiptFeaturePolicy.canView("owner", 2))
        assertTrue(XingDunReadReceiptFeaturePolicy.canView("administrator", 2))
        assertFalse(XingDunReadReceiptFeaturePolicy.canView("member", 2))
        assertFalse(XingDunReadReceiptFeaturePolicy.canView(null, 1))
    }

    @Test
    fun `enterprise feature overrides a stale disabled preference`() {
        val configuration = XingDunBootstrapConfiguration(
            features = XingDunFeatures(readReceipt = true)
        )

        assertTrue(XingDunReadReceiptFeaturePolicy.resolve(configuration, persistedFallback = false))
    }

    @Test
    fun `enterprise feature overrides a stale enabled preference`() {
        val configuration = XingDunBootstrapConfiguration(
            features = XingDunFeatures(readReceipt = false)
        )

        assertFalse(XingDunReadReceiptFeaturePolicy.resolve(configuration, persistedFallback = true))
    }

    @Test
    fun `cold start without an enterprise keeps the persisted fallback`() {
        assertTrue(XingDunReadReceiptFeaturePolicy.resolve(configuration = null, persistedFallback = true))
        assertFalse(XingDunReadReceiptFeaturePolicy.resolve(configuration = null, persistedFallback = false))
    }
}
