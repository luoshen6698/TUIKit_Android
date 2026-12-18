package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.JsonParser
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunVersionGateTest {
    private var stored = false
    private val current = """{"has_update":false,"is_force":false,"update_type":"none"}"""
    private val optional = """{"has_update":true,"is_force":false,"update_type":"optional",
        "latest_version":{"version_code":"2.0.0","download_url":"https://example.invalid/update"}}"""

    private fun gate(fetch: suspend () -> String) = XingDunVersionGate({ stored }, { stored = it }) {
        JsonParser.parseString(fetch()).asJsonObject
    }

    @Test fun validationCannotCrossEnterpriseBuildExpiryClockRollbackOrMandatoryDecision() {
        val scope = "a|brand|prod|1.0.0|2"
        fun fresh(now: Long, saved: String? = scope, required: Boolean = false) =
            XingDunVersionGate.canReuseStartupValidation(required, scope, saved, 1_000, now)
        assertTrue(fresh(301_000))
        assertFalse(fresh(301_001))
        assertFalse(fresh(999))
        assertFalse(fresh(1_100, required = true))
        assertFalse(fresh(1_100, saved = null))
        assertFalse(fresh(1_100, saved = "b|brand|prod|1.0.0|2"))
        assertFalse(fresh(1_100, saved = "a|brand|prod|1.0.0|1"))
    }

    @Test fun newLaunchKeepsMandatoryDecisionUntilServerReleasesIt() = runBlocking {
        val forced = gate { """{"has_update":true,"is_force":true,"latest_version":{"version_code":"2.0.0"}}""" }
        assertTrue(forced.check().isForce)
        val restarted = gate { throw IOException() }
        assertTrue(runCatching { restarted.check() }.isFailure)
        assertTrue(restarted.required())
        for (invalid in listOf("{}", """{"is_force":false}""",
            """{"has_update":true,"is_force":false}""",
            """{"has_update":false,"is_force":false,"update_type":"unknown"}""",
            """{"has_update":false,"is_force":false,"below_minimum":null}""")) {
            assertTrue(runCatching { gate { invalid }.check() }.isFailure)
            assertTrue(restarted.required())
        }
        val result = gate { optional }.check()
        assertTrue(result.hasUpdate)
        assertFalse(result.isForce)
        assertEquals("https://example.invalid/update", result.latestVersion?.downloadUrl)
        assertFalse(restarted.required())
    }

    @Test fun mandatorySignalsTakePriorityEvenWithoutDownloadMetadata() = runBlocking {
        for (flag in listOf(""""force_update":true""", """"below_minimum":true""", """"update_type":"required"""")) {
            val mandatory = gate { """{"has_update":false,"is_force":false,$flag}""" }
            val result = mandatory.check()
            assertTrue(result.isForce && result.hasUpdate && mandatory.required())
            assertFalse(gate { current }.check().hasUpdate)
            assertFalse(mandatory.required())
        }
    }

    @Test fun firstLaunchTransientFailureDoesNotBlockOrCacheAnApproval() = runBlocking {
        var attempts = 0
        val check = gate {
            if (++attempts == 1) throw IOException()
            """{"is_force":true}"""
        }
        assertTrue(runCatching { check.check() }.isFailure)
        assertFalse(check.required())
        assertTrue(check.check().isForce)
        assertTrue(check.required())
        assertEquals(2, attempts)
    }

    @Test fun oneDeadlineAbortsStalledTlsWithoutClearingForcedUpdate() = runBlocking {
        stored = true
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        // Complete TCP but deliberately never answer the TLS handshake.
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val call = client.newCall(Request.Builder().url("https://127.0.0.1:${server.localPort}/version/check").build())
        val check = gate { call.executeCancellable { it.body!!.string() } }
        try {
            val elapsed = measureTimeMillis {
                assertTrue(runCatching { check.check() }.exceptionOrNull() is SocketTimeoutException)
            }
            assertTrue("Deadline took $elapsed ms", elapsed in 3_800L..6_000L)
            assertTrue(call.isCanceled())
            assertTrue(check.required())
        } finally {
            server.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }

    @Test fun lifecycleCancellationReleasesSingleFlightAndNextLaunchSharesOneRequest() = runBlocking {
        stored = true
        var attempts = 0
        val release = CompletableDeferred<Unit>()
        val check = gate {
            if (++attempts == 1) awaitCancellation()
            release.await()
            current
        }
        val destroyed = launch(start = CoroutineStart.UNDISPATCHED) { check.check() }
        destroyed.cancelAndJoin()
        assertTrue(destroyed.isCancelled)
        assertTrue(check.required())
        val waiters = List(3) { async(start = CoroutineStart.UNDISPATCHED) { check.check() } }
        waiters[1].cancelAndJoin()
        release.complete(Unit)
        assertFalse(waiters.first().await().hasUpdate)
        assertFalse(waiters.last().await().hasUpdate)
        assertFalse(check.required())
        assertEquals(2, attempts)
    }
}
