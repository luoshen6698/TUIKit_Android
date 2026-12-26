package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import io.trtc.tuikit.chat.app.BuildConfig
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class XingDunXyf01FallbackTest {
    private val api = XingDunXyf01Routes.PRIMARY
    private val company = XingDunCompany(id = 6, code = "xyf01", apiBaseUrl = api)
    private val config = XingDunBootstrapConfiguration(appCode = "xuyinfang", configured = true,
        companyCode = "xyf01", imProvider = "tencent", sdkAppId = 20046728, apiBaseUrl = api, company = company)
    private val scope = XingDunChatRoutes.Scope(api.toHttpUrl(), "xyf01", 20046728, "fixture", 1)
    private val direct = "api-xyf01-1.jzxkgp.com"
    private val relay = "t-xyf01.jzxkgp.com"
    private val routes = XingDunXyf01Routes

    private fun anonymous(request: Request) {
        assertEquals("GET", request.method)
        assertTrue(request.url.isHttps)
        assertEquals(443, request.url.port)
        assertNull(request.body)
        assertEquals(setOf("Cache-Control", "Accept", "X-XingDun-Client-Platform", "X-App-Code"), request.headers.names())
        assertEquals("android", request.header("X-XingDun-Client-Platform"))
        assertEquals("xuyinfang", request.header("X-App-Code"))
        for (key in listOf("Cookie", "Authorization", "X-XingDun-Device-ID", "Origin")) assertNull(request.header(key))
    }

    @Test fun startupKeepsReleasePolicyAndReachesRelayWithNoCache() = runBlocking {
        val query = "app=xuyinfang&client_platform=android&release_channel=universal&app_version=1.0.0&app_build=1&client_package=com.xuyinfang.app&company_code=xyf01"
        val request = Request.Builder().url("https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap?$query")
            .header("X-App-Code", "xuyinfang").header("X-XingDun-Client-Platform", "android")
            .header("X-XingDun-Device-ID", "fixture").build()
        val seen = mutableListOf<String>()
        val result = withTimeout(2_000) {
            routes.directory(request) {
                anonymous(it)
                assertEquals(request.url.encodedPath, it.url.encodedPath)
                assertEquals(query, it.url.encodedQuery)
                seen += it.url.host
                when (it.url.host) {
                    request.url.host -> awaitCancellation()
                    "api.jzxkgp.com" -> throw XingDunXyf01Routes.BlockPage()
                    "m-xyf01.jzxkgp.com" -> config
                    else -> error("Unexpected host")
                }
            }
        }
        assertEquals(config, result)
        assertEquals(listOf(request.url.host, "api.jzxkgp.com", "m-xyf01.jzxkgp.com"), seen)
    }

    @Test fun loginUsesOnlyEnterpriseVerifiedMobileEndpoints() = runBlocking {
        val tried = mutableListOf<String>()
        val winner = authenticationBase(api, config) {
            anonymous(it)
            assertEquals("/xyf01/prod/im/v1/config/bootstrap", it.url.encodedPath)
            assertEquals("company_code=xyf01&scope=redpacket&app_code=xuyinfang", it.url.encodedQuery)
            tried += it.url.host
            when (tried.size) {
                1 -> config.copy(appCode = "baiyu")
                2 -> config.copy(companyCode = "xyf888")
                3 -> config.copy(company = company.copy(id = 99))
                4 -> config.copy(sdkAppId = 321)
                5 -> config.copy(apiBaseUrl = "https://other.example.com")
                6 -> config.copy(company = company.copy(apiBaseUrl = "https://other.example.com"))
                else -> config
            }
        }.toHttpUrl()
        assertEquals("api-xyf01-5.jzxkgp.com", winner.host)
        assertEquals("/xyf01/prod/im/v1", winner.encodedPath)
        assertEquals(7, tried.distinct().size)
        var attempts = 0
        val denied = XingDunApiException(40312, 403, "denied")
        assertSame(denied, runCatching { authenticationBase(api, config) { attempts++; throw denied } }.exceptionOrNull())
        assertEquals(1, attempts)
    }

    @Test fun upgradeRebindsOnlyKnownHistoricAddressesAndRequiresFreshVerification() = runBlocking {
        val session = XingDunStoredSession(
            accessToken = "fixture", tokenType = "Bearer", accessExpiresAtMillis = Long.MAX_VALUE,
            companyCode = "xyf01", companyName = "", companyId = 6, apiBaseUrl = api, sdkAppId = config.sdkAppId,
            timUserId = "fixture", userSig = "fixture", userSigExpiresAtMillis = Long.MAX_VALUE, nickname = "",
        )
        for (old in listOf("https://api.xyft365.bid/prod/im/v1", "https://20261222-5.xyft365.bid/xyf01/prod/im/v1",
                "https://api-history.xyft365.bid/xyf01/prod/im/v1")) {
            val historic = config.copy(apiBaseUrl = old, company = company.copy(apiBaseUrl = old))
            val restored = routes.restoreEnterprise(historic)
            assertEquals(config, restored)
            assertEquals(session, routes.restoreSession(session.copy(apiBaseUrl = old)))
            assertEquals(old, routes.restoreSession(session.copy(apiBaseUrl = old, companyId = 7)).apiBaseUrl)
            assertEquals(old, routes.restoreEnterprise(historic.copy(appCode = "baiyu")).apiBaseUrl)
            assertEquals(old, routes.restoreEnterprise(historic.copy(sdkAppId = 321)).apiBaseUrl)
            var probes = 0
            val result = authenticationBase(api, restored) {
                anonymous(it)
                assertNotEquals(old.toHttpUrl().host, it.url.host)
                if (++probes == 1) config.copy(company = company.copy(id = 7)) else config
            }
            assertEquals(2, probes)
            assertEquals(direct, result.toHttpUrl().host)
        }
        for (bad in listOf("http://api.xyft365.bid/prod/im/v1", "https://api.xyft365.bid/prod/im/v1?x",
                "https://20261222-6.xyft365.bid/xyf01/prod/im/v1", "https://20261222-99.xyft365.bid/xyf01/prod/im/v1",
                "https://20261222-100.xyft365.bid/xyf01/prod/im/v1", "https://20260229-1.xyft365.bid/xyf01/prod/im/v1",
                "https://20261222-1.xyft365.bid.invalid/xyf01/prod/im/v1", "https://$direct/xyf01/prod/im/v1")) {
            val previous = session.copy(apiBaseUrl = bad)
            val historic = config.copy(apiBaseUrl = bad, company = company.copy(apiBaseUrl = bad))
            assertSame(historic, routes.restoreEnterprise(historic))
            assertSame(previous, routes.restoreSession(previous))
            assertFalse(routes.validSession(previous))
        }
    }

    @Test fun malformedPilotsAndReservedPrimaryCannotFallThroughToGenericLogin() = runBlocking {
        for (bad in listOf(config.copy(sdkAppId = 321), config.copy(company = company.copy(id = 7)),
                config.copy(configured = false), config.copy(appCode = "baiyu"),
                config.copy(apiBaseUrl = "https://other.example.com"))) {
            val error = runCatching { authenticationBase(api, bad) { error("unexpected probe") } }.exceptionOrNull()
            assertTrue(error is IOException)
        }
        val other = config.copy(companyCode = "other", sdkAppId = 123, apiBaseUrl = null, company = null)
        val reserved = "https://$direct/xyf01/prod/im/v1"
        assertTrue(runCatching { authenticationBase(reserved, other) { config } }.exceptionOrNull() is IOException)
        val valid = "https://other.example.com/prod/im/v1"
        assertEquals(valid, authenticationBase(valid, other) { error("unrelated pilot probe") })
        val wrong = config.copy(apiBaseUrl = valid, company = company.copy(apiBaseUrl = valid), sdkAppId = 123)
        assertFalse(routes.validPrimary(valid.toHttpUrl(), wrong))
    }

    @Test fun onlyExplicitApplication401CodesMayRefreshTheSession() {
        val gson = GsonBuilder().create()
        for (bad in listOf("{}", "<html>", "null", """{"code":401.5}""", """{"code":40312}""")) {
            assertFalse(routes.unauthorized(gson, bad))
        }
        assertTrue(routes.unauthorized(gson, """{"code":40100}"""))
        assertTrue(routes.unauthorized(gson, """{"code":"40101"}"""))
    }

    @Test fun stuckFirstTwoRoutesDoNotStallOrFloodTheRemainder() = runBlocking {
        var count = 0
        var peak = 0
        val stale = config.copy(backupDomains = listOf(
            "https://20260230-1.xyft365.bid", "https://20260101-0.xyft365.bid", "https://api.xyft365.bid",
            "https://api-test-.xyft365.bid", "https://other.example.com",
        ) + (1..5).map { "https://20260101-$it.xyft365.bid" })
        val result = withTimeout(3_000) {
            routes.business(stale, null) {
                count++; peak = maxOf(peak, count)
                try {
                    when (it.url.host) {
                        api.toHttpUrl().host, direct -> awaitCancellation()
                        "20260101-3.xyft365.bid" -> config
                        "20260101-1.xyft365.bid", "20260101-2.xyft365.bid" -> throw IOException()
                        else -> {
                            assertTrue(it.url.host.endsWith(".jzxkgp.com"))
                            delay(5)
                            throw IOException()
                        }
                    }
                } finally { count-- }
            }
        }
        assertEquals("20260101-3.xyft365.bid", result.toHttpUrl().host)
        assertEquals(3, peak)
        assertEquals(0, count)
    }

    @Test fun failedLoginRouteCoolsDownAndTrustedOlderOriginIsFourth() = runBlocking {
        val old = (1..5).map { "https://20261222-$it.xyft365.bid" }
        val available = config.copy(backupDomains = old)
        val order = mutableListOf<String>()
        val failure = runCatching {
            routes.business(available, null) { order += it.url.host; throw IOException() }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(listOf(api.toHttpUrl().host, direct, relay, "20261222-1.xyft365.bid"), order.take(4))
        assertEquals(7 + old.size, order.size)
        assertEquals(old.map { it.toHttpUrl().host }, order.filter { it.endsWith(".xyft365.bid") })
        var tick = 0L
        val timer = XingDunXyf01Routes.Cooldown { tick }
        timer.mark(api.toHttpUrl().host)
        timer.mark(direct)
        assertEquals(relay, routes.business(config, null, timer.unavailable()) { config }.toHttpUrl().host)
        tick = 30_000_000_000L
        assertEquals(api, routes.business(config, null, timer.unavailable()) { config })
    }

    @Test fun overlappingBlocksRevalidateOneReadWithoutOpeningWrites() = runBlocking {
        val timer = XingDunXyf01Routes.Cooldown { 1L }
        timer.mark(relay)
        val chooser = XingDunChatRoutes()
        val seen = mutableListOf<String>()
        val probes = mutableListOf<String>()
        val result = chooser.read(scope, { true }, { failed ->
            routes.business(config, failed, timer.unavailable(), timer) {
                anonymous(it)
                probes += it.url.host
                if (it.url.host != relay) throw XingDunXyf01Routes.BlockPage()
                config
            }.toHttpUrl().host
        }, { direct }) { host, _ ->
            timer.read(host) {
                seen += host
                if (host == direct) {
                    timer.mark(host)
                    throw XingDunXyf01Routes.BlockPage()
                }
                assertTrue(host in timer.unavailable())
                "ok"
            }
        }
        assertEquals("ok", result)
        assertEquals(listOf(direct, relay), seen)
        assertFalse(direct in probes)
        assertEquals(1, probes.count { it == relay })
        assertEquals(relay, probes.last())
        assertEquals(setOf(direct), timer.unavailable())
    }

    @Test fun heldOriginsNeverBypassIdentityCooldownOrBusinessDenials() = runBlocking {
        var now = 10L
        val timer = XingDunXyf01Routes.Cooldown { now }
        timer.mark(relay)
        val probes = mutableListOf<String>()
        suspend fun check(allowRead: Boolean, response: XingDunBootstrapConfiguration = config) =
            routes.business(config, direct, timer.unavailable(), if (allowRead) timer else null) {
                anonymous(it)
                probes += it.url.host
                if (it.url.host != relay) throw IOException()
                response
            }
        assertTrue(runCatching { check(false) }.exceptionOrNull() is IOException)
        assertFalse(relay in probes)
        val denial = XingDunApiException(40312, 403, "denied")
        assertSame(denial, runCatching {
            routes.business(config, direct, timer.unavailable(), timer) { throw denial }
        }.exceptionOrNull())
        assertTrue(runCatching { check(true, config.copy(sdkAppId = 999)) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { timer.read(relay) { error("unverified") } }.exceptionOrNull() is IOException)
        assertTrue(runCatching { check(true) }.exceptionOrNull() is IOException)
        assertEquals(1, probes.count { it == relay })
        now += 5_000_000_000L
        assertEquals(relay, check(true).toHttpUrl().host)
        assertTrue(relay in timer.unavailable())
        timer.mark(relay)
        assertTrue(runCatching { timer.read(relay) { error("stale permission") } }.exceptionOrNull() is IOException)
        assertTrue(runCatching { check(true) }.exceptionOrNull() is IOException)
        assertEquals(2, probes.count { it == relay })
        now += 30_000_000_000L
        assertEquals(relay, check(false).toHttpUrl().host)
    }

    @Test fun htmlBlockAllowsOneSafeRetryButNotAWriteOrBusinessError() = runBlocking {
        for (status in listOf(403,451)) {
            assertTrue(routes.blockPage(status, " <!DOCTYPE html>", null, null))
            assertFalse(routes.blockPage(status, """{"code":40312}""", "text/html", null))
            assertFalse(routes.blockPage(status, "<html>", "text/html", "1"))
        }
        assertFalse(routes.blockPage(429, "<html>", "text/html", null))
        val chooser = XingDunChatRoutes()
        val reads = mutableListOf<String>()
        chooser.read(scope, { true }, { failed -> assertEquals(direct, failed); relay }, { direct }) { host, _ ->
            reads += host
            if (host == direct) throw XingDunXyf01Routes.BlockPage()
        }
        assertEquals(listOf(direct, relay), reads)
        val writes = mutableListOf<String>()
        val error = runCatching {
            chooser.once(scope, { true }, { error("Expected cached choice") }) { host ->
                writes += host
                throw XingDunXyf01Routes.BlockPage()
            }
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(listOf(relay), writes)
        chooser.once(scope, { true }, { direct }) { assertEquals(direct, it) }
        val stale = runCatching { chooser.once(scope, { false }, { relay }) { writes += it } }.exceptionOrNull()
        assertTrue(stale is IOException)
        assertEquals(1, writes.size)
    }

    // Explicit opt-in only. Exercise the actual brand/version query and anonymous verification.
    @Test fun liveAndroidDirectoryAndBusinessProbes() = runBlocking {
        if (System.getenv("TEIM_ANDROID_XYF01_LIVE") != "1") return@runBlocking
        val json = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(XingDunXyf01Routes.MAX_PROBE_MS, TimeUnit.MILLISECONDS).build()
        val builder = BuildConfig.XINGDUN_API_BASE_URL.toHttpUrl().newBuilder().addPathSegments("config/bootstrap")
        XingDunClientReleaseIdentity.current().forEach { (k, v) -> builder.addQueryParameter(k, v) }
        val request = Request.Builder().url(builder.addQueryParameter("company_code", "xyf01").build())
            .header("X-App-Code", BuildConfig.XINGDUN_APP_CODE).header("X-XingDun-Client-Platform", "android").build()
        suspend fun fetch(candidate: Request, expected: String): XingDunBootstrapConfiguration {
            if (candidate.url.host != expected) throw IOException("Simulated unavailable route")
            anonymous(candidate)
            return client.newCall(candidate).executeCancellable { response ->
                assertEquals(200, response.code)
                decodeDirectoryResponse(json, response.code, response.body?.string().orEmpty()) { "Invalid enterprise response" }
            }
        }
        val failures = mutableListOf<String>()
        suspend fun check(host: String, action: suspend () -> Unit) {
            val started = System.nanoTime()
            val result = runCatching { action() }
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            println("xyf01 $host ${elapsed}ms ${result.exceptionOrNull()?.javaClass?.simpleName ?: "validated"}")
            if (result.isFailure) failures += host
        }
        var enterprise = config
        for (host in listOf("api.jzxkgp.com", "m-xyf01.jzxkgp.com")) {
            check(host) {
                enterprise = routes.directory(request) { fetch(it, host) }
                assertEquals(6, enterprise.company?.id)
                assertEquals(20046728, enterprise.sdkAppId)
                assertEquals(api, enterprise.apiBaseUrl)
            }
        }
        for (host in listOf(direct, relay)) {
            check(host) { assertEquals(host, routes.business(enterprise, null) { fetch(it, host) }.toHttpUrl().host) }
        }
        assertTrue("Failed checks: $failures", failures.isEmpty())
    }

    @Test fun pilotTransportProtectsRefreshAndPreservesDeleteMethod() {
        val transport = XingDunPasswordResetTransport(OkHttpClient())
        for ((method, path) in listOf("POST" to "auth/refreshToken", "DELETE" to "message/favorite")) {
            val original = Request.Builder().url("$api/$path").method(method, "{}".toRequestBody()).build()
            val request = transport.newCall(original).request()
            assertTrue(request.body!!.isOneShot())
            assertEquals(method, request.method)
        }
    }

    @Test fun configuredPositiveDateSuffixesMustBeVerifiedAndRespectCooldown() = runBlocking {
        val allowed = listOf("6", "99", "100", "1".repeat(54)).map { "20261222-$it.xyft365.bid" }
        val rejected = listOf("20261222-0", "20261222-01", "20261222--1", "20260229-6",
            "20261222-${"1".repeat(55)}").map { "$it.xyft365.bid" }
        val available = config.copy(backupDomains = (rejected + allowed).map { "https://$it" })
        val held = XingDunXyf01Routes.Cooldown { 1L }
        for (target in allowed) {
            val selected = routes.business(available, null, held.unavailable()) { probe ->
                anonymous(probe)
                assertTrue(routes.isTransport(probe.url))
                assertFalse(probe.url.host in rejected || probe.url.host in held.unavailable())
                if (probe.url.host != target) throw IOException()
                available
            }
            assertEquals(target, selected.toHttpUrl().host)
            held.mark(target)
        }
    }

    @Test fun everyTrustedAliasIsTriedOnceBeforeFailureAndTheLastCanWin() = runBlocking {
        val extras = (1..92).map { "20261226-$it.xyft365.bid" }
        val available = config.copy(backupDomains = extras.map { "https://$it" } + listOf(
            null, "https://${extras.first()}", "https://20261331-5.xyft365.bid",
            "https://api-test.xyft365.bid.evil.test", "https://user@api-test.xyft365.bid",
            "http://api-other.xyft365.bid", "https://api-bad.xyft365.bid/path",
        ))
        val expected = setOf(api.toHttpUrl().host, "t-xyf01.jzxkgp.com") +
            (1..5).map { "api-xyf01-$it.jzxkgp.com" } + extras
        for (lastWorks in listOf(false, true)) {
            val seen = mutableListOf<String>()
            val result = runCatching {
                routes.business(available, null) { request ->
                    anonymous(request)
                    assertEquals("/xyf01/prod/im/v1/config/bootstrap", request.url.encodedPath)
                    assertEquals(setOf("company_code", "scope", "app_code"), request.url.queryParameterNames)
                    seen += request.url.host
                    if (request.url.host == extras.last() && lastWorks) available
                    else if (request.url.host == extras.first()) available.copy(companyCode = "xyf02")
                    else throw XingDunXyf01Routes.BlockPage()
                }
            }
            assertEquals(expected.size, seen.size)
            assertEquals(expected, seen.toSet())
            if (lastWorks) assertEquals(extras.last(), result.getOrThrow().toHttpUrl().host)
            else assertTrue(result.exceptionOrNull() is IOException)
        }
    }

    @Test fun directoryCancelsLosersAndRejectsABusinessDenialImmediately() = runBlocking {
        val request = Request.Builder().url("https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap" +
            "?app=xuyinfang&client_platform=android&company_code=xyf01")
            .header("X-App-Code", "xuyinfang").header("X-XingDun-Client-Platform", "android")
            .header("X-Device-Id", "local").build()
        val cancelled = mutableListOf<String>()
        val result = withTimeout(2_000) {
            routes.directory(request) { probe ->
                anonymous(probe)
                if (probe.url.host != "m-xyf01.jzxkgp.com") {
                    try { awaitCancellation() } finally { cancelled += probe.url.host }
                }
                config
            }
        }
        assertEquals(config, result)
        assertEquals(setOf(request.url.host, "api.jzxkgp.com"), cancelled.toSet())
        var calls = 0
        val denial = XingDunApiException(403, 403, "denied")
        val failure = runCatching { routes.directory(request) { calls++; throw denial } }.exceptionOrNull()
        assertSame(denial, failure)
        assertEquals(1, calls)
    }

    @Test fun slowRelayAndLongerSelectionDoNotExhaustTheAuthenticatedReadBudget() = runBlocking {
        val seen = mutableListOf<String>()
        var active = 0
        var peak = 0
        val result = withTimeout(11_000) {
            XingDunChatRoutes().read(scope, { true }, { error("Unexpected retry") }, select = {
                authenticationBase(api, config) { request ->
                    anonymous(request)
                    peak = maxOf(peak, ++active)
                    try {
                        if (request.url.host != relay) {
                            delay(320)
                            throw IOException("unavailable")
                        }
                        delay(7_100)
                        config
                    } finally { active-- }
                }.toHttpUrl().host
            }) { host, _ ->
                seen += host
                delay(1_000)
                host
            }
        }
        assertEquals(relay, result)
        assertEquals(listOf(relay), seen)
        assertEquals(3, peak)
        assertEquals(0, active)
    }

    @Test fun queuedSlowLastDirectCanWinAfterTenSecondsWithoutReplayingAWrite() = runBlocking {
        val extra = (1..13).map { "https://api-queue-$it.xyft365.bid" }
        val last = extra.last().toHttpUrl().host
        val available = config.copy(backupDomains = extra)
        val probes = mutableSetOf<String>()
        val writes = mutableListOf<String>()
        val failure = runCatching {
            withTimeout(16_000) {
                XingDunChatRoutes().once(scope, { true }, select = {
                    authenticationBase(api, available) { request ->
                        anonymous(request)
                        assertTrue(probes.add(request.url.host))
                        if (request.url.host != last) {
                            delay(1_200)
                            throw IOException("unavailable")
                        }
                        delay(4_000)
                        available
                    }.toHttpUrl().host
                }) { host ->
                    writes += host
                    throw XingDunXyf01Routes.BlockPage()
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is XingDunXyf01Routes.BlockPage)
        assertEquals(20, probes.size)
        assertEquals(listOf(last), writes)
    }

    @Test fun onlyExhaustedAnonymousCallsCanUseOneLastBatchAfterEveryOtherHostFailed() = runBlocking {
        val attempts = mutableListOf<String>()
        val selected = withTimeout(12_000) {
            routes.business(config, null) { request ->
                anonymous(request)
                val host = request.url.host
                attempts += host
                if (host == relay && attempts.count { it == relay } == 1) awaitCancellation()
                if (host == direct) throw java.net.SocketTimeoutException("Early transport failure")
                if (host != relay) throw XingDunXyf01Routes.BlockPage()
                config
            }
        }
        assertEquals(relay, selected.toHttpUrl().host)
        assertEquals(7, attempts.take(7).toSet().size)
        assertEquals(listOf(relay), attempts.drop(7))
    }
}
