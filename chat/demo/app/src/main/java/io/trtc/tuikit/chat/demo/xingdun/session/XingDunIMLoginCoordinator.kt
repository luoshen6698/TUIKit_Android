package io.trtc.tuikit.chat.demo.xingdun.session

/** Main-thread only. Share an in-flight SDK call, never a completed login. */
internal class XingDunIMLoginCoordinator(
    private val current: () -> Login?,
    private val scheduleTimeout: (Long, () -> Unit) -> (() -> Unit),
) {
    // No route in this key. A credential is held only until completion, replacement or timeout.
    data class Login(
        val sdkAppId: Int,
        val userId: String,
        val userSig: String,
        val tenantKey: String,
        val generation: Long,
        val outboxGeneration: String?,
    ) {
        override fun toString() = "IM login"
    }

    class Failure(val code: Int = -1, val description: String = "")

    private class Attempt(val id: Long, val login: Login, callback: (Failure?) -> Unit) {
        val callbacks = mutableListOf(callback)
        var cancelTimeout: () -> Unit = {}
    }

    private var sequence = 0L
    private var pending: Attempt? = null

    /** Only the caller receiving a ticket starts a native login. */
    fun begin(sdkAppId: Int, userId: String, userSig: String, generation: Long?, callback: (Failure?) -> Unit): Long? {
        val login = current()
        if (login == null || login.generation != generation || login.sdkAppId != sdkAppId || login.userId != userId ||
            userSig.isBlank() || login.userSig != userSig) {
            callback(Failure())
            return null
        }
        val previous = pending
        if (previous != null && previous.login == login) {
            previous.callbacks.add(callback)
            return null
        }
        val ticket = ++sequence
        val attempt = Attempt(ticket, login, callback)
        pending = attempt
        attempt.cancelTimeout = scheduleTimeout(30_000L) { finish(ticket, Failure()) }
        // Publish the new attempt first because a displaced listener may re-enter begin().
        if (previous != null) {
            previous.cancelTimeout()
            previous.callbacks.forEach { it(Failure()) }
        }
        return ticket.takeIf { pending === attempt }
    }

    fun finish(ticket: Long, failure: Failure?) {
        val attempt = pending?.takeIf { it.id == ticket } ?: return
        pending = null
        attempt.cancelTimeout()
        val result = if (attempt.login == current()) failure else Failure()
        attempt.callbacks.forEach { it(if (sequence == ticket) result else Failure()) }
    }

    fun cancel() {
        sequence++
        val attempt = pending ?: return
        pending = null
        attempt.cancelTimeout()
        attempt.callbacks.forEach { it(Failure()) }
    }
}
