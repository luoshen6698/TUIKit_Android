package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import io.trtc.tuikit.chat.app.BuildConfig
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

private val inventory = mapOf(
    "xyf01" to (6 to "xyft365.bid"),
    "xyf888" to (7 to "xyf888.bid"),
    "XT8899" to (8 to "xt8899.bid"),
    "666888" to (9 to "xyf666888.bid"),
    "158158" to (10 to "xyf158158.bid"),
)

internal fun tenantFixture(code: String): XingDunBootstrapConfiguration {
    val (id, domain) = inventory.getValue(code)
    val base = if (code == "xyf01") "https://api.xuyinfang365.bid/xyf01/prod/im/v1" else "https://api.$domain/prod/im/v1"
    return XingDunBootstrapConfiguration(appCode = "xuyinfang", configured = true, companyCode = code,
        imProvider = "tencent", sdkAppId = 20046728, apiBaseUrl = base,
        company = XingDunCompany(id = id, code = code, apiBaseUrl = base))
}

class XingDunTenantRoutesTest {
    private val enabled = BuildConfig.XINGDUN_APP_CODE == "xuyinfang"
    private val routes = XingDunXyf01Routes

    private fun request(query: String) =
        Request.Builder().url("https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap?app=xuyinfang&client_platform=android&$query")
            .header("X-App-Code", "xuyinfang").header("X-XingDun-Client-Platform", "android").build()

    @Test fun onlyTheRequestedEnterpriseCanWinDiscoveryEvenWhenAnotherTenantIsValid() = runBlocking {
        for ((code, pair) in inventory) {
            val config = tenantFixture(code)
            val other = tenantFixture(if (code == "xyf01") "XT8899" else "xyf01")
            val key = code.lowercase()
            val lookup = request("company_code=$key")
            assertEquals(enabled, routes.isDirectory(lookup))
            assertEquals(enabled, routes.isDirectory(request("domain=api.${pair.second}")))
            assertEquals(enabled, routes.applies(config))
            if (!enabled) continue
            val seen = mutableListOf<String>()
            val target = if (code == "158158") "api-1.jzxkgp.com" else "m-$key.jzxkgp.com"
            val winner = routes.directory(lookup) {
                assertEquals(code, it.url.queryParameter("company_code"))
                assertNull(it.header("Authorization"))
                seen += it.url.host
                if (it.url.host == target) config else other
            }
            assertEquals(config, winner)
            assertEquals(listOf("api.xuyinfang365.bid", "api.jzxkgp.com", target), seen)
            for (bad in listOf(config.copy(company = other.company), config.copy(sdkAppId = 0),
                    config.copy(appCode = "baiyu"), config.copy(apiBaseUrl = other.apiBaseUrl))) {
                assertFalse(routes.validPrimary(config.apiBaseUrl!!.toHttpUrl(), bad))
                assertTrue(runCatching { routes.business(bad, null) { error("untrusted") } }.exceptionOrNull() is IOException)
            }
        }
    }

    @Test fun businessRouteExhaustionAndRelayAreBoundToOneHostAndExactPrefix() = runBlocking {
        for ((code, pair) in inventory) {
            val domain = pair.second
            val key = code.lowercase()
            val alias = "20261223-1.$domain"
            val extra = "api-9.$domain"
            val relay = "t-$key.jzxkgp.com"
            val otherKey = if (code == "xyf01") "xt8899" else "xyf01"
            val foreign = "t-$otherKey.jzxkgp.com"
            val config = tenantFixture(code).copy(backupDomains = listOf(
                "https://$alias", "https://$extra", "https://$foreign", "https://$relay",
                "https://gw.example.org", "https://api-1.$domain.evil.org", "https://api-$key-6.jzxkgp.com",
            ))
            val original = config.apiBaseUrl!!.toHttpUrl()
            val expected = mutableSetOf(original.host, alias, extra, relay)
            if (code == "158158") expected.add(GW_158)
            else (1..5).forEach { expected.add("api-$key-$it.jzxkgp.com") }
            val source = "$original/message/c2cPeerState?a=1%2F2".toHttpUrl()
            assertTrue(runCatching { routes.route(source, key, foreign) }.exceptionOrNull() is IOException)
            if (!enabled) {
                assertFalse(routes.isTransport("https://$relay/$code/prod/im/v1/auth/login".toHttpUrl()))
                continue
            }
            val seen = mutableListOf<String>()
            val failure = runCatching {
                authenticationBase(original.toString(), config) {
                    val host = it.url.host
                    seen += host
                    val path = if (host.endsWith(".jzxkgp.com")) "/$code/prod/im/v1" else original.encodedPath
                    assertEquals("$path/config/bootstrap", it.url.encodedPath)
                    assertEquals(code, it.url.queryParameter("company_code"))
                    assertNull(it.header("Authorization"))
                    assertTrue(routes.isTransport(it.url))
                    assertEquals("https://$host$path/message/c2cPeerState?a=1%2F2", routes.route(source, key, host).toString())
                    if (host == relay) tenantFixture(inventory.keys.first { candidate -> candidate != code })
                    else throw XingDunXyf01Routes.BlockPage()
                }
            }
            assertTrue(failure.exceptionOrNull() is IOException)
            assertEquals(expected, seen.toSet())
            assertEquals(expected.size, seen.size)
            val chosen = authenticationBase(original.toString(), config) {
                if (it.url.host != relay) throw XingDunXyf01Routes.BlockPage()
                config
            }
            assertEquals("https://$relay/$code/prod/im/v1", chosen)
            assertFalse(routes.isTransport("https://$relay/prod/im/v1/auth/login".toHttpUrl()))
            assertFalse(routes.isTransport("https://$foreign/$code/prod/im/v1/auth/login".toHttpUrl()))
        }
    }

    @Test fun withdrawn158OriginsCannotReturnThroughDiscoveryBackupsOrCachedRoutes() = runBlocking {
        if (!enabled) return@runBlocking
        val withdrawn = listOf("m-158158.jzxkgp.com") + (1..5).map { "api-158158-$it.jzxkgp.com" }
        val shared = setOf("api.jzxkgp.com") + (1..3).map { "api-$it.jzxkgp.com" }
        for (query in listOf("company_code=158158", "domain=api.xyf158158.bid")) {
            val tried = mutableListOf<String>()
            val error = runCatching {
                routes.directory(request(query)) {
                    tried += it.url.host
                    throw IOException("Offline")
                }
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals(shared, tried.filter(routes::reserved).toSet())
        }
        val enterprise = tenantFixture("158158").copy(backupDomains = withdrawn.map { "https://$it" })
        val source = "$API_158/auth/login".toHttpUrl()
        for (host in withdrawn) {
            assertFalse(routes.isTransport("https://$host/158158/prod/im/v1/auth/login".toHttpUrl()))
            assertTrue(runCatching { routes.route(source, "158158", host) }.exceptionOrNull() is IOException)
        }
        val tried = mutableListOf<String>()
        val failure = runCatching {
            routes.business(enterprise, null) {
                tried += it.url.host
                throw IOException("Offline")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(setOf(source.host, GW_158, "t-158158.jzxkgp.com"), tried.toSet())
    }

    @Test fun sessionsRetainTheirOwnIdentityAcrossUpgradeFromOldHosts() {
        if (!enabled) return
        for ((code, pair) in inventory) {
            val base = tenantFixture(code).apiBaseUrl!!
            val current = XingDunStoredSession(
                accessToken = "fixture", tokenType = "Bearer", accessExpiresAtMillis = Long.MAX_VALUE,
                companyCode = code.lowercase(), companyName = "", companyId = pair.first, apiBaseUrl = base,
                sdkAppId = 20046728, timUserId = "fixture", userSig = "fixture", userSigExpiresAtMillis = Long.MAX_VALUE, nickname = "",
            )
            val hosts = mutableListOf("api-1.${pair.second}", "20261223-3.${pair.second}")
            if (code == "158158") hosts.add(GW_158)
            for (old in hosts) {
                val previous = current.copy(apiBaseUrl = "https://$old${base.toHttpUrl().encodedPath}")
                assertEquals(current, routes.restoreSession(previous))
                assertTrue(routes.validSession(current))
                assertFalse(routes.validSession(previous.copy(companyId = 999)))
            }
            val misplaced = current.copy(apiBaseUrl = "https://t-${code.lowercase()}.jzxkgp.com/$code/prod/im/v1")
            assertSame(misplaced, routes.restoreSession(misplaced))
            assertFalse(routes.validSession(misplaced))
        }
    }

    // Opt in explicitly. Force a single host per attempt, sending only anonymous public metadata requests.
    @Test fun liveTenantBootstrap() = runBlocking {
        val mode = System.getenv("TEIM_ANDROID_TENANT_LIVE") ?: return@runBlocking
        if (!enabled || mode !in listOf("original", "enrolled")) return@runBlocking
        val json = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(XingDunXyf01Routes.MAX_PROBE_MS, TimeUnit.MILLISECONDS).build()
        val failed = mutableListOf<String>()
        for ((code, pair) in inventory) {
            val key = code.lowercase()
            val builder = BuildConfig.XINGDUN_API_BASE_URL.toHttpUrl().newBuilder().addPathSegments("config/bootstrap")
            XingDunClientReleaseIdentity.current().forEach { (k, v) -> builder.addQueryParameter(k, v) }
            val lookup = Request.Builder().url(builder.addQueryParameter("company_code", key).build())
                .header("X-App-Code", "xuyinfang").header("X-XingDun-Client-Platform", "android").build()
            val entry = when {
                mode == "original" -> lookup.url.host
                code == "158158" -> "api.jzxkgp.com"
                else -> "m-$key.jzxkgp.com"
            }
            val hosts = if (mode == "original") listOf(tenantFixture(code).apiBaseUrl!!.toHttpUrl().host)
                else if (code == "158158") listOf("t-158158.jzxkgp.com")
                else listOf("api-$key-1.jzxkgp.com", "t-$key.jzxkgp.com")
            suspend fun fetch(candidate: Request, expected: String): XingDunBootstrapConfiguration {
                if (candidate.url.host != expected) throw IOException("Simulated unavailable route")
                assertEquals(setOf("Cache-Control", "Accept", "X-XingDun-Client-Platform", "X-App-Code"), candidate.headers.names())
                return client.newCall(candidate).executeCancellable { response ->
                    assertEquals(200, response.code)
                    decodeDirectoryResponse(json, response.code, response.body?.string().orEmpty()) { "Invalid bootstrap" }
                }
            }
            val found = runCatching { routes.directory(lookup) { fetch(it, entry) } }.getOrNull()
            println("$code $entry verified=${found?.company?.id == pair.first}")
            if (found == null) failed += entry
            for (host in hosts) {
                val verified = runCatching {
                    routes.business(found ?: tenantFixture(code), null) { fetch(it, host) }.toHttpUrl().host == host
                }.getOrDefault(false)
                println("$code $host verified=$verified")
                if (!verified) failed += host
            }
        }
        assertTrue("Failed checks: $failed", failed.isEmpty())
    }
}
