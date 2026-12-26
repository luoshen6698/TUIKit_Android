package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class XingDunChatRoutesTest {
    private val scope = XingDunChatRoutes.Scope(API_158.toHttpUrl(), "158158", 1, "qa", 1)

    @Test fun recoveryExcludesTheFailedHostAndVerifiesEachTenantBeforeOneRetry() = runBlocking {
        for (code in listOf("xc2026", "xyf01", "xyf888", "XT8899", "666888", "158158")) {
            val config = if (code == "xc2026") {
                XingDunBootstrapConfiguration(configured = true, companyCode = code, apiBaseUrl = "https://api.example.com/prod/im/v1")
            } else tenantFixture(code)
            val primary = requireNotNull(config.apiBaseUrl)
            val path = primary.toHttpUrl().encodedPath
            val managed = XingDunXyf01Routes.applies(config)
            val enterprise = config.copy(backupDomains = listOf("https://slow.example.com", "https://ok.example.com"))
            val current = scope.copy(base = primary.toHttpUrl(), company = code)
            val probes = mutableListOf<String>()
            val reads = mutableListOf<String>()
            val expected = when {
                code == "158158" -> GW_158
                managed -> "api-${code.lowercase()}-1.jzxkgp.com"
                else -> "ok.example.com"
            }
            val host = withTimeout(2000) {
                XingDunChatRoutes().read(current, { true }, { failed ->
                    authenticationBase(primary, enterprise, failed) { probe ->
                        assertNull(probe.header("Authorization"))
                        assertNotEquals(failed, probe.url.host)
                        assertEquals(code, probe.url.queryParameter("company_code"))
                        val prefix = if (probe.url.host.endsWith(".jzxkgp.com")) "/$code/prod/im/v1" else path
                        assertEquals("$prefix/config/bootstrap", probe.url.encodedPath)
                        probes.add(probe.url.host)
                        if (probe.url.host != expected) awaitCancellation()
                        config
                    }.toHttpUrl().host
                }, singleUsePeerCheck = true) { target, _ ->
                    reads.add(target)
                    if (target == current.base.host) throw SocketTimeoutException()
                    target
                }
            }
            assertEquals(expected, host)
            assertTrue(expected in probes)
            assertEquals(listOf(current.base.host, expected), reads)
        }
    }

    @Test fun neverTrustTheLastRemainingHostWithoutCheckingItsCompany() = runBlocking {
        val company = tenantFixture("158158")
        val error = runCatching {
            authenticationBase(API_158, company, scope.base.host) { company.copy(companyCode = "other") }
        }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
    }

    @Test fun peerCheckReusesOnlyTheCurrentBoundOrigin() {
        val base = scope.base
        val other = base.newBuilder().host(GW_158).build()
        fun usable(url: String, allowed: List<okhttp3.HttpUrl> = listOf(base, other)) =
            XingDunChatRoutes.useBoundPeerRoute(Request.Builder().url(url).build(), base, allowed)
        val path = "/message/c2cPeerState"
        assertTrue(usable(API_158 + path))
        assertFalse(usable(API_158 + path, listOf(other)))
        assertFalse(usable(API_158.replace(base.host, GW_158) + path))
        assertFalse(usable(API_158.replace("https://", "http://") + path))
        assertFalse(usable(API_158 + "/message/groupDelete"))
    }

    @Test fun fastestVerifiedRouteWinsOncePerSessionAndCancelsLoser() = runBlocking {
        var probes = 0
        var cancelled = 0
        val routes = XingDunChatRoutes()
        suspend fun query() = routes.read(scope, { true }, { error("no replay") }, select = {
            authenticationBase(API_158, tenantFixture("158158")) { request ->
                probes++
                assertNull(request.header("Authorization"))
                if (request.url.host != GW_158) try { awaitCancellation() } finally { cancelled++ }
                delay(10)
                tenantFixture("158158")
            }.toHttpUrl().host
        }) { host, _ -> host }
        assertTrue(withTimeout(1500) { List(10) { async { query() } }.awaitAll() }.all { it == GW_158 })
        assertEquals(GW_158, query())
        assertEquals(2, probes)
        assertEquals(1, cancelled)
    }

    @Test fun slowSingleUsePermissionReadSurvivesTheOriginalThreeSecondDeadline() = runBlocking {
        var calls = 0
        val reply = XingDunChatRoutes().read(scope, { true }, { error("no replay") },
            singleUsePeerCheck = true) { host, budget ->
            calls++
            assertEquals(8_000L, budget)
            delay(3_200)
            host
        }
        assertEquals(1, calls)
        assertEquals(scope.base.host, reply)
    }

    @Test fun transientOnlyAndNoGrantReplay() {
        for (error in listOf(UnknownHostException(), SocketTimeoutException(), XingDunApiException(null, 503, ""))) {
            assertTrue(XingDunChatRoutes.transient(error))
        }
        for (error in listOf(SSLHandshakeException(""), XingDunApiException(40101, 503, ""),
            XingDunApiException(null, 503, "", reason = "retry_after"), XingDunApiException(null, 403, ""))) {
            assertFalse(XingDunChatRoutes.transient(error))
        }
        fun safe(path: String, field: String) = XingDunChatRoutes.safe(
            Request.Builder().url("$API_158/message/$path").post("{}".toRequestBody()).build(), mapOf(field to 1))
        assertTrue(safe("groupDeleted", "ids"))
        assertTrue(safe("c2cPeerState", "peer_user_id"))
        assertFalse(safe("c2cPeerState", "send_window"))
        assertFalse(safe("c2cPeerState", "revoke_version"))
        assertFalse(safe("groupDelete", "ids"))
        val peer = Request.Builder().url("$API_158/message/c2cPeerState").post("{}".toRequestBody()).build()
        val fields = mapOf("peer_user_id" to "qa", "include_block_state" to 1)
        assertEquals(fields, XingDunChatRoutes.peerCheck(peer, fields + mapOf("send_window" to 1, "revoke_version" to 1)))
        assertNull(XingDunChatRoutes.peerCheck(peer, fields))
        assertTrue(XingDunGroupDeleteRequestPolicy.protect(peer, oneShotRead = true).body!!.isOneShot())
    }

    @Test fun refreshAndFailoverKeepPeerIdentityButNeverRequestAnotherWindow() {
        val fields = mapOf("peer_user_id" to "qa", "reason_version" to 1, "send_window" to 1, "revoke_version" to 1)
        val gson = Gson()
        val original = Request.Builder().url("$API_158/message/c2cPeerState")
            .post(gson.toJson(fields).toRequestBody()).build()
        val singleUse = XingDunChatRoutes.peerCheck(original, fields)!!
        val retry = XingDunChatRoutes.retryRead(original, scope.base.newBuilder().host(GW_158).build(), singleUse, gson)
        assertEquals(GW_158, retry.url.host)
        assertEquals(original.url.encodedPath, retry.url.encodedPath)
        val payload = okio.Buffer().apply { retry.body!!.writeTo(this) }.readUtf8()
        assertEquals(gson.toJsonTree(mapOf("peer_user_id" to "qa", "reason_version" to 1)), JsonParser.parseString(payload))
        assertTrue(runCatching { XingDunChatRoutes.retryRead(original, scope.base, fields, gson) }.isFailure)
    }

    @Test fun slowAnonymousVerificationLeavesTimeForOneSingleUseReadAfterALeaseTimeout() = runBlocking {
        val budgets = mutableListOf<Long>()
        val answer = XingDunChatRoutes().read(scope, { true }, verify = {
            delay(8_100)
            GW_158
        }, requestingPeerWindow = true) { host, budget ->
            budgets.add(budget)
            if (host == scope.base.host) throw SocketTimeoutException()
            host
        }
        assertEquals(GW_158, answer)
        assertEquals(listOf(3_000L, 8_000L), budgets)
    }

    @Test fun oneProbeForBurstAndRecoverAfterCooldown() = runBlocking {
        var now = 0L
        var probes = 0
        val routes = XingDunChatRoutes { now }
        val hosts = mutableListOf<String>()
        suspend fun query(key: XingDunChatRoutes.Scope = scope) =
            routes.read(key, { true }, { probes++; delay(20); GW_158 }) { host, budget ->
                hosts.add(host)
                if (host != GW_158 && now == 0L) {
                    assertEquals(3000L, budget)
                    throw UnknownHostException()
                }
                host
            }
        assertTrue(List(20) { async { query() } }.awaitAll().all { it == GW_158 })
        assertEquals(1, probes)
        assertEquals(GW_158, query())
        now = 1
        assertEquals(scope.base.host, query(scope.copy(revision = 2)))
        now = 31_000_000_000L
        assertEquals(scope.base.host, query())
        assertEquals(43, hosts.size)
    }

    @Test fun anonymousDenialCannotTriggerSessionRefresh() = runBlocking {
        val result = runCatching {
            XingDunChatRoutes().read<Unit>(scope, { true }, { throw XingDunApiException(401, 401, "") }) { _, _ ->
                throw UnknownHostException()
            }
        }
        assertTrue(result.exceptionOrNull() is java.io.IOException)
    }

    @Test fun doubleOutageAndAccountChangeStop() = runBlocking {
        for (changed in listOf(false, true)) {
            var active = true
            var calls = 0
            val result = runCatching {
                XingDunChatRoutes().read<Unit>(scope, { active }, { active = !changed; GW_158 }) { _, _ ->
                    calls++
                    throw SocketTimeoutException()
                }
            }
            assertTrue(result.exceptionOrNull() is SocketTimeoutException)
            assertEquals(if (changed) 1 else 2, calls)
        }
    }
}
