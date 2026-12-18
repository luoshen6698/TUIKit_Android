package io.trtc.tuikit.chat.demo.xingdun.network

import java.io.IOException
import kotlinx.coroutines.runBlocking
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
            url to XingDunApiException(null, 429, "limit"), url to XingDunApiException(50123, 503, "business"),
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
    private val lines = listOf("https://a.example.org", "https://b.example.org")
    private val tenant = XingDunBootstrapConfiguration(
        configured = true, companyCode = "666888", backupDomains = lines)
    private val tenantBase = "https://tenant.example.org/prod/im/v1"

    @Test fun startupUsesOrderedDirectoryRoutesIncludingExplicitRemoval() = runBlocking {
        val seen = mutableListOf<String>()
        val result = fetchEnterprise(request(url.substringBefore('?')), lines) {
            seen.add(it.url.host)
            if (seen.size < 3) throw IOException()
            it.url.encodedPath
        }
        assertEquals("/prod/im/v1/config/bootstrap", result)
        assertEquals(listOf("api.xuyinfang365.bid", "a.example.org", "b.example.org"), seen)
        seen.clear()
        runCatching { fetchEnterprise<Unit>(request(url), emptyList()) { seen.add(it.url.host); throw IOException() } }
        assertEquals(listOf("api.xuyinfang365.bid"), seen)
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
        assertEquals(1, reads)
        assertEquals(1, writes)
        for (error in listOf(XingDunApiException(40310, 403, "disabled"),
            XingDunApiException(null, 429, "limit"), java.util.concurrent.CancellationException())) {
            reads = 0
            val denied = runCatching { authenticationBase(tenantBase, tenant) { reads++; throw error } }
            assertSame(error, denied.exceptionOrNull())
            assertEquals(1, reads)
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
        val wire = com.google.gson.GsonBuilder().setFieldNamingPolicy(
            com.google.gson.FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()
        val config = wire.fromJson("""{"backup_domains":["https://a.example.org","https://b.example.org"],
            "central_backup_domains":[]}""", XingDunBootstrapConfiguration::class.java)
        val store = com.google.gson.Gson()
        val restored = store.fromJson(store.toJson(config), XingDunBootstrapConfiguration::class.java)
        assertEquals(lines, restored.backupDomains)
        assertEquals(emptyList<String>(), restored.centralBackupDomains)
    }

    @Test fun limitsAttemptsToPrimaryAndFiveDistinctBackups() = runBlocking {
        val hosts = mutableListOf<String>()
        val configured = (1..7).map { "https://backup$it.example.org" }
        val error = runCatching {
            fetchEnterprise<Unit>(request(url), configured) { hosts.add(it.url.host); throw IOException() }
        }
        assertTrue(error.exceptionOrNull() is IOException)
        assertEquals(listOf("api.xuyinfang365.bid") + (1..5).map { "backup$it.example.org" }, hosts)
    }

    @Test fun sessionKeepsOnlyTheCurrentlyAuthorizedRouteAndPrefix() {
        val active = "https://b.example.org/prod/im/v1"
        assertEquals(active, retainedSessionRoute(tenantBase, active, lines))
        assertEquals(tenantBase, retainedSessionRoute(tenantBase, active, emptyList()))
        assertEquals(tenantBase, retainedSessionRoute(tenantBase, active, lines.take(1)))
        assertEquals(tenantBase, retainedSessionRoute(tenantBase, active.replace("prod", "other"), lines))
    }
}
