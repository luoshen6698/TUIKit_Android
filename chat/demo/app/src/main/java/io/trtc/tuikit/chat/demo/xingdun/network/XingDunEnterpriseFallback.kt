package io.trtc.tuikit.chat.demo.xingdun.network

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Request

internal suspend fun <T> fetchEnterprise(request: Request, fetch: suspend (Request) -> T): T {
    try {
        return fetch(request)
    } catch (failure: Exception) {
        val url = request.url
        val retryable = failure is IOException || (failure is XingDunApiException &&
            (failure.httpStatus in 500..599 || (failure.businessCode == null &&
                failure.httpStatus in listOf(200, 403, 404, 408, 451))))
        if (!retryable || !url.isHttps || url.host != "api.xuyinfang365.bid" ||
            url.port != 443 || url.queryParameter("company_code").isNullOrBlank()) throw failure
        currentCoroutineContext().ensureActive()
        val backup = url.newBuilder().host("api.xyf365.bid").build()
        return fetch(request.newBuilder().url(backup).build())
    }
}
