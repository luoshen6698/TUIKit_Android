package io.trtc.tuikit.chat.demo.xingdun.session

import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunCompany
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunStoredSession
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunXyf01Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import kotlinx.coroutines.CancellationException
import org.junit.Test

class XingDunForegroundRefreshTest {
    private val route = XingDunXyf01Routes.PRIMARY
    private val enterprise = XingDunBootstrapConfiguration(
        configured = true, appCode = "xuyinfang", imProvider = "tencent",
        companyCode = "xyf01", sdkAppId = 20046728, apiBaseUrl = route,
        company = XingDunCompany(id = 6, code = "xyf01", name = "Fixture", apiBaseUrl = route)
    )
    private val session = XingDunStoredSession(
        accessToken = "fixture", tokenType = "Bearer", accessExpiresAtMillis = 1000,
        companyCode = "xyf01", companyId = 6, companyName = "Fixture",
        apiBaseUrl = route, sdkAppId = 20046728, timUserId = "fixture", nickname = "Fixture",
        userSig = "fixture", userSigExpiresAtMillis = 1000
    )

    @Test fun pickerReturnLeavesAnIdenticalPilotBindingReadable() {
        val gate = XingDunAuthenticationCommitGate()
        val storage = XingDunSessionStorageRevision.forStore("picker-return")
        val previous = storage.current()
        var writes = 0
        val owner = gate.currentGeneration()
        gate.commitLocalState(owner) {
            val unchanged = XingDunSessionManager.unchangedPilotRefresh(enterprise, enterprise.copy()) {
                assertEquals(owner, gate.currentReadGeneration())
                session
            }
            if (!unchanged) gate.updateContext({ true }) { storage.write { writes++ } }
        }
        val pilot = BuildConfig.XINGDUN_APP_CODE == "xuyinfang"
        assertEquals(if (pilot) 0 else 1, writes)
        assertEquals(pilot, previous == storage.current())
    }

    @Test fun lateForegroundReplyCannotCommitAfterLogoutOrAnotherLogin() {
        val gate = XingDunAuthenticationCommitGate()
        val owner = gate.currentGeneration()
        gate.invalidateAndRun { }
        assertThrows(CancellationException::class.java) {
            gate.commitLocalState(owner) { error("late result after logout") }
        }
        val signedOut = gate.currentGeneration()
        gate.begin()
        assertThrows(CancellationException::class.java) {
            gate.commitLocalState(signedOut) { error("late result after login") }
        }
    }

    @Test fun changedPolicyRoutesOrNonPilotEnterpriseNeverSkipRefresh() {
        val other = enterprise.copy(companyCode = "other", company = enterprise.company!!.copy(code = "other"))
        for ((before, after) in listOf(
            other to other,
            enterprise to enterprise.copy(backupDomains = listOf("https://api-xyf01-1.jzxkgp.com")),
            enterprise to enterprise.copy(features = enterprise.features.copy(readReceipt = true)),
            enterprise to enterprise.copy(showCompanyCode = true)
        )) {
            assertFalse(XingDunSessionManager.unchangedPilotRefresh(before, after) { error("unexpected read") })
        }
    }

    @Test fun sessionStillNeedsAnExactBindingAndAllCurrentFields() {
        for (existing in listOf(null, session.copy(companyId = 7), session.copy(sdkAppId = 1),
            session.copy(companyName = "old"), session.copy(tenantSchemaVersion = 1),
            session.copy(apiBaseUrl = "https://other.example.com"),
            session.copy(features = session.features.copy(readReceipt = true)),
            session.copy(privacy = session.privacy.copy(privacyUrl = "https://other.example.com")),
            session.copy(push = session.push.copy(businessIdProd = "other"))
        )) assertFalse(XingDunSessionManager.unchangedPilotRefresh(enterprise, enterprise) { existing })
    }
}
