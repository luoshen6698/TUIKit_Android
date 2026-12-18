package io.trtc.tuikit.chat.demo.xingdun.launch

/** Foreground retry is bounded in frequency, never an implicit password login or session takeover. */
internal object XingDunStartupRecoveryPolicy {
    const val CONNECTING_MILLIS = 10_000L
    const val PROMPT_MILLIS = 20_000L

    enum class Phase { RESTORING, CONNECTING, PROMPT }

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
