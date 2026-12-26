package io.trtc.tuikit.chat.demo.xingdun.launch

import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunChatRoutes
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunCompany
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunXyf01Routes
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionStorageRevision
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class XingDunStartupRecoveryPolicyTest {
    private val pilot = XingDunBootstrapConfiguration(
        configured = true, companyCode = "xyf01", sdkAppId = 20046728, imProvider = "tencent",
        appCode = "xuyinfang", apiBaseUrl = XingDunXyf01Routes.PRIMARY,
        company = XingDunCompany(id = 6, code = "xyf01", apiBaseUrl = XingDunXyf01Routes.PRIMARY),
    )

    @Test fun pilotWaitsForDirectoryWritesBeforeTakingTheOneShotRefreshSnapshot() = runBlocking {
        val enabled = BuildConfig.XINGDUN_APP_CODE == "xuyinfang"
        val storage = XingDunSessionStorageRevision.forStore("startup-pilot-test")
        val directory = CompletableDeferred<Result<XingDunBootstrapConfiguration?>>()
        val snapshot = async(start = CoroutineStart.UNDISPATCHED) {
            XingDunStartupRecoveryPolicy.awaitPilotDirectory(pilot, { false }, false, directory)
            requireNotNull(storage.current())
        }
        assertEquals(!enabled, snapshot.isCompleted)
        storage.write { } // Same enterprise and bound session are persisted before the result.
        storage.write { }
        directory.complete(Result.success(pilot))
        val revision = snapshot.await()
        if (enabled) {
            val scope = XingDunChatRoutes.Scope(XingDunXyf01Routes.PRIMARY.toHttpUrl(),
                pilot.companyCode, pilot.sdkAppId, "synthetic", revision)
            val sent = mutableListOf<String>()
            XingDunChatRoutes().once(scope, { revision == storage.current() }, { "t-xyf01.jzxkgp.com" }) {
                sent.add(it)
            }
            assertEquals(listOf("t-xyf01.jzxkgp.com"), sent)
        }
        assertEquals(enabled, revision == storage.current())
    }

    @Test fun callsWakeupsAndUnverifiedEnterprisesDoNotWaitForTheDirectory() = runBlocking {
        fun bypass(enterprise: XingDunBootstrapConfiguration, call: Boolean = false, wakeup: Boolean = false) {
            val pending = CompletableDeferred<Result<XingDunBootstrapConfiguration?>>()
            val decision = async(start = CoroutineStart.UNDISPATCHED) {
                XingDunStartupRecoveryPolicy.awaitPilotDirectory(enterprise, { call }, wakeup, pending)
            }
            assertTrue(decision.isCompleted)
            pending.cancel()
        }
        bypass(pilot, call = true)
        bypass(pilot, wakeup = true)
        bypass(pilot.copy(companyCode = "other"))
        bypass(pilot.copy(sdkAppId = 123))
        bypass(pilot.copy(appCode = "baiyu"))
        bypass(pilot.copy(company = pilot.company?.copy(id = 7)))
    }

    @Test fun completedDirectoryFailureIsPreservedForTheExistingStartupPolicy() = runBlocking {
        val error = IOException("offline")
        val directory = CompletableDeferred(Result.failure<XingDunBootstrapConfiguration?>(error))
        assertEquals(BuildConfig.XINGDUN_APP_CODE == "xuyinfang",
            XingDunStartupRecoveryPolicy.awaitPilotDirectory(pilot, { false }, false, directory))
        assertSame(error, directory.await().exceptionOrNull())
    }

    @Test fun promptWaitsForTheFullRecoveryWindow() {
        with(XingDunStartupRecoveryPolicy) {
            assertEquals(XingDunStartupRecoveryPolicy.Phase.RESTORING, phase(9_999))
            assertEquals(XingDunStartupRecoveryPolicy.Phase.CONNECTING, phase(10_000))
            assertEquals(XingDunStartupRecoveryPolicy.Phase.CONNECTING, phase(19_999))
            assertEquals(XingDunStartupRecoveryPolicy.Phase.PROMPT, phase(20_000))
            assertEquals(XingDunStartupRecoveryPolicy.Phase.PROMPT, phase(45_000))
        }
    }

    @Test fun firstTransientFailureRetriesPromptly() {
        assertEquals(2_000L, XingDunStartupRecoveryPolicy.retryDelayMillis(0))
    }

    @Test fun repeatedFailuresBackOffWithoutASignInDeadline() {
        assertEquals(5_000L, XingDunStartupRecoveryPolicy.retryDelayMillis(1))
        assertEquals(10_000L, XingDunStartupRecoveryPolicy.retryDelayMillis(2))
        assertEquals(30_000L, XingDunStartupRecoveryPolicy.retryDelayMillis(3))
        assertEquals(30_000L, XingDunStartupRecoveryPolicy.retryDelayMillis(Int.MAX_VALUE))
    }
}
