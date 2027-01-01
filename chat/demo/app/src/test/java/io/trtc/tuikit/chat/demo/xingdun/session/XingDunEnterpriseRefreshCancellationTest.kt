package io.trtc.tuikit.chat.demo.xingdun.session

import com.google.gson.Gson
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.decodeDirectoryResponse
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunEnterpriseRefreshCancellationTest {
    @Test fun cancelledRefreshIsNotEvidenceOfAnInvalidEnterprise() {
        assertTrue(XingDunSessionManager.shouldRetainCachedEnterprise(CancellationException("superseded")))
    }

    private fun directoryFailure(status: Int, body: String): Throwable =
        runCatching { decodeDirectoryResponse(Gson(), status, body) { "invalid response" } }.exceptionOrNull()!!

    @Test fun directoryServiceErrorsInsideSuccessfulHttpDoNotClearTheSession() {
        for (code in listOf(500, 503, 50302, 429, 42902)) {
            val failure = directoryFailure(200, """{"code":$code,"message":"busy","data":null}""")
            assertTrue("directory code $code", XingDunSessionManager.shouldRetainCachedEnterprise(failure))
        }
    }

    @Test fun aBrokenGatewayIsNotAnEnterpriseDecision() {
        for (status in listOf(200, 301, 403, 404, 408, 429, 451, 502, 504)) {
            val failure = directoryFailure(status, "<html>gateway</html>")
            assertTrue("HTTP $status", XingDunSessionManager.shouldRetainCachedEnterprise(failure))
        }
    }

    @Test fun explicitEnterpriseDecisionsAreStillEnforced() {
        for (code in listOf(40010, 40310, 40311, 40312, 40410, 40910, 40911)) {
            assertFalse("enterprise code $code", XingDunSessionManager.shouldRetainCachedEnterprise(
                XingDunApiException(code, 200, "denied")))
        }
        assertFalse(XingDunSessionManager.shouldRetainCachedEnterprise(IllegalArgumentException("tenant mismatch")))
    }
}
