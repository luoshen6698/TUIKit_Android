package io.trtc.tuikit.chat.demo.xingdun.network

/** Runs one authenticated request, allowing one credential recovery and policy-approved replay after 401. */
internal class XingDunAuthenticatedRequestExecutor {
    private var recoverSession: (suspend (XingDunStoredSession) -> XingDunStoredSession?)? = null
    private var rejectSession: ((XingDunStoredSession) -> Unit)? = null

    fun configure(
        recoverSession: suspend (XingDunStoredSession) -> XingDunStoredSession?,
        rejectSession: (XingDunStoredSession) -> Unit,
    ) {
        this.recoverSession = recoverSession
        this.rejectSession = rejectSession
    }

    suspend fun <T> execute(
        session: XingDunStoredSession?,
        initialRequest: suspend () -> T,
        noReplayMessage: (() -> String)? = null,
        replayRequest: suspend (XingDunStoredSession) -> T,
    ): T {
        try {
            return initialRequest()
        } catch (error: Throwable) {
            if (session == null || !error.isUnauthorized() || recoverSession == null) throw error

            val recovered = recoverSession?.invoke(session)
            if (recovered == null) {
                rejectSession?.invoke(session)
                throw error
            }
            // Do not surface another unauthorized error after a successful renewal.
            if (noReplayMessage != null) {
                throw XingDunApiException(null, null, noReplayMessage(), reason = "session_renewed")
            }
            try {
                return replayRequest(recovered)
            } catch (replayError: Throwable) {
                if (replayError.isUnauthorized()) rejectSession?.invoke(recovered)
                throw replayError
            }
        }
    }

    private fun Throwable.isUnauthorized(): Boolean =
        this is XingDunApiException && isUnauthorized
}
