package io.trtc.tuikit.chat.demo.xingdun.launch

import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.demo.xingdun.launch.XingDunUpdateGuard.Status
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunCompany
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunXyf01Routes
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class XingDunUpdateGuardTest {
    private val pilot = XingDunBootstrapConfiguration(
        configured = true, companyCode = "xyf01", sdkAppId = 20046728, imProvider = "tencent",
        appCode = "xuyinfang", apiBaseUrl = XingDunXyf01Routes.PRIMARY,
        company = XingDunCompany(id = 6, code = "xyf01", apiBaseUrl = XingDunXyf01Routes.PRIMARY),
    )

    @Test fun onlyThePilotPackageAndEnterpriseUseTheGuard() {
        for (flavor in listOf("xuyinfang", "baiyu")) {
            assertFalse(XingDunUpdateGuard.applies(flavor) { error("Do not load another brand") })
        }
        assertEquals(BuildConfig.FLAVOR == "xuyinfangim", XingDunUpdateGuard.applies(BuildConfig.FLAVOR) { pilot })
        for (other in listOf(null, pilot.copy(companyCode = "other"), pilot.copy(configured = false),
            pilot.copy(sdkAppId = 1), pilot.copy(company = null))) {
            assertFalse(XingDunUpdateGuard.applies("xuyinfangim") { other })
        }
    }

    @Test fun aMissingQueueIsNotASuccessfulCheckForALoggedInAccount() {
        assertEquals(Status.CLEAR, XingDunUpdateGuard.status(null) { false })
        assertEquals(Status.UNKNOWN, XingDunUpdateGuard.status(null) { true })
        assertEquals(Status.UNKNOWN, XingDunUpdateGuard.status(null) { error("unavailable") })
    }

    @Test fun eachCheckReadsTheLiveQueueAndDoesNotAttemptASend() = runBlocking {
        val queue = IMSendQueue(this, { error("Should not connect") }, { error("Should not recover") })
        try {
            assertEquals(Status.CLEAR, XingDunUpdateGuard.status(queue) { true })
            queue.submit("group_test", object : io.trtc.tuikit.atomicxcore.api.CompletionHandler {
                override fun onSuccess() = Unit
                override fun onFailure(code: Int, desc: String) = Unit
            }) { error("Should not send") }
            repeat(3) { assertEquals(Status.BUSY, XingDunUpdateGuard.status(queue) { true }) }
        } finally {
            queue.close()
        }
        assertEquals(Status.UNKNOWN, XingDunUpdateGuard.status(queue) { true })
    }
}
