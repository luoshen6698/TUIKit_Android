package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.Gson
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
    // A shorter background deletion deadline must not cancel the peer's probe.
    private val probes = XingDunRequestCoalescer<Triple<Scope, String, Boolean>, String>()

    companion object {
        fun useBoundPeerRoute(request: Request, base: HttpUrl, candidates: List<HttpUrl>): Boolean =
            base.isHttps && base.port == 443 && base in candidates && request.url.isHttps &&
                request.url.host == base.host && request.url.port == base.port &&
                request.url.encodedPath == base.encodedPath.trimEnd('/') + "/message/c2cPeerState"

        fun safe(request: Request, body: Any): Boolean = XingDunGroupDeleteRequestPolicy.isRead(request) &&
            (!request.url.encodedPath.endsWith("/c2cPeerState") ||
                (body is Map<*, *> && "send_window" !in body && "revoke_version" !in body))

        // Never replay a lease request. The alternate can only answer for this one send.
        fun peerCheck(request: Request, body: Any): Map<*, *>? {
            if (!request.url.encodedPath.endsWith("/message/c2cPeerState") || body !is Map<*, *> ||
                !XingDunGroupDeleteRequestPolicy.isRead(request) || safe(request, body)) return null
            return body.filterKeys { it != "send_window" && it != "revoke_version" }
        }

        fun retryRead(request: Request, base: HttpUrl, singleUseBody: Map<*, *>?, gson: Gson): Request {
            require(XingDunGroupDeleteRequestPolicy.isRead(request) && base.isHttps && base.port == 443 &&
                request.url.isHttps && request.url.port == 443 &&
                request.url.encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/message/"))
            val builder = request.newBuilder().url(request.url.newBuilder().host(base.host).build())
            if (singleUseBody != null) {
                require(safe(request, singleUseBody))
                builder.post(gson.toJson(singleUseBody).toRequestBody(request.body?.contentType()))
            }
            return builder.build()
        }

        fun transient(error: Exception): Boolean = when (error) {
            is XingDunApiException -> error.businessCode == null && error.reason == null &&
                error.httpStatus in setOf(408, 502, 503, 504)
            is XingDunXyf01Routes.BlockPage, is UnknownHostException, is SocketException, is InterruptedIOException, is EOFException -> true
            else -> false
        }
    }

    fun discard(host: String) {
        if (preferred?.host == host) preferred = null
    }

    private suspend fun initial(
        scope: Scope, current: () -> Boolean, select: (suspend () -> String)?, peer: Boolean
    ): String {
        val base = scope.base.host
        val cached = preferred?.takeIf { it.scope == scope && clock() - it.at in 0L until 30_000_000_000L }
        val first = cached?.host ?: if (select == null) base else try {
            probes.run(Triple(scope, "", peer)) {
                val selected = select()
                if (!current()) throw java.io.IOException("Session changed")
                preferred = Choice(scope, selected, clock())
                selected
            }
        } catch (failure: XingDunApiException) {
            throw java.io.IOException("Route unavailable", failure)
        }
        if (!current()) throw java.io.IOException("Session changed")
        return first
    }

    // Writes may share anonymous selection but never a credentialed call or a retry.
    suspend fun <T> once(
        scope: Scope, current: () -> Boolean, select: suspend () -> String, send: suspend (String) -> T
    ): T {
        val host = initial(scope, current, select, false)
        return try {
            send(host)
        } catch (failure: Exception) {
            if (transient(failure) && preferred?.scope == scope && preferred?.host == host) preferred = null
            throw failure
        }
    }

    suspend fun <T> read(
        scope: Scope, current: () -> Boolean, verify: suspend (String) -> String,
        select: (suspend () -> String)? = null,
        singleUsePeerCheck: Boolean = false,
        requestingPeerWindow: Boolean = false,
        send: suspend (String, Long) -> T
    ): T {
        // A single-use permission read issues no grant. On a cold connection TLS and
        // the response may together exceed three seconds, especially after a handover.
        // Keep the short deadlines for lease requests and all other chat operations.
        val peer = singleUsePeerCheck || requestingPeerWindow
        val firstBudget = if (singleUsePeerCheck) 8_000L else 3_000L
        val alternateBudget = if (peer) 8_000L else 5_000L
        // The alternate peer read never asks for a lease. Reserve its whole
        // budget even when both the first read and the anonymous probe are slow.
        val deadline = if (peer) firstBudget + TENANT_PROBE_MS + alternateBudget else 8_000L
        suspend fun attempt(): Result<T> {
            val first = initial(scope, current, select, peer)
            return try {
                // A blocking DNS resolver may outlive the OkHttp socket timeout.
                val result = withTimeoutOrNull(firstBudget) { Result.success(send(first, firstBudget)) }
                    ?: throw SocketTimeoutException("Chat first route deadline")
                if (!current()) throw java.io.IOException("Session changed")
                result
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (!transient(e) || !current()) throw e
                if (preferred?.scope == scope && preferred?.host == first) preferred = null
                val other = try {
                    probes.run(Triple(scope, first, peer)) { verify(first) }
                } catch (failure: XingDunApiException) {
                    // An anonymous bootstrap denial cannot invalidate a signed-in account.
                    throw java.io.IOException("Alternate unavailable", failure)
                }
                currentCoroutineContext().ensureActive()
                if (first == other || !current()) throw e
                val result = withTimeoutOrNull(alternateBudget) { Result.success(send(other, alternateBudget)) }
                    ?: throw SocketTimeoutException("Chat alternate route deadline")
                if (!current()) throw java.io.IOException("Session changed")
                preferred = Choice(scope, other, clock())
                result
            }
        }
        // Pilot selection already bounds each anonymous candidate. A shared deadline
        // would drop untried routes or spend the authenticated read's own allowance.
        if (XingDunXyf01Routes.applies(scope.company, scope.sdk)) return attempt().getOrThrow()
        val outcome = withTimeoutOrNull(deadline) { attempt() } ?: throw SocketTimeoutException("Chat read deadline")
        return outcome.getOrThrow()
    }
}
