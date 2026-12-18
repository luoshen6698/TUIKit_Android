package io.trtc.tuikit.chat.demo.xingdun.network

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import okhttp3.Dns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal const val CENTRAL_HOST = "api.xuyinfang365.bid"
private val bundledOrigins = listOf("https://api.xyf365.bid")
private val nonPublicTlds = setOf("local", "localhost", "internal", "invalid", "test", "example", "onion")
private val publicOrigin = Regex("https://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")

internal const val API_158 = "https://api.xyf158158.bid/prod/im/v1"
internal const val GW_158 = "gw.xyf158158.bid"

// Both names may share CDN edges. Prefer a different address from the primary's
// last connection attempt, without ever adding addresses outside gateway DNS.
internal class TenantEdgeDns(private val system: Dns = Dns.SYSTEM) : Dns {
    @Volatile var primaryAddress: InetAddress? = null

    override fun lookup(hostname: String): List<InetAddress> {
        val resolved = system.lookup(hostname)
        val previous = primaryAddress
        if (hostname != GW_158) return resolved
        // Some dual-stack networks advertise unreachable AAAA records. Keep IPv6
        // available for IPv6-only networks and as fallback after the A records.
        return resolved.sortedWith(compareBy<InetAddress> { it !is Inet4Address }.thenBy { it == previous })
    }
}

// Only replace the host. Never accept paths, ports, credentials, IPs or arbitrary URL schemes.
internal fun endpointCandidates(primary: HttpUrl, origins: List<String?>?): List<HttpUrl> {
    if (!primary.isHttps || primary.port != 443) return listOf(primary)
    val configured = when {
        primary.toString() == API_158 -> listOf("https://$GW_158")
        origins != null -> origins
        primary.host == CENTRAL_HOST -> bundledOrigins
        else -> emptyList()
    }
    return listOf(primary) + configured.filterNotNull().filter {
        it.length <= 261 && publicOrigin.matches(it) && it.substringAfterLast('.') !in nonPublicTlds
    }
        .map { it.toHttpUrl().host }.distinct().filterNot { it == primary.host }.take(5)
        .map { primary.newBuilder().host(it).build() }
}

// Refreshing feature flags must neither discard a working route nor retain a removed host.
internal fun retainedSessionRoute(primary: String, active: String, origins: List<String?>?): String =
    endpointCandidates(primary.toHttpUrl(), origins).firstOrNull { it.toString() == active }?.toString() ?: primary

private fun Exception.isRouteFailure() = this is IOException || (this is XingDunApiException &&
    businessCode == null && (httpStatus in 500..599 || httpStatus in 300..399 ||
        httpStatus in listOf(200, 403, 404, 408, 451)))

private suspend fun <T> attemptRoutes(routes: List<HttpUrl>, read: suspend (HttpUrl) -> T): T {
    for ((index, route) in routes.withIndex()) {
        currentCoroutineContext().ensureActive()
        try {
            return read(route)
        } catch (failure: Exception) {
            if (index == routes.lastIndex || !failure.isRouteFailure()) throw failure
        }
    }
    error("Missing primary route")
}

internal suspend fun <T> fetchEnterprise(
    request: Request, origins: List<String?>? = null, fetch: suspend (Request) -> T
): T {
    val primary = request.url
    val routes = if (primary.host == CENTRAL_HOST) endpointCandidates(primary, origins) else listOf(primary)
    return attemptRoutes(routes) { fetch(request.newBuilder().url(it).build()) }
}

// Probe only public tenant metadata. Never retry an uncertain credential, registration or SMS write.
internal suspend fun authenticationBase(
    primary: String, enterprise: XingDunBootstrapConfiguration,
    read: suspend (Request) -> XingDunBootstrapConfiguration
): String {
    if (primary == API_158 && enterprise.companyCode != "158158") throw IOException("Enterprise route mismatch")
    val routes = endpointCandidates(primary.toHttpUrl(), enterprise.backupDomains)
    if (routes.size == 1) return primary
    return attemptRoutes(routes) { base ->
        val probe = base.newBuilder().addPathSegments("config/bootstrap")
            .addQueryParameter("scope", "registration_ip_limit")
            .addQueryParameter("company_code", enterprise.companyCode).build()
        val request = Request.Builder().url(probe).header("Cache-Control", "no-cache")
        if (primary == API_158) request.header("X-XingDun-Client-Platform", "android")
        val result = read(request.build())
        if (!result.configured || !result.companyCode.equals(enterprise.companyCode, ignoreCase = true)) {
            throw IOException("Enterprise route mismatch")
        }
        currentCoroutineContext().ensureActive()
        base.toString()
    }
}
