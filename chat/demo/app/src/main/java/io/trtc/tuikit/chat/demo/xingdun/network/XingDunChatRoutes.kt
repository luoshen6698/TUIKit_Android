package io.trtc.tuikit.chat.demo.xingdun.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Only an anonymous, tenant-confirmed route can receive a second authenticated read. */
internal class XingDunChatRoutes(private val clock: () -> Long = System::nanoTime) {
    data class Scope(val base: HttpUrl, val company: String, val sdk: Int, val user: String, val revision: Long)
    private data class Choice(val scope: Scope, val host: String, val at: Long)
    @Volatile private var preferred: Choice? = null
    private val probes = XingDunRequestCoalescer<Pair<Scope, String>, String>()

    companion object {
        fun safe(request: Request, body: Any): Boolean = XingDunGroupDeleteRequestPolicy.isRead(request) &&
            (!request.url.encodedPath.endsWith("/c2cPeerState") ||
                (body is Map<*, *> && "send_window" !in body && "revoke_version" !in body))

        // Never replay a lease request. The alternate can only answer for this one send.
        fun peerCheck(request: Request, body: Any): Map<*, *>? {
            if (!request.url.encodedPath.endsWith("/message/c2cPeerState") || body !is Map<*, *> ||
                !XingDunGroupDeleteRequestPolicy.isRead(request) || safe(request, body)) return null
            return body.filterKeys { it != "send_window" && it != "revoke_version" }
        }

        fun transient(error: Exception): Boolean = when (error) {
            is XingDunApiException -> error.businessCode == null && error.reason == null &&
                error.httpStatus in setOf(408, 502, 503, 504)
            is UnknownHostException, is SocketException, is InterruptedIOException, is EOFException -> true
            else -> false
        }
    }

    suspend fun <T> read(
        scope: Scope, current: () -> Boolean, verify: suspend (String) -> String,
        select: (suspend () -> String)? = null,
        send: suspend (String, Long) -> T
    ): T {
        val base = scope.base.host
        val outcome = withTimeoutOrNull(8000) {
            val cached = preferred?.takeIf { it.scope == scope && clock() - it.at in 0L until 30_000_000_000L }
            val first = cached?.host ?: if (select == null) base else try {
                probes.run(scope to "") {
                    val selected = select()
                    if (!current()) throw java.io.IOException("Session changed")
                    preferred = Choice(scope, selected, clock())
                    selected
                }
            } catch (failure: XingDunApiException) {
                throw java.io.IOException("Route unavailable", failure)
            }
            if (!current()) throw java.io.IOException("Session changed")
            try {
                // A blocking DNS resolver may outlive the OkHttp socket timeout.
                val result = withTimeoutOrNull(3000) { Result.success(send(first, 3000)) }
                    ?: throw SocketTimeoutException("Chat first route deadline")
                if (!current()) throw java.io.IOException("Session changed")
                result
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (!transient(e) || !current()) throw e
                if (preferred?.scope == scope && preferred?.host == first) preferred = null
                val other = try {
                    probes.run(scope to first) { verify(first) }
                } catch (failure: XingDunApiException) {
                    // An anonymous bootstrap denial cannot invalidate a signed-in account.
                    throw java.io.IOException("Alternate unavailable", failure)
                }
                currentCoroutineContext().ensureActive()
                if (first == other || !current()) throw e
                val result = send(other, 5000)
                if (!current()) throw java.io.IOException("Session changed")
                preferred = Choice(scope, other, clock())
                Result.success(result)
            }
        } ?: throw SocketTimeoutException("Chat read deadline")
        return outcome.getOrThrow()
    }
}
