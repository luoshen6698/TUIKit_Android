package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.Gson
import com.google.gson.JsonObject
import io.trtc.tuikit.chat.app.BuildConfig
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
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
    const val MAX_PROBE_MS = 8_000L
    private const val PARALLEL = 3
    private const val TARGET_MS = 16_000L
    private const val MIN_PROBE_MS = 1_500L
    private const val BRAND = "xuyinfang"
    private const val CODE = "xyf01"
    private const val SDK = 20046728
    private const val COMPANY_ID = 6
    private val central = "https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap".toHttpUrl()
    private val base = PRIMARY.toHttpUrl()
    private val publicDirectoryFields = setOf("app", "client_platform", "release_channel", "app_version",
        "app_build", "client_package", "company_code", "domain")
    private val directories = listOf("api", "m-xyf01", "api-1", "api-2", "api-3").map { "$it.jzxkgp.com" }
    private val tenants = listOf("api-xyf01-1", "t-xyf01", "api-xyf01-2", "api-xyf01-3",
        "api-xyf01-4", "api-xyf01-5").map { "$it.jzxkgp.com" }
    // A verified enterprise can publish longer lists. Persisted account identities
    // still accept only the original five numbered origins and legacy API names.
    private val historicalDate = Regex("[0-9]{8}-[1-5][.]xyft365[.]bid")
    private val configuredDate = Regex("[0-9]{8}-[1-9][0-9]{0,53}[.]xyft365[.]bid")
    private val legacy = Regex("api-[a-z0-9](?:[a-z0-9-]{0,57}[a-z0-9])?[.]xyft365[.]bid")

    private fun trustedAlias(host: String, dated: Regex): Boolean {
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
        return trustedAlias(value.removePrefix("https://").removeSuffix(base.encodedPath), historicalDate)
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
            url.newBuilder().host(base.host).build() == base && (url.host == base.host || trustedAlias(url.host, historicalDate))
    }

    fun isDirectory(request: Request): Boolean {
        val url = request.url
        if (!enabled || request.method != "GET" || request.header("Authorization") != null ||
            request.header("Cookie") != null || request.header("Origin") != null ||
            url.queryParameterNames.any { it !in publicDirectoryFields } ||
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
        (url.host == base.host || url.host in tenants || trustedAlias(url.host, configuredDate))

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
        return race(hosts.distinct()) { host ->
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
                ?.takeIf { trustedAlias(it, configuredDate) }
        }.distinct().toList()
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
            readRecovery?.recheck(hosts.filter { it in unavailable }) { host ->
                withTimeoutOrNull(MAX_PROBE_MS) { probe(host) }
                    ?: throw SocketTimeoutException("Enterprise recheck deadline")
            } ?: throw error
        }
    }

    private fun isRelay(host: String) = host == "m-xyf01.jzxkgp.com" || host == "t-xyf01.jzxkgp.com"

    private fun elapsedMs(start: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

    // Share the target time among remaining batches. A fast failure frees time for
    // later hosts. A long list may exceed the target, but never drops the tail.
    private fun probeBudget(host: String, remaining: Int, started: Long): Long {
        if (isRelay(host) || remaining <= PARALLEL) return MAX_PROBE_MS
        val waves = 1 + (remaining - 1) / PARALLEL
        return ((TARGET_MS - elapsedMs(started)) / waves).coerceIn(MIN_PROBE_MS, MAX_PROBE_MS)
    }

    // Only anonymous GETs can enter. The deadline belongs to each cancellable call,
    // never the entire queue. A verified winner or business denial stops all workers.
    private suspend fun <T : Any> race(hosts: List<String>, read: suspend (String) -> T): T {
        val started = System.nanoTime()
        val expired = Collections.synchronizedSet(mutableSetOf<String>())
        try {
            return round(hosts) { host, remaining ->
                val budget = probeBudget(host, remaining, started)
                val sent = System.nanoTime()
                val value = try {
                    withTimeoutOrNull(budget) { read(host) }
                } catch (e: InterruptedIOException) {
                    // The HTTP call timer may win the race against the coroutine timer.
                    if (elapsedMs(sent) < budget - 50L) throw e
                    null
                }
                if (value == null) {
                    expired.add(host)
                    throw SocketTimeoutException("Enterprise route deadline")
                }
                value
            }
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            // One final anonymous batch, only for calls that used up their time.
            // Never repeat a denial, block page, identity mismatch or a signed call.
            val left = (TARGET_MS - elapsedMs(started)).coerceAtMost(MAX_PROBE_MS)
            if (expired.isEmpty() || left < MIN_PROBE_MS) throw failure
            val retry = hosts.filter { it in expired }.sortedByDescending(::isRelay).take(PARALLEL)
            return withTimeoutOrNull(left) { round(retry) { host, _ -> read(host) } } ?: throw failure
        }
    }

    private suspend fun <T : Any> round(hosts: List<String>, read: suspend (String, Int) -> T): T = coroutineScope {
        val results = Channel<Result<T>>(PARALLEL)
        val pending = hosts.withIndex().iterator()
        val jobs = List(minOf(PARALLEL, hosts.size)) { index ->
            launch {
                if (index > 0) delay(index * 120L)
                while (true) {
                    val candidate = synchronized(pending) { if (pending.hasNext()) pending.next() else null } ?: break
                    val result = try {
                        Result.success(read(candidate.value, hosts.size - candidate.index))
                    } catch (error: Exception) {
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
