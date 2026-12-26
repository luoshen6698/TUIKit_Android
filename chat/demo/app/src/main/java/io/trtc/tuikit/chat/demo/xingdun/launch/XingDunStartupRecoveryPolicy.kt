package io.trtc.tuikit.chat.demo.xingdun.launch

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunXyf01Routes
import kotlinx.coroutines.Deferred

/** Foreground retry is bounded in frequency, never an implicit password login or session takeover. */
internal object XingDunStartupRecoveryPolicy {
    const val CONNECTING_MILLIS = 10_000L
    const val PROMPT_MILLIS = 20_000L

    enum class Phase { RESTORING, CONNECTING, PROMPT }

    // A same-enterprise save changes the session revision checked between the tenant
    // probe and the one-shot refresh. Let that write finish before taking the snapshot.
    suspend fun awaitPilotDirectory(
        enterprise: XingDunBootstrapConfiguration,
        incomingCall: () -> Boolean,
        authenticatedWakeup: Boolean,
        refresh: Deferred<Result<XingDunBootstrapConfiguration?>>,
    ): Boolean {
        if (authenticatedWakeup || !XingDunXyf01Routes.applies(enterprise) || incomingCall()) return false
        refresh.await() // The existing startup policy still decides how to handle a failed result.
        return true
    }

    fun phase(elapsedMillis: Long): Phase = when {
        elapsedMillis < CONNECTING_MILLIS -> Phase.RESTORING
        elapsedMillis < PROMPT_MILLIS -> Phase.CONNECTING
        else -> Phase.PROMPT
    }

    fun retryDelayMillis(failedAttempts: Int): Long = when (failedAttempts.coerceAtLeast(0)) {
        0 -> 2_000L
        1 -> 5_000L
        2 -> 10_000L
        else -> 30_000L
    }
}
