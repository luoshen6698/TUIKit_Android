package io.trtc.tuikit.chat.demo.xingdun.network

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.util.concurrent.TimeUnit

/** One-shot mutations must not be replayed by the transport after a lost response. */
internal class XingDunPasswordResetTransport(private val base: OkHttpClient) {
    private val singleAttempt = base.newBuilder().retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false)
        .readTimeout(40, TimeUnit.SECONDS).build()

    fun newCall(request: Request): Call {
        if (!XingDunXyf01Routes.isTransport(request.url) && (request.method != "POST" || !listOf("/auth/login", "/auth/sendResetCode", "/auth/resetPassword", "/auth/sendPhoneCode",
                "/auth/register", "/auth/registerByPhone", "/auth/sendBindCode", "/auth/bindPhone", "/auth/bindEmail",
                "/team/create", "/team/create-retry", "/team/invite")
                .any { request.url.encodedPath.endsWith(it) })) return base.newCall(request)
        val body = request.body ?: return singleAttempt.newCall(request)
        val protected = request.newBuilder().method(request.method, object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        }).build()
        return singleAttempt.newCall(protected)
    }
}
