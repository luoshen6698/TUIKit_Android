package io.trtc.tuikit.chat.demo.xingdun.network

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal const val CENTRAL_HOST = "api.xuyinfang365.bid"
private val bundledOrigins = listOf("https://api.xyf365.bid")
private val nonPublicTlds = setOf("local", "localhost", "internal", "invalid", "test", "example", "onion")
private val publicOrigin = Regex("https://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")

// Only replace the host. Never accept paths, ports, credentials, IPs or arbitrary URL schemes.
internal fun endpointCandidates(primary: HttpUrl, origins: List<String?>?): List<HttpUrl> {
    if (!primary.isHttps || primary.port != 443) return listOf(primary)
    val configured = origins ?: if (primary.host == CENTRAL_HOST) bundledOrigins else emptyList()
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
    val routes = endpointCandidates(primary.toHttpUrl(), enterprise.backupDomains)
    if (routes.size == 1) return primary
    return attemptRoutes(routes) { base ->
        val probe = base.newBuilder().addPathSegments("config/bootstrap")
            .addQueryParameter("scope", "registration_ip_limit")
            .addQueryParameter("company_code", enterprise.companyCode).build()
        val result = read(Request.Builder().url(probe).header("Cache-Control", "no-cache").build())
        if (!result.configured || !result.companyCode.equals(enterprise.companyCode, ignoreCase = true)) {
            throw IOException("Enterprise route mismatch")
        }
        currentCoroutineContext().ensureActive()
        base.toString()
    }
}
