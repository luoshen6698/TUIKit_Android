package io.trtc.tuikit.chat.demo.xingdun.network

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Only authentication mutations use this marker. DNS, preflight and TLS failures precede writeTo. */
internal class XingDunAuthSubmission {
    @Volatile var started = false

    fun classify(error: Throwable): Throwable {
        if (!started) return error
        if (error is XingDunApiException) {
            // Explicit rejections remain actionable. Proxy errors and malformed successes
            // cannot prove that a one-shot write did not take effect.
            val status = error.httpStatus
            if (status in 400..499 && status != 408) return error
            val code = error.businessCode
            if (code != null && code != 0 && code != 200 && code != status) return error
        } else if (error !is Exception || error is kotlinx.coroutines.CancellationException) return error
        return XingDunAuthOutcomeUnknown(error)
    }
}

internal class XingDunAuthOutcomeUnknown(cause: Throwable) : IOException("Authentication result unconfirmed", cause)
internal class XingDunRegistrationCreated(cause: Throwable) : Exception("Registration accepted", cause)

internal fun Call.authFailure(error: Throwable): Throwable =
    request().tag(XingDunAuthSubmission::class.java)?.classify(error) ?: error

/** One-shot mutations must not be replayed by the transport after a lost response. */
internal class XingDunPasswordResetTransport(private val base: OkHttpClient) {
    private val trackedMutations = setOf("register", "registerByPhone", "sendPhoneCode", "sendResetCode", "resetPassword")
    private val singleAttempt = base.newBuilder().retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false)
        .readTimeout(40, TimeUnit.SECONDS).build()

    fun newCall(request: Request): Call {
        if (!XingDunXyf01Routes.isTransport(request.url) && (request.method != "POST" || !listOf("/auth/login", "/auth/sendResetCode", "/auth/resetPassword", "/auth/sendPhoneCode",
                "/auth/register", "/auth/registerByPhone", "/auth/sendBindCode", "/auth/bindPhone", "/auth/bindEmail",
                "/team/create", "/team/create-retry", "/team/invite")
                .any { request.url.encodedPath.endsWith(it) })) return base.newCall(request)
        val body = request.body ?: return singleAttempt.newCall(request)
        val builder = request.newBuilder()
        val operation = request.url.encodedPath.substringAfterLast("/auth/", "")
        val submission = if (request.method == "POST" && operation in trackedMutations) {
            XingDunAuthSubmission().also { builder.tag(XingDunAuthSubmission::class.java, it) }
        } else null
        val protected = builder.method(request.method, object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                submission?.started = true
                body.writeTo(sink)
            }
        }).build()
        return singleAttempt.newCall(protected)
    }
}
