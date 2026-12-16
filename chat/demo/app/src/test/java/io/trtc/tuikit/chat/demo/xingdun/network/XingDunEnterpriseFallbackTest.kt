package io.trtc.tuikit.chat.demo.xingdun.network

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class XingDunEnterpriseFallbackTest {
    private val url = "https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap?company_code=666888&release_channel=universal"
    private fun request(address: String) = Request.Builder().url(address).header("Cache-Control", "no-cache").build()

    @Test fun retriesOnlyOnceAndPreservesQueryAndHeaders() = runBlocking {
        for (error in listOf(IOException(), XingDunApiException(null, 200, "html"),
            XingDunApiException(null, 403, "blocked"), XingDunApiException(null, 502, "gateway"))) {
            val seen = mutableListOf<String>()
            val result = fetchEnterprise(request(url)) {
                seen.add(it.url.toString())
                if (seen.size == 1) throw error
                it.header("Cache-Control")
            }
            assertEquals("no-cache", result)
            assertEquals(listOf(url, url.replace("xuyinfang", "xyf")), seen)
        }
    }

    @Test fun respectsBusinessErrorsAndOtherHosts() = runBlocking {
        for ((address, error) in listOf(url to XingDunApiException(40001, 200, "invalid"),
            url to XingDunApiException(null, 429, "limit"), url.substringBefore('?') to IOException(),
            url.replace("xuyinfang365.bid", "example.org") to IOException(),
            url to java.util.concurrent.CancellationException())) {
            var count = 0
            val failure = runCatching { fetchEnterprise<Unit>(request(address)) { count++; throw error } }
            assertSame(error, failure.exceptionOrNull())
            assertEquals(1, count)
        }
    }

    @Test fun stopsAfterSuccessOrSecondFailure() = runBlocking {
        var count = 0
        assertEquals(1, fetchEnterprise(request(url)) { ++count })
        count = 0
        val failure = runCatching { fetchEnterprise<Unit>(request(url)) { count++; throw IOException() } }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(2, count)
    }
}
