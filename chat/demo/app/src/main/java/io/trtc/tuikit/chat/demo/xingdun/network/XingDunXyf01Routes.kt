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
    private const val SDK = 20046728
    private val central = "https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap".toHttpUrl()
    private val publicDirectoryFields = setOf("app", "client_platform", "release_channel", "app_version",
        "app_build", "client_package", "company_code", "domain")

    // Deployment inventory, never generated from arbitrary user input or untrusted bootstrap aliases.
    private class Tenant(val code: String, val id: Int, val domain: String, val relayOnly: Boolean = false) {
        val lookupHost = "api.$domain"
        val base = (if (code == "xyf01") PRIMARY else "https://$lookupHost/prod/im/v1").toHttpUrl()
        val key = code.lowercase(Locale.ROOT)
        // Exclude withdrawn ingress hosts at the trust boundary, including cached route rewrites.
        val directories = listOfNotNull("api", "m-$key".takeUnless { relayOnly }, "api-1", "api-2", "api-3")
            .map { "$it.jzxkgp.com" }
        val gateways = if (relayOnly) listOf("t-$key.jzxkgp.com") else
            listOf("api-$key-1", "t-$key", "api-$key-2", "api-$key-3", "api-$key-4", "api-$key-5")
                .map { "$it.jzxkgp.com" }
        val legacyGateway = GW_158.takeIf { code == "158158" }

        fun matches(config: XingDunBootstrapConfiguration) =
            config.configured && config.sdkAppId == SDK && config.companyCode == code &&
                config.company?.id == id && config.company.code == code &&
                config.apiBaseUrl == base.toString() && config.company.apiBaseUrl == base.toString() &&
                config.appCode == BRAND && config.imProvider == "tencent"

        fun trustedAlias(host: String, historic: Boolean = false): Boolean {
            if (host == legacyGateway) return true
            if (!host.endsWith(".$domain")) return false
            val label = host.removeSuffix(".$domain")
            if (legacy.matches(label)) return true
            if (!(if (historic) historicalDate else configuredDate).matches(label)) return false
            return runCatching {
                SimpleDateFormat("yyyyMMdd", Locale.US).apply { isLenient = false }.parse(label.take(8)) != null
            }.getOrDefault(false)
        }

        // Existing primary and fallback hosts keep their original paths. Only the
        // new, explicitly approved ingress hosts use the case-sensitive tenant prefix.
        fun transportBase(host: String): HttpUrl? = when {
            host == base.host -> base
            host in gateways -> base.newBuilder().host(host).encodedPath("/$code/prod/im/v1").build()
            trustedAlias(host) -> base.newBuilder().host(host).build()
            else -> null
        }

        fun previousAddress(value: String?): Boolean {
            if (code == "xyf01" && value == "https://$lookupHost/prod/im/v1") return true
            if (value == null || !value.startsWith("https://") || !value.endsWith(base.encodedPath)) return false
            return trustedAlias(value.removePrefix("https://").removeSuffix(base.encodedPath), historic = true)
        }
    }

    private val tenants = listOf(
        Tenant("xyf01", 6, "xyft365.bid"),
        Tenant("xyf888", 7, "xyf888.bid"),
        Tenant("XT8899", 8, "xt8899.bid"),
        Tenant("666888", 9, "xyf666888.bid"),
        Tenant("158158", 10, "xyf158158.bid", relayOnly = true),
    )
    private fun tenant(code: String?) = tenants.firstOrNull { code == it.code || code == it.key }

    // A verified enterprise may add more numbered hosts; historical sessions
    // can reference only the original five numbered origins and legacy API names.
    private val historicalDate = Regex("[0-9]{8}-[1-5]")
    private val configuredDate = Regex("[0-9]{8}-[1-9][0-9]{0,53}")
    private val legacy = Regex("api-[a-z0-9](?:[a-z0-9-]{0,57}[a-z0-9])?")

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

    private val enabled = BuildConfig.XINGDUN_APP_CODE == BRAND && CENTRAL_HOST == central.host

    fun applies(company: String, sdk: Int): Boolean = enabled && tenant(company) != null && sdk == SDK

    fun applies(config: XingDunBootstrapConfiguration) =
        enabled && tenant(config.companyCode)?.matches(config) == true

    fun reserved(host: String): Boolean {
        val name = host.trimEnd('.').lowercase(Locale.ROOT)
        return name == "jzxkgp.com" || name.endsWith(".jzxkgp.com")
    }

    // An invalid managed tenant cannot fall back to the generic single-primary shortcut.
    fun validPrimary(primary: HttpUrl, config: XingDunBootstrapConfiguration): Boolean {
        if (reserved(primary.host)) return false
        if (!enabled) return true
        val managed = tenants.any { it.base == primary || it.base.toString() == config.apiBaseUrl ||
            it.base.toString() == config.company?.apiBaseUrl || config.companyCode.equals(it.code, ignoreCase = true) }
        return !managed || (primary.toString() == config.apiBaseUrl && applies(config))
    }

    // Canonicalize only recognized historical encrypted records, never a new gateway.
    fun restoreEnterprise(cached: XingDunBootstrapConfiguration): XingDunBootstrapConfiguration {
        val company = cached.company ?: return cached
        val profile = tenant(cached.companyCode) ?: return cached
        if (!enabled || (!profile.previousAddress(cached.apiBaseUrl) &&
                !profile.previousAddress(company.apiBaseUrl))) return cached
        val primary = profile.base.toString()
        val canonical = cached.copy(
            apiBaseUrl = if (profile.previousAddress(cached.apiBaseUrl)) primary else cached.apiBaseUrl,
            company = if (profile.previousAddress(company.apiBaseUrl)) company.copy(apiBaseUrl = primary) else company,
        )
        return canonical.takeIf { profile.matches(it) } ?: cached
    }

    fun restoreSession(cached: XingDunStoredSession): XingDunStoredSession {
        val profile = tenant(cached.companyCode) ?: return cached
        return if (enabled && cached.sdkAppId == SDK && cached.companyId == profile.id &&
            profile.previousAddress(cached.apiBaseUrl)) cached.copy(apiBaseUrl = profile.base.toString()) else cached
    }

    fun validSession(session: XingDunStoredSession): Boolean {
        val url = session.apiBaseUrl.toHttpUrl()
        if (reserved(url.host)) return false
        if (!enabled) return true
        val profile = tenant(session.companyCode) ?: return tenants.none {
            it.base == url || session.companyCode.equals(it.code, ignoreCase = true)
        }
        return session.sdkAppId == SDK && session.companyId == profile.id &&
            (url == profile.base || profile.previousAddress(session.apiBaseUrl))
    }

    fun isDirectory(request: Request) = directoryTenant(request) != null

    private fun directoryTenant(request: Request): Tenant? {
        val url = request.url
        if (!enabled || request.method != "GET" || request.header("Authorization") != null ||
            request.header("Cookie") != null || request.header("Origin") != null ||
            url.queryParameterNames.any { it !in publicDirectoryFields } ||
            url.queryParameterValues("app") != listOf(BRAND) ||
            url.queryParameterValues("client_platform") != listOf("android") ||
            url.newBuilder().query(null).build() != central ||
            request.header("X-App-Code") != BRAND || request.header("X-XingDun-Client-Platform") != "android") return null
        val codes = url.queryParameterValues("company_code")
        val domains = url.queryParameterValues("domain")
        return when {
            codes.size == 1 && domains.isEmpty() -> tenant(codes.single())
            domains.size == 1 && codes.isEmpty() -> tenants.firstOrNull { domains.single() == it.lookupHost }
            else -> null
        }
    }

    fun isTransport(url: HttpUrl) = enabled && url.isHttps && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
        tenants.any { it.transportBase(url.host)?.let { base -> url.encodedPath.startsWith(base.encodedPath + "/") } == true }

    fun route(url: HttpUrl, company: String, host: String): HttpUrl {
        val profile = tenant(company) ?: throw IOException("Unknown tenant")
        val target = profile.transportBase(host) ?: throw IOException("Unknown route")
        if (!enabled || url.host != profile.base.host || !isTransport(url)) throw IOException("Unexpected route")
        val suffix = url.encodedPath.removePrefix(profile.base.encodedPath)
        return url.newBuilder().host(host).encodedPath(target.encodedPath + suffix).build()
    }

    private fun anonymous(url: HttpUrl) = Request.Builder().url(url)
        .header("Cache-Control", "no-cache").header("Accept", "application/json")
        .header("X-XingDun-Client-Platform", "android").header("X-App-Code", BRAND).build()

    private fun validate(profile: Tenant, data: XingDunBootstrapConfiguration) {
        if (!enabled || !profile.matches(data)) throw IOException("Unexpected enterprise route identity")
    }

    suspend fun directory(request: Request, read: suspend (Request) -> XingDunBootstrapConfiguration): XingDunBootstrapConfiguration {
        val profile = requireNotNull(directoryTenant(request))
        val directories = profile.directories
        val canonical = when {
            request.url.queryParameter("domain") != null -> request.url.newBuilder()
                .removeAllQueryParameters("domain").addQueryParameter("company_code", profile.code).build()
            request.url.queryParameter("company_code") == profile.key && profile.key != profile.code ->
                request.url.newBuilder().setQueryParameter("company_code", profile.code).build()
            else -> request.url
        }
        // Keep the built-in and daily directory fallbacks, never aliases from another tenant's cache.
        val old = directoryRoutes(request, null).map { it.host }.toList()
        val hosts = listOf(central.host) + directories.take(2) + old.drop(1).take(1) + directories.drop(2) + old.drop(2)
        return race(hosts.distinct()) { host ->
            read(anonymous(canonical.newBuilder().host(host).build())).also { validate(profile, it) }
        }
    }

    suspend fun business(
        enterprise: XingDunBootstrapConfiguration, exclude: String?, unavailable: Set<String> = emptySet(),
        readRecovery: Cooldown? = null,
        read: suspend (Request) -> XingDunBootstrapConfiguration
    ): String {
        val profile = tenant(enterprise.companyCode) ?: throw IOException("Unknown tenant")
        validate(profile, enterprise)
        val gateways = profile.gateways
        val aliases = enterprise.backupDomains.orEmpty().asSequence().mapNotNull { origin ->
            origin?.takeIf { it.startsWith("https://") && it.length <= 261 }?.removePrefix("https://")
                ?.takeIf { profile.trustedAlias(it) }
        }.distinct().toList()
        val hosts = (listOfNotNull(profile.base.host, profile.legacyGateway) + gateways.take(2) +
            aliases.take(1) + gateways.drop(2) + aliases.drop(1)).distinct().filterNot { it == exclude }
        suspend fun probe(host: String): String {
            val target = profile.transportBase(host) ?: throw IOException("Unknown route")
            val url = target.newBuilder().addPathSegments("config/bootstrap")
                .query("company_code=${profile.code}&scope=redpacket&app_code=xuyinfang").build()
            validate(profile, read(anonymous(url)))
            return target.toString()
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

    private fun isRelay(host: String) = tenants.any {
        host == "t-${it.key}.jzxkgp.com" || (!it.relayOnly && host == "m-${it.key}.jzxkgp.com")
    }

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
