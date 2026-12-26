package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.Gson
import com.google.gson.JsonObject
import io.trtc.tuikit.chat.app.BuildConfig
import java.io.IOException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** Transport aliases only. They must never become a shared directory, tenant identity or persisted login URL. */
internal object XingDunXyf01Routes {
    const val PRIMARY = "https://api.xuyinfang365.bid/xyf01/prod/im/v1"
    private const val BRAND = "xuyinfang"
    private const val CODE = "xyf01"
    private const val SDK = 20046728
    private const val COMPANY_ID = 6
    private val central = "https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap".toHttpUrl()
    private val base = PRIMARY.toHttpUrl()
    private val directories = listOf("api", "m-xyf01", "api-1", "api-2", "api-3").map { "$it.jzxkgp.com" }
    private val tenants = listOf("api-xyf01-1", "t-xyf01", "api-xyf01-2", "api-xyf01-3",
        "api-xyf01-4", "api-xyf01-5").map { "$it.jzxkgp.com" }
    private val dated = Regex("[0-9]{8}-[1-5][.]xyft365[.]bid")
    private val legacy = Regex("api-[a-z0-9](?:[a-z0-9-]{0,57}[a-z0-9])?[.]xyft365[.]bid")

    private fun trustedAlias(host: String): Boolean {
        if (legacy.matches(host)) return true
        if (!dated.matches(host)) return false
        return runCatching {
            SimpleDateFormat("yyyyMMdd", Locale.US).apply { isLenient = false }.parse(host.take(8)) != null
        }.getOrDefault(false)
    }

    // A working public probe does not guarantee that a credentialed endpoint is reachable.
    // Keep a short per-client cooldown for confirmed gateway pages, including login failures.
    class Cooldown(private val clock: () -> Long = System::nanoTime) {
        private class Block(val at: Long, var lastProbe: Long? = null, var verified: Boolean = false)
        private val blocked = mutableMapOf<String, Block>()

        @Synchronized fun mark(host: String) {
            blocked[host] = Block(clock(), blocked[host]?.lastProbe)
        }

        @Synchronized fun unavailable(): Set<String> {
            val now = clock()
            blocked.entries.removeAll { now - it.value.at !in 0L until 30_000_000_000L }
            return blocked.keys.toSet()
        }

        // All ordinary probes failed. Try one previously blocked origin, at most once
        // per five seconds for that host. A public success alone must not unblock writes.
        suspend fun recheck(hosts: List<String>, probe: suspend (String) -> String): String? {
            val (host, block) = synchronized(this) {
                val now = clock()
                val candidate = hosts.mapNotNull { h -> blocked[h]?.let { h to it } }
                    .filter { (_, b) -> b.lastProbe?.let { now - it in 0L until 5_000_000_000L } != true }
                    .minByOrNull { it.second.at } ?: return null
                candidate.second.lastProbe = now
                candidate.second.verified = false
                candidate
            }
            val result = probe(host)
            synchronized(this) {
                if (blocked[host] !== block) return null
                block.verified = true
            }
            return result
        }

        suspend fun <T> read(host: String, send: suspend () -> T): T {
            val block = synchronized(this) {
                blocked[host]?.also {
                    if (!it.verified) throw BlockPage()
                    it.verified = false
                }
            }
            val result = send()
            if (block != null) synchronized(this) {
                if (blocked[host] === block) blocked.remove(host)
            }
            return result
        }
    }

    private val enabled = BuildConfig.XINGDUN_APP_CODE == BRAND && CENTRAL_HOST == base.host

    fun applies(company: String, sdk: Int): Boolean = enabled && company == CODE && sdk == SDK

    fun applies(config: XingDunBootstrapConfiguration): Boolean =
        config.configured && applies(config.companyCode, config.sdkAppId) && config.company?.id == COMPANY_ID &&
            config.apiBaseUrl == PRIMARY && config.company.apiBaseUrl == PRIMARY &&
            config.appCode == BRAND && config.imProvider == "tencent" && config.company.code == CODE

    fun reserved(host: String): Boolean {
        val name = host.trimEnd('.').lowercase(Locale.ROOT)
        return name == "jzxkgp.com" || name.endsWith(".jzxkgp.com")
    }

    // Invalid pilot identities may not use the generic, single-primary shortcut.
    fun validPrimary(primary: HttpUrl, config: XingDunBootstrapConfiguration): Boolean {
        if (reserved(primary.host)) return false
        val pilot = primary == base || config.apiBaseUrl == PRIMARY || config.company?.apiBaseUrl == PRIMARY ||
            (config.companyCode.equals(CODE, ignoreCase = true) && config.sdkAppId > 0)
        return !enabled || !pilot || (primary == base && applies(config))
    }

    // Only historic encrypted records may have these addresses. They become the canonical
    // tenant identity in memory, never the selected destination of a credentialed request.
    private fun previousAddress(value: String?): Boolean {
        if (value == "https://api.xyft365.bid/prod/im/v1") return true
        if (value == null || !value.startsWith("https://") || !value.endsWith(base.encodedPath)) return false
        return trustedAlias(value.removePrefix("https://").removeSuffix(base.encodedPath))
    }

    fun restoreEnterprise(cached: XingDunBootstrapConfiguration): XingDunBootstrapConfiguration {
        val company = cached.company ?: return cached
        if (!applies(cached.companyCode, cached.sdkAppId) ||
            (!previousAddress(cached.apiBaseUrl) && !previousAddress(company.apiBaseUrl))) return cached
        val canonical = cached.copy(
            apiBaseUrl = if (previousAddress(cached.apiBaseUrl)) PRIMARY else cached.apiBaseUrl,
            company = if (previousAddress(company.apiBaseUrl)) company.copy(apiBaseUrl = PRIMARY) else company,
        )
        return canonical.takeIf { applies(it) } ?: cached
    }

    fun restoreSession(cached: XingDunStoredSession): XingDunStoredSession =
        if (applies(cached.companyCode, cached.sdkAppId) && cached.companyId == COMPANY_ID &&
            previousAddress(cached.apiBaseUrl)) cached.copy(apiBaseUrl = PRIMARY) else cached

    fun validSession(session: XingDunStoredSession): Boolean {
        val url = session.apiBaseUrl.toHttpUrl()
        if (reserved(url.host)) return false
        if (!enabled || (url != base && !session.companyCode.equals(CODE, ignoreCase = true))) return true
        return applies(session.companyCode, session.sdkAppId) && session.companyId == COMPANY_ID &&
            url.newBuilder().host(base.host).build() == base && (url.host == base.host || trustedAlias(url.host))
    }

    fun isDirectory(request: Request): Boolean {
        val url = request.url
        if (!enabled || request.method != "GET" || request.header("Authorization") != null ||
            request.header("Cookie") != null || request.header("Origin") != null ||
            url.queryParameterValues("app") != listOf(BRAND) ||
            url.queryParameterValues("client_platform") != listOf("android") ||
            url.newBuilder().query(null).build() != central ||
            request.header("X-App-Code") != BRAND || request.header("X-XingDun-Client-Platform") != "android") return false
        val codes = url.queryParameterValues("company_code")
        val domains = url.queryParameterValues("domain")
        return (codes == listOf(CODE) && domains.isEmpty()) ||
            (codes.isEmpty() && domains == listOf("api.xyft365.bid"))
    }

    fun isTransport(url: HttpUrl) = enabled && url.isHttps && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
        url.encodedPath.startsWith(base.encodedPath + "/") &&
        (url.host == base.host || url.host in tenants || trustedAlias(url.host))

    private fun anonymous(url: HttpUrl) = Request.Builder().url(url)
        .header("Cache-Control", "no-cache").header("Accept", "application/json")
        .header("X-XingDun-Client-Platform", "android").header("X-App-Code", BRAND).build()

    private fun validate(data: XingDunBootstrapConfiguration) {
        if (!applies(data)) throw IOException("Unexpected enterprise route identity")
    }

    suspend fun directory(request: Request, read: suspend (Request) -> XingDunBootstrapConfiguration): XingDunBootstrapConfiguration {
        require(isDirectory(request))
        // Keep the built-in and daily directory fallbacks, never aliases from another tenant's cache.
        val old = directoryRoutes(request, null).map { it.host }.toList()
        val hosts = listOf(central.host) + directories.take(2) + old.drop(1).take(1) + directories.drop(2) + old.drop(2)
        return race(hosts) { host ->
            read(anonymous(request.url.newBuilder().host(host).build())).also { validate(it) }
        }
    }

    suspend fun business(
        enterprise: XingDunBootstrapConfiguration, exclude: String?, unavailable: Set<String> = emptySet(),
        readRecovery: Cooldown? = null,
        read: suspend (Request) -> XingDunBootstrapConfiguration
    ): String {
        validate(enterprise)
        val aliases = enterprise.backupDomains.orEmpty().asSequence().mapNotNull { origin ->
            origin?.takeIf { it.startsWith("https://") && it.length <= 261 }?.removePrefix("https://")
                ?.takeIf(::trustedAlias)
        }.distinct().take(3).toList()
        val hosts = (listOf(base.host) + tenants.take(2) + aliases.take(1) + tenants.drop(2) + aliases.drop(1))
            .filterNot { it == exclude }
        suspend fun probe(host: String): String {
            val url = base.newBuilder().host(host).addPathSegments("config/bootstrap")
                .query("company_code=xyf01&scope=redpacket&app_code=xuyinfang").build()
            validate(read(anonymous(url)))
            return base.newBuilder().host(host).build().toString()
        }
        return try {
            race(hosts.filterNot { it in unavailable }, ::probe)
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            readRecovery?.recheck(hosts.filter { it in unavailable }, ::probe) ?: throw error
        }
    }

    // Only anonymous GETs can enter this race. Start with the primary, then direct and relay.
    // No more than three active requests, even with many previously published date aliases.
    private suspend fun <T : Any> race(hosts: List<String>, read: suspend (String) -> T): T =
        withTimeoutOrNull(TENANT_PROBE_MS) {
            coroutineScope {
                val results = Channel<Result<T>>(3)
                val pending = hosts.iterator()
                val jobs = List(minOf(3, hosts.size)) { index ->
                    launch {
                        if (index > 0) delay(index * 120L)
                        while (true) {
                            val host = synchronized(pending) { if (pending.hasNext()) pending.next() else null } ?: break
                            val result = try { Result.success(read(host)) } catch (error: Exception) {
                                currentCoroutineContext().ensureActive()
                                Result.failure(error)
                            }
                            results.send(result)
                            if (result.isSuccess || result.exceptionOrNull() !is IOException) break
                        }
                    }
                }
                try {
                    repeat(hosts.size) {
                        val result = results.receive()
                        result.getOrNull()?.let { return@coroutineScope it }
                        val failure = result.exceptionOrNull()!!
                        if (failure !is IOException || it == hosts.lastIndex) throw failure
                    }
                    throw IOException("No verified route")
                } finally {
                    jobs.forEach { it.cancel() }
                }
            }
        } ?: throw SocketTimeoutException("Enterprise route deadline")

    private val html = Regex("^<(?:!doctype\\s+html|html|head|body|title|meta|h[1-6]|div|script)\\b", RegexOption.IGNORE_CASE)

    // A 401 status alone can be a proxy response, not the application's session rejection.
    fun unauthorized(gson: Gson, payload: String): Boolean = runCatching {
        val code = gson.fromJson(payload, JsonObject::class.java)?.get("code")
        code?.isJsonPrimitive == true && code.asString in setOf("401", "40100", "40101")
    }.getOrDefault(false)

    fun blockPage(status: Int, payload: String, type: String?, retryAfter: String?): Boolean {
        if (status !in listOf(403, 451) || retryAfter != null) return false
        val start = payload.trimStart { it.isWhitespace() || it == '\uFEFF' }
        return html.containsMatchIn(start) || (start.startsWith('<') && type?.substringBefore(';')?.trim().equals("text/html", true))
    }

    class BlockPage : IOException("Enterprise gateway unavailable")
}
