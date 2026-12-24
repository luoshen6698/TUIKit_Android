package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import java.io.IOException
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class XingDunEnterpriseFallbackTest {
    @Test fun gatewayUsesIpv4BeforeStalledDualStackButPreservesIpv6Only() {
        val v4 = java.net.InetAddress.getByName("192.0.2.1")
        val v6 = java.net.InetAddress.getByName("2001:db8::1")
        var addresses = listOf(v6, v4)
        val dns = TenantEdgeDns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = addresses
        })
        assertEquals(listOf(v4, v6), dns.lookup(GW_158))
        assertEquals(addresses, dns.lookup("api.xyf158158.bid"))
        addresses = listOf(v6)
        assertEquals(addresses, dns.lookup(GW_158))
    }

    @Test fun alternateEdgeStaysWithinGatewayDns() {
        val first = java.net.InetAddress.getByName("192.0.2.1")
        val second = java.net.InetAddress.getByName("192.0.2.2")
        val dns = TenantEdgeDns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = listOf(first, second)
        })
        dns.primaryAddress = first
        assertEquals(listOf(second, first), dns.lookup(GW_158))
        assertEquals(listOf(first, second), dns.lookup("api.xyf158158.bid"))
    }

    @Test fun tenant158OnlySelectsVerifiedRouteBeforePosting() = runBlocking {
        val config = XingDunBootstrapConfiguration(companyCode = "158158", configured = true)
        val seen = mutableListOf<String>()
        val gateway = authenticationBase(API_158, config) {
            assertEquals("GET", it.method)
            assertNull(it.header("Authorization"))
            assertEquals("android", it.header("X-XingDun-Client-Platform"))
            seen.add(it.url.host)
            if (seen.size == 1) throw java.net.SocketTimeoutException()
            config
        }
        assertEquals(listOf("api.xyf158158.bid", GW_158), seen)
        assertEquals("https://gw.xyf158158.bid/prod/im/v1", gateway)
        assertEquals(gateway, retainedSessionRoute(API_158, gateway, emptyList()))
        assertEquals(API_158, authenticationBase(API_158, config) { config })
        assertTrue(runCatching { authenticationBase(API_158, config) { tenant } }.exceptionOrNull() is IOException)
        assertTrue(runCatching { authenticationBase(API_158, tenant) { error("wrong tenant") } }.exceptionOrNull() is IOException)
    }

    private val url = "https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap?company_code=666888&release_channel=universal"
    private fun request(address: String) = Request.Builder().url(address).header("Cache-Control", "no-cache").build()

    private val directoryHosts = listOf(
        "api.xuyinfang365.bid", "api.xyf365.bid", "api-1.xyf365.bid", "api-2.xyf365.bid", "api-3.xyf365.bid"
    )
    private val wire = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()

    @Test fun directoryGatewayResponsesAdvanceButValidStartupAndRejectionsStop() = runBlocking {
        for ((status, payload) in listOf(
            200 to "", 200 to "<html>", 200 to """{"code":200,"data":null}""",
            200 to """{"code":0,"data":{}}""", 204 to "", 302 to "", 403 to "<html>",
            404 to "", 408 to "", 451 to "", 502 to """{"code":"proxy_error"}""",
            408 to """{"code":408}""", 503 to """{"code":503}"""
        )) {
            var count = 0
            val response = fetchEnterprise(request(url)) {
                if (++count == 1) decodeDirectoryResponse(wire, status, payload) { "invalid" }
                else decodeDirectoryResponse(wire, 200, """{"code":200,"data":{"configured":false,"mode":"enterprise"}}""") { "invalid" }
            }
            assertEquals(2, count)
            assertFalse(response.configured)
            assertEquals("enterprise", response.mode)
        }
        for ((status, businessCode) in listOf(200 to 40001, 403 to 40001, 503 to 50123, 429 to null)) {
            var count = 0
            val result = runCatching {
                fetchEnterprise(request(url)) {
                    count++
                    val payload = if (businessCode == null) "" else """{"code":$businessCode,"message":"denied","data":"invalid"}"""
                    decodeDirectoryResponse(wire, status, payload) { "fallback" }
                }
            }
            val error = result.exceptionOrNull() as XingDunApiException
            assertEquals(businessCode, error.businessCode)
            assertEquals(if (status == 429) "fallback" else "denied", error.message)
            assertEquals(1, count)
        }
    }

    @Test fun builtInDirectoryRoutesSurviveOldAndEmptyCachesAndStopOnSuccess() = runBlocking {
        val caches = listOf(null, emptyList(), listOf("https://api.xyf365.bid"), listOf("https://other.example.org"))
        for (cache in caches) for (success in directoryHosts) {
            val seen = mutableListOf<String>()
            val result = fetchEnterprise(request(url), cache) {
                seen.add(it.url.host)
                assertEquals(url.replace(CENTRAL_HOST, it.url.host), it.url.toString())
                assertEquals("no-cache", it.header("Cache-Control"))
                if (it.url.host != success) throw IOException()
                it.url.host
            }
            assertEquals(success, result)
            assertEquals(directoryHosts.take(directoryHosts.indexOf(success) + 1), seen)
        }
    }

    @Test fun transportAndGatewayFailuresAdvanceToTheOriginalBackup() = runBlocking {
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
            url to XingDunApiException(null, 429, "limit"), url to XingDunApiException(50123, 503, "business"),
            url.replace("xuyinfang365.bid", "example.org") to IOException(),
            url to java.util.concurrent.CancellationException())) {
            var count = 0
            val failure = runCatching { fetchEnterprise<Unit>(request(address)) { count++; throw error } }
            assertSame(error, failure.exceptionOrNull())
            assertEquals(1, count)
        }
    }

    @Test fun stopsAtBusinessErrorRateLimitOrCancellationOnNumberedBackup() = runBlocking {
        for (failure in listOf(XingDunApiException(40001, 200, "invalid"),
            XingDunApiException(null, 429, "limit"), java.util.concurrent.CancellationException())) {
            val seen = mutableListOf<String>()
            val result = runCatching {
                fetchEnterprise<Unit>(request(url)) {
                    seen.add(it.url.host)
                    if (it.url.host == "api-2.xyf365.bid") throw failure
                    throw IOException()
                }
            }
            assertSame(failure, result.exceptionOrNull())
            assertEquals(directoryHosts.take(4), seen)
        }
    }

    @Test fun dailyRouteUsesBeijingDateAtLastAttemptEvenAcrossMidnight() {
        var time = Instant.parse("2026-12-18T15:59:59Z")
        var clockReads = 0
        val routes = directoryRoutes(request(url), null) { clockReads++; Date.from(time) }
        val attempts = routes.iterator()
        directoryHosts.forEach { assertEquals(it, attempts.next().host) }
        assertEquals(0, clockReads)
        assertEquals("api-20261218.xyf365.bid", routes.last().host)
        time = time.plusSeconds(1)
        assertEquals(url.replace(CENTRAL_HOST, "api-20261219.xyf365.bid"), attempts.next().toString())
        assertFalse(attempts.hasNext())
        time = Instant.parse("2026-12-31T16:00:00Z")
        assertEquals("api-20270101.xyf365.bid", routes.last().host)
    }

    @Test fun readsDailyRouteAfterAllOtherRoutesFailAndStartsFreshNextTime() = runBlocking {
        val seen = mutableListOf<String>()
        val result = fetchEnterprise(request(url), emptyList()) {
            seen.add(it.url.host)
            if (it.url.host in directoryHosts) throw java.net.SocketTimeoutException()
            assertEquals("no-cache", it.header("Cache-Control"))
            assertEquals(url.replace(CENTRAL_HOST, it.url.host), it.url.toString())
            it.url.host
        }
        assertTrue(result.matches(Regex("api-[0-9]{8}\\.xyf365\\.bid")))
        assertEquals(directoryHosts + result, seen)
        assertEquals(CENTRAL_HOST, fetchEnterprise(request(url)) { it.url.host })
    }

    @Test fun directoryBackupsExcludeWritesCredentialsAndOtherOperations() = runBlocking {
        val base = request(url)
        for (single in listOf(
            base.newBuilder().delete().build(),
            base.newBuilder().header("Authorization", "test").build(),
            base.newBuilder().header("Cookie", "test").build(),
            request(url.replace("config/bootstrap", "version/check")),
            request(url.replace("https://", "http://")),
            request(url.replace(CENTRAL_HOST, "$CENTRAL_HOST:8443"))
        )) {
            var count = 0
            val failure = runCatching { fetchEnterprise<Unit>(single, lines) { count++; throw IOException() } }
            assertTrue(failure.exceptionOrNull() is IOException)
            assertEquals(1, count)
        }
        val centralBase = url.substringBefore("/config/bootstrap").toHttpUrl()
        assertEquals(directoryHosts.take(2), endpointCandidates(centralBase, null).map { it.host })
        assertEquals(listOf(centralBase), endpointCandidates(centralBase, emptyList()))
    }
    private val lines = listOf("https://a.example.org", "https://b.example.org")
    private val tenant = XingDunBootstrapConfiguration(
        configured = true, companyCode = "666888", backupDomains = lines)
    private val tenantBase = "https://tenant.example.org/prod/im/v1"

    @Test fun startupHonorsExtraRoutesAfterFixedBackupsAndRespectsTheirRemoval() = runBlocking {
        val seen = mutableListOf<String>()
        val result = fetchEnterprise(request(url.substringBefore('?')), lines) {
            seen.add(it.url.host)
            if (it.url.host != "b.example.org") throw IOException()
            it.url.encodedPath
        }
        assertEquals("/prod/im/v1/config/bootstrap", result)
        assertEquals(directoryHosts + listOf("a.example.org", "b.example.org"), seen)
        seen.clear()
        runCatching { fetchEnterprise<Unit>(request(url), emptyList()) { seen.add(it.url.host); throw IOException() } }
        assertEquals(directoryHosts, seen.dropLast(1))
        assertTrue(seen.last().matches(Regex("api-[0-9]{8}\\.xyf365\\.bid")))
    }

    @Test fun probeNeverCarriesCredentialsAndRejectsAnotherTenant() = runBlocking {
        val seen = mutableListOf<String>()
        val target = authenticationBase(tenantBase, tenant) {
            seen.add(it.url.host)
            assertEquals("GET", it.method)
            assertEquals(null, it.body)
            assertEquals(setOf("Cache-Control"), it.headers.names())
            assertEquals("666888", it.url.queryParameter("company_code"))
            assertEquals("registration_ip_limit", it.url.queryParameter("scope"))
            when (seen.size) {
                1 -> throw IOException()
                2 -> tenant.copy(companyCode = "other")
                else -> tenant
            }
        }
        assertEquals(listOf("tenant.example.org", "a.example.org", "b.example.org"), seen)
        assertEquals("https://b.example.org/prod/im/v1", target)
    }

    @Test fun neverReplaysAnUncertainWriteOrARejectedProbe() = runBlocking {
        var reads = 0
        var writes = 0
        val lost = IOException("unknown outcome")
        val failure = runCatching {
            authenticationBase(tenantBase, tenant) { reads++; tenant }
            writes++
            throw lost
        }
        assertSame(lost, failure.exceptionOrNull())
        assertEquals(1 + lines.size, reads)
        assertEquals(1, writes)
        for (error in listOf(XingDunApiException(40310, 403, "disabled"),
            XingDunApiException(null, 204, "empty"), XingDunApiException(503, 503, "unavailable"),
            XingDunApiException(null, 429, "limit"), java.util.concurrent.CancellationException())) {
            reads = 0
            val denied = runCatching { authenticationBase(tenantBase, tenant) { reads++; throw error } }
            if (error is java.util.concurrent.CancellationException) {
                assertTrue(denied.exceptionOrNull() is java.util.concurrent.CancellationException)
            } else assertSame(error, denied.exceptionOrNull())
            assertEquals(1 + lines.size, reads)
        }
    }

    @Test fun failedRoutesAreExhaustedOnceAndNeverBorrowedFromCentral() = runBlocking {
        val routes = listOf("http://bad.org", "https://a.example.org/", "https://a.example.org", "https://a.example.org",
            "https://tenant.example.org", "https://127.0.0.1", "https://bad.org:8443", null,
            "https://user@bad.org", "https://private.local", "https://bad.org/path", "https://b.example.org")
        val seen = mutableListOf<String>()
        val failure = runCatching {
            authenticationBase(tenantBase, tenant.copy(backupDomains = routes)) {
                seen.add(it.url.host)
                throw IOException(it.url.host)
            }
        }
        assertEquals("b.example.org", failure.exceptionOrNull()?.message)
        assertEquals(listOf("tenant.example.org", "a.example.org", "b.example.org"), seen)
        assertEquals(tenantBase, authenticationBase(tenantBase, tenant.copy(
            backupDomains = null, centralBackupDomains = lines)) { error("wrong tenant") })
    }

    @Test fun networkAndEncryptedStoreRoundTripPreservesOrderAndEmptyList() {
        val config = wire.fromJson("""{"backup_domains":["https://a.example.org","https://b.example.org"],
            "central_backup_domains":[]}""", XingDunBootstrapConfiguration::class.java)
        val store = com.google.gson.Gson()
        val restored = store.fromJson(store.toJson(config), XingDunBootstrapConfiguration::class.java)
        assertEquals(lines, restored.backupDomains)
        assertEquals(emptyList<String>(), restored.centralBackupDomains)
    }

    @Test fun capsExtraRoutesAfterFilteringDuplicatesAndCachedDatesAndReturnsFinalError() = runBlocking {
        val hosts = mutableListOf<String>()
        val configured = listOf(
            "https://api-20261209.xyf365.bid", "https://api-3.xyf365.bid", "https://api.xyf365.bid",
            "https://$CENTRAL_HOST", "https://backup1.example.org", "http://unsafe.example.org",
            "https://private.local", null
        ) + (1..7).map { "https://backup$it.example.org" }
        val error = runCatching {
            fetchEnterprise<Unit>(request(url), configured) { hosts.add(it.url.host); throw IOException(it.url.host) }
        }
        assertTrue(error.exceptionOrNull() is IOException)
        assertEquals(directoryHosts + (1..5).map { "backup$it.example.org" }, hosts.dropLast(1))
        assertTrue(hosts.last().matches(Regex("api-[0-9]{8}\\.xyf365\\.bid")))
        assertEquals(hosts.last(), error.exceptionOrNull()?.message)
    }

    @Test fun sessionKeepsOnlyTheCurrentlyAuthorizedRouteAndPrefix() {
        val active = "https://b.example.org/prod/im/v1"
        assertEquals(active, retainedSessionRoute(tenantBase, active, lines))
        assertEquals(tenantBase, retainedSessionRoute(tenantBase, active, emptyList()))
        assertEquals(tenantBase, retainedSessionRoute(tenantBase, active, lines.take(1)))
        assertEquals(tenantBase, retainedSessionRoute(tenantBase, active.replace("prod", "other"), lines))
    }
}
