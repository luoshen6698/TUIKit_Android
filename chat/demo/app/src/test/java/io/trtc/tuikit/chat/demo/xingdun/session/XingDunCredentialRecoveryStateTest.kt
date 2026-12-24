package io.trtc.tuikit.chat.demo.xingdun.session

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import kotlinx.coroutines.runBlocking
import org.junit.Test

class XingDunCredentialRecoveryStateTest {

    @Test
    fun disconnectedTransportRetriesAutomaticallyUntilRecovered() = runBlocking {
        val delays = mutableListOf<Long>()
        var attempts = 0
        retryDisconnectedTransport(
            disconnected = { attempts < 5 },
            attempt = { attempts++ },
            wait = { delays.add(it) },
        )
        assertEquals(listOf(2_000L, 5_000L, 10_000L, 30_000L, 30_000L), delays)
    }

    @Test
    fun restoredOrDepartedSessionSkipsPendingTransportRetry() = runBlocking {
        var disconnected = true
        retryDisconnectedTransport(
            disconnected = { disconnected },
            attempt = { throw AssertionError("Session no longer needs recovery") },
            wait = { disconnected = false },
        )
    }

    @Test
    fun duplicateRefreshIsIgnoredUntilCurrentRefreshCompletes() {
        val gate = XingDunCredentialRecoveryGate()

        val ticket = gate.tryBeginRefresh()!!
        assertNull(gate.tryBeginRefresh())
        assertEquals(XingDunCredentialRecoveryState.REFRESHING, gate.current())

        assertTrue(gate.completeRefresh(ticket))
        assertNotNull(gate.tryBeginRefresh())
    }

    @Test
    fun redirectWinsOverRefreshAndOnlyRunsOnce() {
        val gate = XingDunCredentialRecoveryGate()

        val ticket = gate.tryBeginRefresh()!!
        assertTrue(gate.tryBeginRedirect())
        assertFalse(gate.tryBeginRedirect())
        assertFalse(gate.completeRefresh(ticket))
        assertEquals(XingDunCredentialRecoveryState.REDIRECTING, gate.current())
    }

    @Test
    fun authenticationResetsRedirectState() {
        val gate = XingDunCredentialRecoveryGate()
        gate.tryBeginRedirect()

        gate.markAuthenticated()

        assertEquals(XingDunCredentialRecoveryState.NORMAL, gate.current())
        assertNotNull(gate.tryBeginRefresh())
    }

    @Test
    fun oldRefreshCannotCompleteOrRedirectAfterNewAuthentication() {
        val gate = XingDunCredentialRecoveryGate()
        val oldTicket = gate.tryBeginRefresh()!!
        gate.markAuthenticated()
        val newTicket = gate.tryBeginRefresh()!!
        assertFalse(gate.completeRefresh(oldTicket))
        assertFalse(gate.tryBeginRedirect(oldTicket))
        assertEquals(XingDunCredentialRecoveryState.REFRESHING, gate.current())
        assertTrue(gate.completeRefresh(newTicket))
    }

    @Test fun interactiveLoginSupersedesRefreshBeforeItFinishes() {
        val gate = XingDunCredentialRecoveryGate()
        val oldTicket = gate.tryBeginRefresh()!!
        gate.markAuthenticating()
        assertFalse(gate.completeRefresh(oldTicket))
        assertFalse(gate.tryBeginRedirect(oldTicket))
        assertNull(gate.tryBeginRefresh())
        gate.markAuthenticated()
        assertNotNull(gate.tryBeginRefresh())
    }

    @Test
    fun staleAuthenticationFailureCannotResetANewerAuthentication() {
        val gate = XingDunCredentialRecoveryGate()
        val previousTicket = gate.markAuthenticating()
        val currentTicket = gate.markAuthenticating()

        assertFalse(gate.ownsAuthentication(previousTicket))
        assertTrue(gate.ownsAuthentication(currentTicket))
        assertFalse(gate.completeAuthenticationFailure(previousTicket))
        assertEquals(XingDunCredentialRecoveryState.AUTHENTICATING, gate.current())
        assertTrue(gate.ownsAuthentication(currentTicket))
        assertTrue(gate.completeAuthenticationFailure(currentTicket))
        assertEquals(XingDunCredentialRecoveryState.NORMAL, gate.current())
        assertNotNull(gate.tryBeginRefresh())
    }

    @Test
    fun authenticationSuccessInvalidatesItsLateFailure() {
        val gate = XingDunCredentialRecoveryGate()
        val ticket = gate.markAuthenticating()
        gate.markAuthenticated()

        assertFalse(gate.ownsAuthentication(ticket))
        assertFalse(gate.completeAuthenticationFailure(ticket))
        assertEquals(XingDunCredentialRecoveryState.NORMAL, gate.current())
    }

    @Test
    fun legacyAuthenticationFailureOnlyResetsAnAuthenticatingState() {
        val gate = XingDunCredentialRecoveryGate()
        assertFalse(gate.completeAuthenticationFailure())
        gate.markAuthenticating()
        assertTrue(gate.completeAuthenticationFailure())
        val refreshTicket = gate.tryBeginRefresh()!!

        assertFalse(gate.completeAuthenticationFailure())
        assertTrue(gate.ownsRefresh(refreshTicket))
    }

    @Test fun missingIMIdentityRecoversOnlyWithAnExistingBusinessSession() {
        assertTrue(XingDunMissingIMSessionPolicy.canRecover(true, null))
        assertTrue(XingDunMissingIMSessionPolicy.canRecover(true, ""))
        assertFalse(XingDunMissingIMSessionPolicy.canRecover(false, null))
        assertFalse(XingDunMissingIMSessionPolicy.canRecover(true, "another_account"))
    }

    @Test
    fun refreshPolicyStartsFiveMinutesBeforeExpiry() {
        val now = 1_000_000L
        val lead = XingDunCredentialRefreshPolicy.REFRESH_LEAD_TIME_MILLIS

        assertFalse(XingDunCredentialRefreshPolicy.shouldRefresh(now + lead + 1, now))
        assertTrue(XingDunCredentialRefreshPolicy.shouldRefresh(now + lead, now))
        assertTrue(XingDunCredentialRefreshPolicy.shouldRefresh(now - 1, now))
        assertEquals(1L, XingDunCredentialRefreshPolicy.delayUntilRefresh(now + lead + 1, now))
        assertEquals(0L, XingDunCredentialRefreshPolicy.delayUntilRefresh(now + lead, now))
    }

    @Test fun verifiedActiveIdentityCanEnterProtectedContent() {
        assertEquals(XingDunProtectedSessionDestination.CONTENT, protectedDestination())
    }

    @Test fun cachedIdentityWhileSDKIsNotLoggedInMustRecoverWithoutShowingContent() {
        assertEquals(XingDunProtectedSessionDestination.RECOVERY, protectedDestination(imIsLoggedIn = false))
    }

    @Test fun sdkIdentityMismatchWithBusinessSessionRequiresRecoveryNotLogout() {
        assertEquals(XingDunProtectedSessionDestination.RECOVERY, protectedDestination(sdkIdentityMatches = false))
    }

    @Test fun authenticationOrRenewalBlocksProtectedContentEvenWhenCachedIdentityMatches() {
        listOf(XingDunCredentialRecoveryState.AUTHENTICATING, XingDunCredentialRecoveryState.REFRESHING).forEach { state ->
            assertEquals(XingDunProtectedSessionDestination.RECOVERY, protectedDestination(recoveryState = state))
            assertEquals(XingDunProtectedSessionDestination.RECOVERY,
                protectedDestination(hasBusinessSession = false, hasStoredSession = false, recoveryState = state))
        }
    }

    @Test fun unreadableStoredSessionGoesToRecoveryWithoutBeingTreatedAsMissing() {
        assertEquals(XingDunProtectedSessionDestination.RECOVERY,
            protectedDestination(hasBusinessSession = false, hasStoredSession = true))
    }

    @Test fun onlyMissingCredentialsOrTerminalRedirectSelectLogin() {
        assertEquals(XingDunProtectedSessionDestination.LOGIN,
            protectedDestination(hasBusinessSession = false, hasStoredSession = false))
        assertEquals(XingDunProtectedSessionDestination.LOGIN,
            protectedDestination(recoveryState = XingDunCredentialRecoveryState.REDIRECTING))
    }

    @Test fun oldSDKCallbackCannotApplyAfterAnotherLoginTakesOwnership() {
        val gate = XingDunCredentialRecoveryGate()
        val previous = gate.markAuthenticating()
        val current = gate.markAuthenticating()

        assertFalse(XingDunAuthenticationCallbackPolicy.canApply(previous, previous,
            authenticationOwned = gate.ownsAuthentication(previous), activityActive = true))
        assertFalse(XingDunAuthenticationCallbackPolicy.canApply(previous, current,
            authenticationOwned = true, activityActive = true))
        assertTrue(gate.ownsAuthentication(current))
    }

    @Test fun destroyedActivityOrCompletedAuthenticationRejectsLateSDKCallbacks() {
        val gate = XingDunCredentialRecoveryGate()
        val ticket = gate.markAuthenticating()
        assertFalse(XingDunAuthenticationCallbackPolicy.canApply(ticket, ticket,
            authenticationOwned = gate.ownsAuthentication(ticket), activityActive = false))
        gate.markAuthenticated()
        assertFalse(XingDunAuthenticationCallbackPolicy.canApply(ticket, ticket,
            authenticationOwned = gate.ownsAuthentication(ticket), activityActive = true))
    }

    @Test fun currentActiveSDKCallbackCanApply() {
        val gate = XingDunCredentialRecoveryGate()
        val ticket = gate.markAuthenticating()
        assertTrue(XingDunAuthenticationCallbackPolicy.canApply(ticket, ticket,
            authenticationOwned = gate.ownsAuthentication(ticket), activityActive = true))
    }

    @Test fun loginPageHandsRecoverableCredentialsToStartupExceptExplicitSignOut() {
        assertTrue(XingDunLaunchRecoveryPolicy.shouldRecover(true, true, false))
        assertTrue(XingDunLaunchRecoveryPolicy.shouldRecover(true, false, true))
        assertFalse(XingDunLaunchRecoveryPolicy.shouldRecover(true, false, false))
        assertFalse(XingDunLaunchRecoveryPolicy.shouldRecover(false, true, true))
    }

    private fun protectedDestination(
        hasBusinessSession: Boolean = true,
        hasStoredSession: Boolean = true,
        recoveryState: XingDunCredentialRecoveryState = XingDunCredentialRecoveryState.NORMAL,
        sdkIdentityMatches: Boolean = true,
        imIsLoggedIn: Boolean = true,
    ) = XingDunProtectedSessionPolicy.destination(hasBusinessSession, hasStoredSession,
        recoveryState, sdkIdentityMatches, imIsLoggedIn)

    @Test fun oldOnlineProofCannotUndoLaterDisconnectOrCrossIdentity() {
        val health = XingDunIMConnectionHealth()
        health.lost()
        val before = health.revision
        health.lost()
        assertFalse(health.confirmLogin(before, true, true))
        assertFalse(health.confirmLogin(health.revision, true, false))
        assertFalse(health.confirmLogin(health.revision, false, true))
        assertTrue(health.disconnected)
        assertTrue(health.confirmLogin(health.revision, true, true))
        assertFalse(health.disconnected)
    }

    @Test fun transportAloneCannotResolveRejectedCredential() {
        val health = XingDunIMConnectionHealth()
        health.lost(authentication = true)
        assertFalse(health.connected(identityMatches = true))
        assertTrue(health.disconnected)
        assertTrue(health.confirmLogin(health.revision, online = true, identityMatches = true))
        health.lost()
        assertFalse(health.connected(identityMatches = false))
        assertTrue(health.connected(identityMatches = true))
    }

    @Test fun onlyNewMatchingConnectionCanReplaceTheOnlineProbe() {
        val health = XingDunIMConnectionHealth()
        health.lost(authentication = true)
        val before = health.revision
        health.connected(identityMatches = false)
        assertFalse(health.connectedSince(before))
        health.connected(identityMatches = true)
        assertTrue(health.connectedSince(before))
        assertFalse(health.connectedSince(health.revision))
        health.lost()
        assertFalse(health.connectedSince(before))
    }

    @Test fun successfulTransportDuringLoginProbeWinsOverLateProbeTimeout() {
        val health = XingDunIMConnectionHealth()
        health.lost(authentication = true)
        val probe = health.revision
        assertFalse(health.connected(identityMatches = true))
        assertTrue(health.confirmLogin(probe, online = false, identityMatches = true))
        assertFalse(health.disconnected)
        health.lost()
        assertFalse(health.confirmLogin(probe, online = true, identityMatches = true))
    }

    @Test fun staleProbeNeverResolvesLaterCredentialRejectionEvenAfterConnect() {
        val health = XingDunIMConnectionHealth()
        health.lost()
        val login = health.revision
        health.lost(authentication = true)
        health.connected(true)
        assertFalse(health.confirmLogin(health.revision, true, true, login))
        assertTrue(health.needsLogin)
    }

    @Test fun networkHandoverIgnoresLossOfOldNetworkAndDuplicates() {
        val tracker = DefaultNetworkTracker<String>()
        assertFalse(tracker.available("wifi"))
        assertFalse(tracker.available("wifi"))
        assertTrue(tracker.available("cell"))
        assertFalse(tracker.lost("wifi"))
        assertTrue(tracker.available("wifi"))
        assertFalse(tracker.lost("cell"))
        assertTrue(tracker.lost("wifi"))
        assertFalse(tracker.lost("wifi"))
        assertFalse(tracker.available("cell"))
    }

    @Test fun weakNetworkReconnectNeedsFreshProofAndDoesNotRotateValidCredential() = runBlocking {
        val health = XingDunIMConnectionHealth()
        var probes = 0
        suspend fun check() = health.verifyTransport({ true }, { true }) {
            probes++
            kotlinx.coroutines.delay(20)
            true
        }
        repeat(10) {
            health.lost()
            assertEquals(TransportAction.RESUME, check())
            assertEquals(TransportAction.IGNORE, check())
            assertFalse(health.disconnected)
        }
        assertEquals(10, probes)
        health.lost()
        assertEquals(TransportAction.REFRESH, health.verifyTransport({ true }, { true }) { false })
        assertTrue(health.disconnected)
        assertEquals(TransportAction.REFRESH, health.verifyTransport({ true }, { false }) { error("expired") })
        health.lost(authentication = true)
        assertEquals(TransportAction.REFRESH, health.verifyTransport({ true }, { true }) { error("rejected") })
    }

    @Test fun probeNeverResumesDepartedReplacedOrNewerDisconnectedSession() = runBlocking {
        val health = XingDunIMConnectionHealth()
        health.lost()
        var owner = true
        assertEquals(TransportAction.IGNORE, health.verifyTransport({ owner }, { true }) { owner = false; true })
        assertEquals(TransportAction.IGNORE, health.verifyTransport({ true }, { true }) { health.lost(); true })
        assertTrue(health.disconnected)
        assertEquals(TransportAction.IGNORE, health.verifyTransport({ true }, { true }) { health.connected(true); false })
        assertFalse(health.disconnected)
        health.lost()
        assertEquals(TransportAction.IGNORE, health.verifyTransport({ true }, { true }) { health.lost(true); true })
        assertTrue(health.needsLogin)
        assertTrue(health.disconnected)
    }

    @Test fun alternatingWifiAndCellularCallbacksResumeBothLanesExactlyOnce() = runBlocking {
        val tracker = DefaultNetworkTracker<String>()
        val link = XingDunIMConnectionHealth()
        val submitted = mutableListOf<String>()
        var completed = 0
        val callback = object : CompletionHandler {
            override fun onSuccess() { completed++ }
            override fun onFailure(code: Int, desc: String) = error("Unexpected failure: $code")
        }
        val queue = IMSendQueue(this, { !link.disconnected }, { error("Unexpected login") },
            elapsedMillis = { System.nanoTime() / 1_000_000L })
        val expected = mutableListOf<String>()
        tracker.available("wifi")
        try {
            repeat(12) { round ->
                val from = if (round % 2 == 0) "wifi" else "cellular"
                val to = if (from == "wifi") "cellular" else "wifi"
                val lostFirst = round % 4 < 2
                if (lostFirst) assertTrue(tracker.lost(from))
                assertEquals(!lostFirst, tracker.available(to))
                link.lost()
                queue.invalidatePeers()
                for (lane in listOf("c2c_peer", "group_test")) {
                    val key = "$round-$lane"
                    expected.add(key)
                    queue.submit(lane, callback, textOnly = true) { submitted.add(key); it.onSuccess() }
                }
                yield()
                assertEquals(2 * round, submitted.size)
                assertFalse(tracker.lost(from))
                assertFalse(tracker.available(to))
                val action = link.verifyTransport({ true }, { true }) { delay(10); true }
                assertEquals(TransportAction.RESUME, action)
                queue.resume()
                queue.wakeWaitingSends()
                withTimeout(1500) { while (completed < expected.size) yield() }
                assertEquals(expected.sorted(), submitted.sorted())
            }
        } finally { queue.close() }
    }

    @Test fun businessRefreshCannotPostponeInstalledSdkCredentialExpiry() {
        val policy = XingDunCredentialRefreshPolicy
        val now = 300_000_000L
        val fresh = now + 86_400_000L
        val old = now + policy.REFRESH_LEAD_TIME_MILLIS
        assertEquals(0L, policy.delayUntilRefresh(policy.effectiveExpiry(old, fresh), now))
        assertEquals(0L, policy.delayUntilRefresh(policy.effectiveExpiry(fresh, old), now))
        assertEquals(86_100_000L, policy.delayUntilRefresh(policy.effectiveExpiry(fresh, fresh), now))
    }

    @Test fun groupRecoveryNeverTreatsDenialsOrSecurityFailuresAsNetworkLoss() {
        assertTrue(canRetryGroupRead(java.net.SocketTimeoutException(), false))
        assertTrue(canRetryGroupRead(IllegalStateException(), true))
        assertFalse(canRetryGroupRead(IllegalStateException(), false))
        assertFalse(canRetryGroupRead(javax.net.ssl.SSLHandshakeException(""), true))
        assertFalse(canRetryGroupRead(io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException(403, 403, ""), true))
    }
}
