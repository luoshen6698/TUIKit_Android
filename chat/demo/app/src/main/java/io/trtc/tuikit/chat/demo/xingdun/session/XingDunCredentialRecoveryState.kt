package io.trtc.tuikit.chat.demo.xingdun.session

internal enum class XingDunCredentialRecoveryState {
    NORMAL,
    REFRESHING,
    AUTHENTICATING,
    REDIRECTING,
}

internal class XingDunCredentialRecoveryGate {
    private var state = XingDunCredentialRecoveryState.NORMAL
    private var generation = 0L

    @Synchronized
    fun tryBeginRefresh(): Long? {
        if (state != XingDunCredentialRecoveryState.NORMAL) return null
        state = XingDunCredentialRecoveryState.REFRESHING
        return ++generation
    }

    @Synchronized
    fun completeRefresh(ticket: Long): Boolean {
        if (!ownsRefresh(ticket)) return false
        state = XingDunCredentialRecoveryState.NORMAL
        return true
    }

    @Synchronized
    fun tryBeginRedirect(ticket: Long? = null): Boolean {
        if (ticket != null && !ownsRefresh(ticket)) return false
        if (state == XingDunCredentialRecoveryState.REDIRECTING) return false
        generation++
        state = XingDunCredentialRecoveryState.REDIRECTING
        return true
    }

    @Synchronized
    fun markAuthenticated() {
        generation++
        state = XingDunCredentialRecoveryState.NORMAL
    }

    @Synchronized
    fun markAuthenticating(): Long {
        state = XingDunCredentialRecoveryState.AUTHENTICATING
        return ++generation
    }

    @Synchronized
    fun ownsAuthentication(ticket: Long): Boolean =
        state == XingDunCredentialRecoveryState.AUTHENTICATING && ticket == generation

    @Synchronized
    fun completeAuthenticationFailure(ticket: Long? = null): Boolean {
        if (state != XingDunCredentialRecoveryState.AUTHENTICATING ||
            (ticket != null && !ownsAuthentication(ticket))
        ) {
            return false
        }
        generation++
        state = XingDunCredentialRecoveryState.NORMAL
        return true
    }

    @Synchronized
    fun ownsRefresh(ticket: Long): Boolean =
        state == XingDunCredentialRecoveryState.REFRESHING && ticket == generation

    @Synchronized
    fun current(): XingDunCredentialRecoveryState = state
}

internal object XingDunCredentialRefreshPolicy {
    const val REFRESH_LEAD_TIME_MILLIS = 5 * 60 * 1000L

    // A business HTTP refresh may have stored a newer signature without updating the SDK.
    fun effectiveExpiry(installed: Long?, stored: Long): Long = minOf(installed ?: stored, stored)

    fun shouldRefresh(userSigExpiresAtMillis: Long, nowMillis: Long): Boolean =
        userSigExpiresAtMillis - nowMillis <= REFRESH_LEAD_TIME_MILLIS

    fun delayUntilRefresh(userSigExpiresAtMillis: Long, nowMillis: Long): Long =
        (userSigExpiresAtMillis - nowMillis - REFRESH_LEAD_TIME_MILLIS).coerceAtLeast(0L)
}

internal object XingDunMissingIMSessionPolicy {
    fun canRecover(hasBusinessSession: Boolean, loginUserId: String?): Boolean =
        hasBusinessSession && loginUserId.isNullOrBlank()
}

internal enum class XingDunProtectedSessionDestination { CONTENT, RECOVERY, LOGIN }

/** An unfinished SDK login must never expose a protected Activity or erase recoverable credentials. */
internal object XingDunProtectedSessionPolicy {
    fun destination(
        hasBusinessSession: Boolean,
        hasStoredSession: Boolean,
        recoveryState: XingDunCredentialRecoveryState,
        sdkIdentityMatches: Boolean,
        imIsLoggedIn: Boolean,
    ): XingDunProtectedSessionDestination = when {
        recoveryState == XingDunCredentialRecoveryState.REDIRECTING -> XingDunProtectedSessionDestination.LOGIN
        recoveryState == XingDunCredentialRecoveryState.AUTHENTICATING ||
            recoveryState == XingDunCredentialRecoveryState.REFRESHING -> XingDunProtectedSessionDestination.RECOVERY
        !hasBusinessSession && !hasStoredSession -> XingDunProtectedSessionDestination.LOGIN
        hasBusinessSession && sdkIdentityMatches && imIsLoggedIn -> XingDunProtectedSessionDestination.CONTENT
        else -> XingDunProtectedSessionDestination.RECOVERY
    }
}

/** Callback ownership is checked on the main thread before any global login or navigation effect. */
internal object XingDunAuthenticationCallbackPolicy {
    fun canApply(
        expectedTicket: Long,
        activityTicket: Long?,
        authenticationOwned: Boolean,
        activityActive: Boolean,
    ): Boolean = activityActive && expectedTicket == activityTicket && authenticationOwned
}

internal object XingDunLaunchRecoveryPolicy {
    fun shouldRecover(autoRestoreAllowed: Boolean, hasBusinessSession: Boolean, hasStoredSession: Boolean): Boolean =
        autoRestoreAllowed && (hasBusinessSession || hasStoredSession)
}

internal enum class XingDunIMConnection { CONNECTING, OFFLINE, ONLINE }

/** A transport callback alone cannot clear a credential rejection or a newer disconnect. */
internal class XingDunIMConnectionHealth {
    var revision = 0L
        private set
    var disconnected = false
        private set
    private var connectedRevision = -1L
    private var rejectedRevision = -1L
    var needsLogin = false
        private set

    fun lost(authentication: Boolean = false) {
        revision++
        disconnected = true
        if (authentication) {
            needsLogin = true
            rejectedRevision = revision
        }
    }

    fun connected(identityMatches: Boolean): Boolean {
        revision++
        if (identityMatches) connectedRevision = revision
        if (identityMatches && !needsLogin) disconnected = false
        return identityMatches && !disconnected
    }

    fun connectedSince(beforeLogin: Long): Boolean =
        connectedRevision > beforeLogin && connectedRevision == revision

    // A probe may finish after onConnectSuccess. A later authentication rejection,
    // identity change, or loss always invalidates a prior proof.
    fun confirmLogin(probeRevision: Long, online: Boolean, identityMatches: Boolean,
                     loginRevision: Long = probeRevision): Boolean {
        if (!identityMatches || rejectedRevision > loginRevision) return false
        if (!(revision == probeRevision && online) && !connectedSince(probeRevision)) return false
        needsLogin = false
        disconnected = false
        return true
    }

    // The native login flag can stay true while the socket is down. Require a
    // positive SDK response before waking the queue without a new login.
    suspend fun verifyTransport(
        current: () -> Boolean,
        usable: () -> Boolean,
        probe: suspend () -> Boolean,
    ): TransportAction {
        if (!current() || !disconnected) return TransportAction.IGNORE
        if (needsLogin || !usable()) return TransportAction.REFRESH
        val before = revision
        val online = probe()
        if (!current() || revision != before || !disconnected) return TransportAction.IGNORE
        if (!online || needsLogin || !usable()) return TransportAction.REFRESH
        disconnected = false
        return TransportAction.RESUME
    }
}

internal enum class TransportAction { IGNORE, RESUME, REFRESH }

/** Ignore duplicate callbacks and a late loss for the old default network. */
internal class DefaultNetworkTracker<N> {
    private var active: N? = null

    fun available(network: N): Boolean {
        val switched = active != null && network != active
        active = network
        return switched
    }

    fun lost(network: N): Boolean {
        if (active != network) return false
        active = null
        return true
    }
}
