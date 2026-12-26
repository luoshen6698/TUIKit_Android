package io.trtc.tuikit.chat.demo.xingdun.network

import io.trtc.tuikit.chat.app.BuildConfig
import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

internal const val CENTRAL_HOST = BuildConfig.CENTRAL_HOST
private val directoryBackups = BuildConfig.BACKUP_HOSTS.split(",").filter { it.isNotBlank() }
private val datedBackup = Regex("api-[0-9]{8}\\.xyf365\\.bid")
private val nonPublicTlds = setOf("local", "localhost", "internal", "invalid", "test", "example", "onion")
private val publicOrigin = Regex("https://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")

internal const val API_158 = "https://api.xyf158158.bid/prod/im/v1"
internal const val GW_158 = "gw.xyf158158.bid"
// One race of public tenant probes, independent of the global directory timeout.
internal const val TENANT_PROBE_MS = 10_000L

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
private fun backupHosts(primary: HttpUrl, origins: List<String?>): List<String> =
    origins.filterNotNull().filter {
        it.length <= 261 && publicOrigin.matches(it) && it.substringAfterLast('.') !in nonPublicTlds
    }.mapNotNull { it.toHttpUrlOrNull()?.host }.distinct().filterNot { it == primary.host || XingDunXyf01Routes.reserved(it) }

internal fun endpointCandidates(primary: HttpUrl, origins: List<String?>?): List<HttpUrl> {
    if (!primary.isHttps || primary.port != 443) return listOf(primary)
    val configured = when {
        primary.toString() == API_158 -> listOf("https://$GW_158")
        origins != null -> origins
        primary.host == CENTRAL_HOST -> directoryBackups.take(1).map { "https://$it" }
        else -> emptyList()
    }
    return listOf(primary) + backupHosts(primary, configured).take(5)
        .map { primary.newBuilder().host(it).build() }
}

// Only public directory reads use the fixed backups. A cached route cannot supersede them.
internal fun directoryRoutes(
    request: Request, origins: List<String?>?, now: () -> Date = { Date() }
): Sequence<HttpUrl> = sequence {
    val primary = request.url
    yield(primary)
    if (!primary.isHttps || primary.port != 443 || primary.host != CENTRAL_HOST ||
        request.method != "GET" || !primary.encodedPath.endsWith("/config/bootstrap") ||
        request.header("Authorization") != null || request.header("Cookie") != null ||
        primary.username.isNotEmpty() || primary.password.isNotEmpty()) return@sequence

    for (host in directoryBackups) yield(primary.newBuilder().host(host).build())
    val extra = backupHosts(primary, origins.orEmpty())
        .filterNot { it in directoryBackups || datedBackup.matches(it) }.take(5)
    for (host in extra) yield(primary.newBuilder().host(host).build())

    // A slow lookup can cross midnight. Read the clock only when all earlier routes failed.
    val date = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("GMT+08:00")
    }.format(now())
    if (BuildConfig.XINGDUN_APP_CODE == "xuyinfang") yield(primary.newBuilder().host("api-$date.xyf365.bid").build())
}

// Refreshing feature flags must neither discard a working route nor retain a removed host.
internal fun retainedSessionRoute(primary: String, active: String, origins: List<String?>?): String =
    endpointCandidates(primary.toHttpUrl(), origins).firstOrNull { it.toString() == active }?.toString() ?: primary

// Decode the business code before the data. A rejection can have a different data schema,
// while a gateway may return an empty or malformed body with an apparently successful status.
internal fun decodeDirectoryResponse(
    gson: Gson, status: Int, payload: String, fallbackMessage: () -> String
): XingDunBootstrapConfiguration {
    val envelope = runCatching { gson.fromJson(payload, JsonObject::class.java) }.getOrNull()
    fun field(key: String) = envelope?.get(key)?.takeIf { it.isJsonPrimitive }?.asString
    val code = field("code")?.toIntOrNull()
    val gatewayEcho = code == status && (status == 408 || status in 500..599)
    val rejection = code?.takeUnless { it == 0 || it == 200 || gatewayEcho }
    if (status in 200..299 && code != null && rejection == null) {
        val data = envelope?.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        if (data?.get("configured")?.isJsonPrimitive == true) {
            runCatching { gson.fromJson(data, XingDunBootstrapConfiguration::class.java) }.getOrNull()?.let { return it }
        }
    }
    throw XingDunApiException(rejection, status,
        field("message")?.takeIf { rejection != null && it.isNotBlank() } ?: fallbackMessage(),
        field("trace_id"), XingDunApiFailureReason.from(envelope))
}

private fun Exception.isRouteFailure(directoryRead: Boolean) = this is IOException || (this is XingDunApiException &&
    businessCode == null && (httpStatus in 500..599 || httpStatus in 300..399 ||
        httpStatus in listOf(200, 403, 404, 408, 451) || (directoryRead && httpStatus in 201..299)))

private suspend fun <T> attemptRoutes(
    routes: Sequence<HttpUrl>, directoryRead: Boolean = false, read: suspend (HttpUrl) -> T
): T {
    var lastFailure: Exception? = null
    for (route in routes) {
        currentCoroutineContext().ensureActive()
        try {
            return read(route)
        } catch (failure: Exception) {
            if (!failure.isRouteFailure(directoryRead)) throw failure
            lastFailure = failure
        }
    }
    throw lastFailure ?: error("Missing primary route")
}

internal suspend fun <T> fetchEnterprise(
    request: Request, origins: List<String?>? = null, fetch: suspend (Request) -> T
): T {
    return attemptRoutes(directoryRoutes(request, origins), directoryRead = true) { fetch(request.newBuilder().url(it).build()) }
}

// Probe only public tenant metadata. Never retry an uncertain credential, registration or SMS write.
internal suspend fun authenticationBase(
    primary: String, enterprise: XingDunBootstrapConfiguration,
    excludingHost: String? = null, unavailable: Set<String> = emptySet(),
    read: suspend (Request) -> XingDunBootstrapConfiguration
): String {
    if (!XingDunXyf01Routes.validPrimary(primary.toHttpUrl(), enterprise)) throw IOException("Enterprise route mismatch")
    if (XingDunXyf01Routes.applies(enterprise)) {
        return XingDunXyf01Routes.business(enterprise, excludingHost, unavailable, read = read)
    }
    if (primary == API_158 && enterprise.companyCode != "158158") throw IOException("Enterprise route mismatch")
    val routes = endpointCandidates(primary.toHttpUrl(), enterprise.backupDomains).filterNot { it.host == excludingHost }
    if (routes.isEmpty()) throw IOException("No alternate route")
    // A lone *alternate* still requires verification. Only the original
    // directory-provided primary can use the initial single-route shortcut.
    if (excludingHost == null && routes.size == 1) return primary
    return coroutineScope {
        // endpointCandidates bounds this race to the configured HTTPS origins.
        val results = Channel<Result<HttpUrl>>(routes.size)
        val jobs = routes.map { base ->
            launch {
                try {
                    verifyEnterpriseRoute(primary, base, enterprise, read)
                    results.send(Result.success(base))
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    results.send(Result.failure(error))
                }
            }
        }
        try {
            repeat(routes.size) { index ->
                val result = results.receive()
                result.getOrNull()?.let { return@coroutineScope it.toString() }
                val error = result.exceptionOrNull() as Exception
                if (!error.isRouteFailure(false) || index == routes.lastIndex) throw error
            }
            error("No tenant route")
        } finally {
            jobs.forEach { it.cancel() }
        }
    }
}

internal suspend fun verifyEnterpriseRoute(
    primary: String, base: HttpUrl, enterprise: XingDunBootstrapConfiguration,
    read: suspend (Request) -> XingDunBootstrapConfiguration
) {
    if (primary == API_158 && enterprise.companyCode != "158158") throw IOException("Enterprise route mismatch")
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
}
