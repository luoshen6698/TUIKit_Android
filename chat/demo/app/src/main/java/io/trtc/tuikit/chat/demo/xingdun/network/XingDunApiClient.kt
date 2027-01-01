package io.trtc.tuikit.chat.demo.xingdun.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.content.Context
import android.os.Build
import android.util.Log
import com.google.gson.FieldNamingPolicy
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonElement
import com.google.gson.reflect.TypeToken
import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionStore
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import java.lang.reflect.Type
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

class XingDunApiClient(
    context: Context,
    private val sessionStore: XingDunSessionStore
) {

    private val appContext = context.applicationContext
    private val gson: Gson = GsonBuilder()
        .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
        .create()
    private val edgeDns = TenantEdgeDns()
    private val httpClient = OkHttpClient.Builder()
        .dns(edgeDns)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .eventListenerFactory { call ->
            // Every call owns its phase; never log URLs, addresses, bodies or credentials.
            val operation = call.request().url.encodedPath.substringAfterLast('/')
                .takeIf { it in setOf("login", "refreshToken", "imCredential", "bootstrap", "check") }
                ?: "other"
            object : EventListener() {
                private val started = System.nanoTime()
                private var phase = "created"

                override fun dnsStart(call: Call, domainName: String) { phase = "dns" }
                override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                    phase = "dns_resolved"
                }
                override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                    if (proxy == Proxy.NO_PROXY && call.request().url.host == "api.xyf158158.bid") {
                        edgeDns.primaryAddress = inetSocketAddress.address
                    }
                    phase = "connecting"
                }
                override fun secureConnectStart(call: Call) { phase = "tls" }
                override fun secureConnectEnd(call: Call, handshake: Handshake?) { phase = "tls_ready" }
                override fun requestHeadersStart(call: Call) { phase = "request_headers" }
                override fun requestBodyStart(call: Call) { phase = "request_body" }
                override fun requestBodyEnd(call: Call, byteCount: Long) { phase = "waiting_response" }
                override fun responseHeadersEnd(call: Call, response: Response) { phase = "response_body" }

                private fun report(call: Call, outcome: String) {
                    if (!BuildConfig.DEBUG || !BuildConfig.APPLICATION_ID.endsWith(".apiqa")) return
                    val name = call.request().url.encodedPath.split('/').takeLast(2).joinToString("/")
                        .takeIf { it in QA_OPERATIONS } ?: operation
                    val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    Log.d("XyfApiQA", "op=$name outcome=$outcome ms=$ms")
                }
                override fun callEnd(call: Call) { report(call, "complete") }
                override fun callFailed(call: Call, ioe: IOException) {
                    report(call, "failed")
                    val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    Log.w("XingDunNetwork", "operation=$operation phase=$phase elapsed_ms=$elapsed failure=${XingDunNetworkFailure.from(ioe)}")
                }
            }
        }
        .build()
    // Directory backups are not necessarily authoritative for /version/check.
    private val versionClient = httpClient.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .callTimeout(XingDunVersionGate.BUDGET_MS, TimeUnit.MILLISECONDS).build()
    private val directoryClient = httpClient.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .callTimeout(3, TimeUnit.SECONDS).build()
    private val tenantProbe = directoryClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(TENANT_PROBE_MS, TimeUnit.MILLISECONDS).build()
    private val chatRoutes = XingDunChatRoutes()
    private val pilotCooldown = XingDunXyf01Routes.Cooldown()
    private val groupDeleteHttpClient = XingDunGroupDeleteRequestPolicy.client(httpClient)
    private val passwordResetTransport = XingDunPasswordResetTransport(httpClient)
    private val authenticatedRequestExecutor = XingDunAuthenticatedRequestExecutor()

    fun configureAuthenticatedSessionRecovery(
        recoverSession: suspend (XingDunStoredSession) -> XingDunStoredSession?,
        rejectSession: (XingDunStoredSession) -> Unit,
    ) {
        authenticatedRequestExecutor.configure(recoverSession, rejectSession)
    }

    suspend fun resolveEnterprise(
        companyCode: String?,
        domain: String?
    ): XingDunBootstrapConfiguration {
        val urlBuilder = centralBaseUrl().toHttpUrl().newBuilder()
            .addPathSegments("config/bootstrap")
        XingDunClientReleaseIdentity.current().forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
        companyCode?.takeIf(String::isNotBlank)?.let {
            urlBuilder.addQueryParameter("company_code", it)
        }
        domain?.takeIf(String::isNotBlank)?.let {
            urlBuilder.addQueryParameter("domain", it)
        }
        val request = requestBuilder(urlBuilder.build().toString(), null)
            .header("Cache-Control", "no-cache")
            .get()
            .build()
        val pilot = XingDunXyf01Routes.isDirectory(request)
        val result = if (pilot) XingDunXyf01Routes.directory(request, ::readPilotBootstrap)
        else fetchEnterprise(request, sessionStore.centralRoutes()) { candidate ->
            directoryClient.newCall(candidate).executeCancellable { response ->
                decodeDirectoryResponse(gson, response.code, response.body?.string().orEmpty()) {
                    if (response.isSuccessful) appContext.getString(R.string.xingdun_error_response_format)
                    else apiException("", response.code).message
                }
            }
        }
        require(XingDunClientReleaseIdentity.acceptsBrand(result.appCode)) {
            appContext.getString(R.string.xingdun_error_company_mismatch)
        }
        if (!pilot && request.url.isHttps && request.url.host == CENTRAL_HOST && request.url.port == 443) {
            result.centralBackupDomains?.let { routes ->
                // A temporarily locked Keystore must not turn a valid directory response into a network failure.
                runCatching { sessionStore.saveCentralRoutes(routes) }
            }
        }
        return result
    }

    private suspend fun readPilotBootstrap(request: Request): XingDunBootstrapConfiguration =
        directoryClient.newCall(request).apply {
            timeout().timeout(XingDunXyf01Routes.MAX_PROBE_MS, TimeUnit.MILLISECONDS)
        }.executeCancellable { response ->
            val payload = response.body?.string().orEmpty()
            checkPilotResponse(response, payload)
            try {
                decodeDirectoryResponse(gson, response.code, payload) {
                    appContext.getString(R.string.xingdun_error_response_format)
                }
            } catch (failure: XingDunApiException) {
                if (failure.businessCode == null && failure.reason == null && response.header("Retry-After") == null &&
                    (response.code in 200..399 || response.code in 500..599 || response.code in listOf(404, 408))) {
                    throw IOException("Unavailable public enterprise route", failure)
                }
                throw failure
            }
        }

    private fun checkPilotResponse(response: Response, payload: String) {
        if (XingDunXyf01Routes.blockPage(response.code, payload, response.header("Content-Type"), response.header("Retry-After"))) {
            val url = response.request.url
            if (!url.encodedPath.endsWith("/config/bootstrap")) {
                pilotCooldown.mark(url.host)
                chatRoutes.discard(url.host)
            }
            throw XingDunXyf01Routes.BlockPage()
        }
        if (response.code == 401 && !XingDunXyf01Routes.unauthorized(gson, payload)) {
            // A proxy's HTML login page cannot expire a tenant session.
            throw XingDunApiException(null, null, appContext.getString(R.string.xingdun_error_response_format))
        }
        if (response.header("Retry-After") != null && !response.isSuccessful) {
            val failure = apiException(payload, response.code)
            throw XingDunApiException(failure.businessCode, response.code, failure.message, failure.traceId, failure.reason ?: "retry_after", failure.retryAfterMinutes)
        }
    }

    internal suspend fun authenticationBaseUrl(
        primary: String, enterprise: XingDunBootstrapConfiguration, excludingHost: String? = null
    ): String {
        if (XingDunXyf01Routes.applies(enterprise)) {
            return authenticationBase(primary, enterprise, excludingHost, pilotCooldown.unavailable(), ::readPilotBootstrap)
        }
        return withTimeoutOrNull(TENANT_PROBE_MS) {
            authenticationBase(primary, enterprise, excludingHost) { request ->
                executeOnce(request, XingDunBootstrapConfiguration::class.java, tenantProbe.newCall(request))
            }
        } ?: throw SocketTimeoutException("Tenant probe deadline")
    }

    suspend fun login(
        baseUrl: String,
        requestBody: XingDunLoginRequest
    ): XingDunAuthResponse = post(baseUrl, "auth/login", requestBody, null, XingDunAuthResponse::class.java)

    suspend fun revokeSession(session: XingDunStoredSession) {
        val request = requestBuilder(endpointUrl(session.apiBaseUrl, "auth/logout"), session)
            .post("{}".toRequestBody("application/json".toMediaType())).build()
        // No authentication recovery: an old SID must never refresh or revoke its replacement.
        onBoundRoute(request, session) { executeOnce<Any?>(it, Any::class.java) }
    }

    suspend fun register(
        baseUrl: String,
        requestBody: XingDunRegisterRequest
    ): XingDunAuthResponse = post(baseUrl, "auth/register", requestBody, null, XingDunAuthResponse::class.java)

    suspend fun registerByPhone(
        baseUrl: String,
        requestBody: XingDunPhoneRegisterRequest
    ): XingDunAuthResponse = post(
        baseUrl,
        "auth/registerByPhone",
        requestBody,
        null,
        XingDunAuthResponse::class.java
    )

    suspend fun sendRegistrationCode(baseUrl: String, companyCode: String, phone: String): XingDunResetCodeResponse = post(
        baseUrl, "auth/sendPhoneCode", mapOf("purpose" to "register", "company_code" to companyCode, "phone" to phone, "registration_policy_version" to 2),
        null, XingDunResetCodeResponse::class.java
    )

    suspend fun sendResetCode(
        baseUrl: String,
        requestBody: XingDunSendResetCodeRequest
    ): XingDunResetCodeResponse = post(
        baseUrl,
        "auth/sendResetCode",
        requestBody,
        null,
        XingDunResetCodeResponse::class.java
    )

    suspend fun resetPassword(baseUrl: String, requestBody: XingDunResetPasswordRequest) {
        val body = gson.toJson(requestBody).toRequestBody(JSON_MEDIA_TYPE)
        val request = requestBuilder(endpointUrl(baseUrl, "auth/resetPassword"), null).post(body).build()
        executeAllowEmpty(request)
    }

    suspend fun deletionStatus(
        baseUrl: String,
        deletionReceipt: String
    ): XingDunAccountDeletionStatus = post(
        baseUrl,
        "user/deletionStatus",
        mapOf("deletion_receipt" to deletionReceipt),
        null,
        XingDunAccountDeletionStatus::class.java
    )

    suspend fun refresh(
        session: XingDunStoredSession
    ): XingDunAuthResponse = post(
        session.apiBaseUrl,
        "auth/refreshToken",
        XingDunRefreshRequest(requireNotNull(session.refreshToken), session.companyCode),
        null,
        XingDunAuthResponse::class.java,
        routeOwner = session,
        allowAuthenticatedRecovery = false
    )

    suspend fun refreshIMCredential(session: XingDunStoredSession): XingDunIMCredential {
        val responseType = XingDunIMCredentialResponse::class.java
        val response: XingDunIMCredentialResponse = post(
            session.apiBaseUrl,
            "auth/imCredential",
            emptyMap<String, String>(),
            session,
            responseType,
            allowAuthenticatedRecovery = false,
        )
        return response.resolved()
    }

    suspend fun <T> get(
        session: XingDunStoredSession,
        path: String,
        query: Map<String, String?>,
        responseType: Type
    ): T {
        val urlBuilder = endpointUrl(session.apiBaseUrl, path).toHttpUrl().newBuilder()
        query.forEach { (key, value) -> if (value != null) urlBuilder.addQueryParameter(key, value) }
        val request = requestBuilder(urlBuilder.build().toString(), session).get().build()
        return execute(request, responseType, session)
    }

    suspend fun <T> getNullable(
        session: XingDunStoredSession,
        path: String,
        query: Map<String, String?>,
        responseType: Type
    ): T? {
        val urlBuilder = endpointUrl(session.apiBaseUrl, path).toHttpUrl().newBuilder()
        query.forEach { (key, value) -> if (value != null) urlBuilder.addQueryParameter(key, value) }
        val request = requestBuilder(urlBuilder.build().toString(), session).get().build()
        return executeNullable(request, responseType, session)
    }

    suspend fun <T> publicGet(path: String, query: Map<String, String?>, responseType: Type): T {
        val urlBuilder = endpointUrl(centralBaseUrl(), path).toHttpUrl().newBuilder()
        query.forEach { (key, value) -> if (value != null) urlBuilder.addQueryParameter(key, value) }
        val request = requestBuilder(urlBuilder.build().toString(), null).get().build()
        if (path == "version/check") return executeOnce(request, responseType, versionClient.newCall(request))
        return execute(request, responseType)
    }

    suspend fun <T> post(
        session: XingDunStoredSession,
        path: String,
        body: Any,
        responseType: Type,
        deletionReason: String? = null,
    ): T = post(session.apiBaseUrl, path, body, session, responseType, deletionReason = deletionReason)

    // Older tenants returned an empty success envelope for the same action.
    suspend fun postOptional(session: XingDunStoredSession, path: String, body: Any): JsonElement? {
        val requestBody = gson.toJson(body).toRequestBody(JSON_MEDIA_TYPE)
        val request = requestBuilder(endpointUrl(session.apiBaseUrl, path), session).post(requestBody).build()
        return executeNullable(request, JsonElement::class.java, session)
    }

    suspend fun postEmpty(session: XingDunStoredSession, path: String, body: Any) {
        val requestBody = gson.toJson(body).toRequestBody(JSON_MEDIA_TYPE)
        val request = requestBuilder(endpointUrl(session.apiBaseUrl, path), session).post(requestBody).build()
        executeAllowEmpty(request, session)
    }

    suspend fun postMultipartEmpty(
        session: XingDunStoredSession,
        path: String,
        fields: Map<String, Any?>,
        files: List<XingDunUploadFile>
    ) {
        executeAllowEmpty(multipartRequest(session, path, fields, files), session)
    }

    suspend fun <T> postMultipart(
        session: XingDunStoredSession,
        path: String,
        fields: Map<String, Any?>,
        files: List<XingDunUploadFile>,
        responseType: Type
    ): T = execute(multipartRequest(session, path, fields, files), responseType, session)

    private fun multipartRequest(
        session: XingDunStoredSession,
        path: String,
        fields: Map<String, Any?>,
        files: List<XingDunUploadFile>
    ): Request {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .apply {
                fields.forEach { (name, value) ->
                    if (value != null) addFormDataPart(name, value.toString())
                }
                files.forEach { file ->
                    addFormDataPart(
                        file.fieldName,
                        file.fileName,
                        file.bytes.toRequestBody(file.mimeType.toMediaType())
                    )
                }
            }
            .build()
        val request = requestBuilder(endpointUrl(session.apiBaseUrl, path), session)
            .post(multipart)
            .build()
        return request
    }

    suspend fun deleteEmpty(session: XingDunStoredSession, path: String, body: Any) {
        val requestBody = gson.toJson(body).toRequestBody(JSON_MEDIA_TYPE)
        val request = requestBuilder(endpointUrl(session.apiBaseUrl, path), session).delete(requestBody).build()
        executeAllowEmpty(request, session)
    }

    private suspend fun <T> post(
        baseUrl: String,
        path: String,
        body: Any,
        session: XingDunStoredSession?,
        responseType: Type,
        allowAuthenticatedRecovery: Boolean = true,
        deletionReason: String? = null,
        routeOwner: XingDunStoredSession? = session,
    ): T {
        val requestBody = gson.toJson(body).toRequestBody(JSON_MEDIA_TYPE)
        val builder = requestBuilder(endpointUrl(baseUrl, path), session).post(requestBody)
        XingDunGroupDeleteRequestPolicy.deletionTag(path, deletionReason)?.let { builder.header("X-XYF-Deletion", it) }
        val request = builder.build()
        if (!allowAuthenticatedRecovery) {
            return onBoundRoute(request, routeOwner) { executeOnce(it, responseType) }
        }
        return execute(
            request,
            responseType,
            session,
            safeChatRead = XingDunChatRoutes.safe(request, body),
            peerCheck = XingDunChatRoutes.peerCheck(request, body),
        )
    }

    private fun requestBuilder(url: String, session: XingDunStoredSession?): Request.Builder {
        if (session != null && (!XingDunXyf01Routes.validSession(session) || !sessionStore.isBoundToCurrentEnterprise(session))) {
            throw IllegalStateException(appContext.getString(R.string.xingdun_error_company_mismatch))
        }
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-App-Code", BuildConfig.XINGDUN_APP_CODE)
            .header("User-Agent", userAgent())
            .header("X-XingDun-Device-ID", sessionStore.deviceId())
            .header("X-XingDun-Client-Platform", "android")
            .header("X-XingDun-Session-Protocol", "2")
            .header("X-XingDun-Trace-ID", UUID.randomUUID().toString())
        if (session != null) {
            builder.header("Authorization", "${session.tokenType} ${session.accessToken}")
        }
        return builder
    }

    private fun blockWriteReplay(
        request: Request, session: XingDunStoredSession?, safeRead: Boolean = false,
    ): (() -> String)? {
        if (session == null || !XingDunXyf01Routes.applies(session.companyCode, session.sdkAppId) ||
            safeRead || request.method == "GET") return null
        return { appContext.getString(R.string.xingdun_error_service_unavailable) }
    }

    private suspend fun <T> execute(
        request: Request,
        responseType: Type,
        session: XingDunStoredSession? = null,
        safeChatRead: Boolean = false,
        peerCheck: Map<*, *>? = null,
    ): T {
        // Never redirect or replay a group deletion or authenticated revocation receipt.
        if (XingDunGroupDeleteRequestPolicy.appliesTo(request)) {
            return onBoundRoute(request, session) { executeGroupDeletionOnce(it, responseType) }
        }
        val strictData = XingDunGroupDeleteRequestPolicy.requiresStrictData(request)
        suspend fun attempt(call: Request, owner: XingDunStoredSession?): T = when {
            (safeChatRead || peerCheck != null) && owner != null -> readChat(call, responseType, owner, peerCheck)
            strictData -> onBoundRoute(call, owner) { executeGroupDeletionOnce(it, responseType) }
            else -> onBoundRoute(call, owner) { executeOnce(it, responseType) }
        }
        return authenticatedRequestExecutor.execute(
            session = session,
            initialRequest = { attempt(request, session) },
            noReplayMessage = blockWriteReplay(request, session, safeChatRead || peerCheck != null),
            replayRequest = { refreshed ->
                val replayed = replayRequest(request, refreshed)
                if (safeChatRead || peerCheck != null) {
                    // The first call may have reached the server before a later 401.
                    // Use the renewed login's bound route and never request a second lease.
                    val read = XingDunChatRoutes.retryRead(replayed, refreshed.apiBaseUrl.toHttpUrl(), peerCheck, gson)
                    readChat(read, responseType, refreshed, null)
                } else attempt(replayed, refreshed)
            },
        )
    }

    private suspend fun <T> readChat(request: Request, type: Type, session: XingDunStoredSession, peerCheck: Map<*, *>?): T {
        val base = session.apiBaseUrl.toHttpUrl()
        val revision = sessionStore.currentReadRevision() ?: throw IOException("Session changing")
        if (!base.isHttps || base.port != 443 || request.url.host != base.host ||
            !request.url.encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/message/")) {
            return executeGroupDeletionOnce(request, type)
        }
        var first = true
        return route(request, session, revision, chatRead = true, peerCheck = peerCheck) { routed, budget ->
            val actual = if (first) routed else {
                val routedBase = routed.url.newBuilder().encodedPath(routed.url.encodedPath.substringBefore("/message/")).query(null).build()
                XingDunChatRoutes.retryRead(routed, routedBase, peerCheck, gson)
            }
            first = false
            executeGroupDeletionOnce(actual, type, budget)
        }
    }

    private suspend fun <T> onBoundRoute(
        request: Request, session: XingDunStoredSession?, send: suspend (Request) -> T
    ): T {
        if (session == null) return send(request)
        if (!XingDunXyf01Routes.validSession(session)) throw IOException("Enterprise session changed")
        if (!XingDunXyf01Routes.applies(session.companyCode, session.sdkAppId)) return send(request)
        val revision = sessionStore.currentReadRevision() ?: throw IOException("Session changing")
        return route(request, session, revision) { routed, _ -> send(routed) }
    }

    private suspend fun <T> route(
        request: Request, session: XingDunStoredSession, revision: Long, chatRead: Boolean = false,
        peerCheck: Map<*, *>? = null, send: suspend (Request, Long?) -> T
    ): T {
        val base = session.apiBaseUrl.toHttpUrl()
        val scope = XingDunChatRoutes.Scope(base, session.companyCode, session.sdkAppId, session.timUserId, revision)
        val current = { revision == sessionStore.currentReadRevision() }
        val pilot = XingDunXyf01Routes.applies(session.companyCode, session.sdkAppId)
        if (pilot && (!XingDunXyf01Routes.isTransport(request.url) || request.url.host != base.host ||
                sessionStore.loadDisplayBoundSession()?.accessToken != session.accessToken || !current())) {
            throw IOException("Enterprise session changed")
        }
        val safeRead = chatRead || (request.method == "GET" && request.url.encodedPath in listOf(
            base.encodedPath + "/user/profile", base.encodedPath + "/auth/sessionStatus"))
        suspend fun selectHost(failed: String?): String {
            val enterprise = withContext(Dispatchers.IO) {
                val bound = sessionStore.loadDisplayBoundSession()
                if (bound?.accessToken != session.accessToken || bound.timUserId != session.timUserId ||
                    bound.sdkAppId != session.sdkAppId || bound.companyCode != session.companyCode ||
                    bound.companyId != session.companyId || bound.outboxGeneration != session.outboxGeneration ||
                    bound.apiBaseUrl.toHttpUrl() != base) null
                else sessionStore.loadEnterprise()
            } ?: throw IOException("Session changed")
            val primary = enterprise.apiBaseUrl?.trim()?.takeIf(String::isNotEmpty)
                ?: enterprise.company?.apiBaseUrl?.trim()?.takeIf(String::isNotEmpty)
                ?: BuildConfig.XINGDUN_API_BASE_URL
            val candidates = endpointCandidates(primary.toHttpUrl(), enterprise.backupDomains)
            if (base !in candidates || !current()) throw IOException("Tenant route changed")
            if (pilot) {
                if (!XingDunXyf01Routes.applies(enterprise) || !enterprise.companyCode.equals(session.companyCode, true) ||
                    enterprise.company?.id != session.companyId || primary != session.apiBaseUrl) throw IOException("Enterprise route mismatch")
                if (safeRead) {
                    return XingDunXyf01Routes.business(enterprise, failed, pilotCooldown.unavailable(),
                        pilotCooldown, ::readPilotBootstrap).toHttpUrl().host
                }
                return authenticationBaseUrl(primary, enterprise, failed).toHttpUrl().host
            }
            // The signed-in tenant already validated its current origin. Requiring a second
            // public bootstrap before every cold peer check can consume the entire read budget.
            // Switching origins still requires fresh, anonymous tenant verification below.
            if (failed == null) {
                if (XingDunChatRoutes.useBoundPeerRoute(request, base, candidates)) return base.host
                return authenticationBaseUrl(primary, enterprise).toHttpUrl().host
            }
            // Race only anonymous tenant probes. The authenticated read still
            // runs once on the winner, even if several alternates respond.
            return authenticationBaseUrl(primary, enterprise, failed).toHttpUrl().host
        }
        fun via(host: String): Request {
            if (pilot && !safeRead && host in pilotCooldown.unavailable()) throw XingDunXyf01Routes.BlockPage()
            val destination = if (pilot) XingDunXyf01Routes.route(request.url, session.companyCode, host)
                else request.url.newBuilder().host(host).build()
            return request.newBuilder().url(destination).build()
        }
        if (!safeRead) {
            return chatRoutes.once(scope, current, { selectHost(null) }) { host -> send(via(host), null) }
        }
        return chatRoutes.read(scope, current, verify = { selectHost(it) }, select = { selectHost(null) },
            singleUsePeerCheck = peerCheck == null && request.url.encodedPath.endsWith("/message/c2cPeerState"),
            requestingPeerWindow = peerCheck != null
        ) { host, budget ->
            if (!current()) throw IOException("Session changed")
            if (pilot) pilotCooldown.read(host) { send(via(host), budget) } else send(via(host), budget)
        }
    }

    private suspend fun <T> executeGroupDeletionOnce(request: Request, responseType: Type, budget: Long? = null): T =
        (if (budget != null || XingDunGroupDeleteRequestPolicy.appliesTo(request) || XingDunXyf01Routes.isTransport(request.url)) groupDeleteHttpClient else httpClient)
            .newCall(XingDunGroupDeleteRequestPolicy.protect(request, oneShotRead = budget != null || XingDunXyf01Routes.isTransport(request.url)))
            .apply { if (budget != null) timeout().timeout(budget, TimeUnit.MILLISECONDS) }
            .executeCancellable { response ->
                val payload = response.body?.string().orEmpty()
                if (XingDunXyf01Routes.isTransport(request.url)) checkPilotResponse(response, payload)
                if (!response.isSuccessful) {
                    val error = apiException(payload, response.code)
                    if (budget != null && response.header("Retry-After") != null && XingDunChatRoutes.transient(error)) {
                        throw XingDunApiException(null, response.code, error.message, error.traceId, "retry_after")
                    }
                    throw error
                }
                val data: T = try {
                    gson.fromJson(XingDunGroupDeleteRequestPolicy.responseData(payload), responseType)
                } catch (error: XingDunGroupEndpointBusinessException) {
                    throw XingDunApiException(error.code, response.code,
                        error.serverMessage ?: appContext.getString(R.string.xingdun_error_response_data), error.traceID)
                } catch (_: Exception) {
                    throw XingDunApiException(null, response.code, appContext.getString(R.string.xingdun_error_response_format))
                }
                data
            }

    private suspend fun <T> executeOnce(
        request: Request, responseType: Type, call: Call = passwordResetTransport.newCall(request)
    ): T =
        call.executeCancellable { response ->
            val payload = response.body?.string().orEmpty()
            if (XingDunXyf01Routes.isTransport(request.url)) checkPilotResponse(response, payload)
            if (!response.isSuccessful) {
                throw apiException(payload, response.code)
            }
            val envelopeType = TypeToken.getParameterized(XingDunEnvelope::class.java, responseType).type
            val envelope: XingDunEnvelope<T> = try {
                gson.fromJson(payload, envelopeType)
            } catch (_: Exception) {
                throw XingDunApiException(null, response.code, appContext.getString(R.string.xingdun_error_response_format))
            }
            if (envelope.code != 0 && envelope.code != 200) {
                throw apiException(payload, response.code)
            }
            envelope.data ?: throw XingDunApiException(
                envelope.code,
                response.code,
                appContext.getString(R.string.xingdun_error_response_data),
                envelope.traceId
            )
        }

    private suspend fun <T> executeNullable(
        request: Request,
        responseType: Type,
        session: XingDunStoredSession? = null,
    ): T? = authenticatedRequestExecutor.execute(
        session = session,
        noReplayMessage = blockWriteReplay(request, session),
        initialRequest = { onBoundRoute(request, session) { executeNullableOnce(it, responseType) } },
        replayRequest = { refreshed -> onBoundRoute(replayRequest(request, refreshed), refreshed) { executeNullableOnce(it, responseType) } },
    )

    private suspend fun <T> executeNullableOnce(request: Request, responseType: Type): T? =
        passwordResetTransport.newCall(request).executeCancellable { response ->
            val payload = response.body?.string().orEmpty()
            if (XingDunXyf01Routes.isTransport(request.url)) checkPilotResponse(response, payload)
            if (!response.isSuccessful) throw apiException(payload, response.code)
            val envelopeType = TypeToken.getParameterized(XingDunEnvelope::class.java, responseType).type
            val envelope: XingDunEnvelope<T> = try {
                gson.fromJson(payload, envelopeType)
            } catch (_: Exception) {
                throw XingDunApiException(null, response.code, appContext.getString(R.string.xingdun_error_response_format))
            }
            if (envelope.code != 0 && envelope.code != 200) {
                throw apiException(payload, response.code)
            }
            envelope.data
        }

    private suspend fun executeAllowEmpty(
        request: Request,
        session: XingDunStoredSession? = null,
    ): Unit = authenticatedRequestExecutor.execute(
        session = session,
        noReplayMessage = blockWriteReplay(request, session),
        initialRequest = { onBoundRoute(request, session, ::executeAllowEmptyOnce) },
        replayRequest = { refreshed -> onBoundRoute(replayRequest(request, refreshed), refreshed, ::executeAllowEmptyOnce) },
    )

    private suspend fun executeAllowEmptyOnce(request: Request): Unit =
        passwordResetTransport.newCall(request).executeCancellable { response ->
            val payload = response.body?.string().orEmpty()
            if (XingDunXyf01Routes.isTransport(request.url)) checkPilotResponse(response, payload)
            if (!response.isSuccessful) throw apiException(payload, response.code)
            val envelope = runCatching { gson.fromJson(payload, JsonObject::class.java) }.getOrNull()
                ?: throw XingDunApiException(null, response.code, appContext.getString(R.string.xingdun_error_response_format))
            val code = envelope.get("code")?.takeUnless { it.isJsonNull }?.asInt ?: -1
            if (code != 0 && code != 200) {
                throw apiException(payload, response.code)
            }
        }

    private fun replayRequest(request: Request, session: XingDunStoredSession): Request {
        if (!sessionStore.isBoundToCurrentEnterprise(session)) {
            throw IllegalStateException(appContext.getString(R.string.xingdun_error_company_mismatch))
        }
        return request.newBuilder()
            .header("Authorization", "${session.tokenType} ${session.accessToken}")
            .build()
    }

    private fun apiException(payload: String, status: Int): XingDunApiException {
        val json = runCatching { gson.fromJson(payload, JsonObject::class.java) }.getOrNull()
        val message = json?.get("message")?.takeUnless { it.isJsonNull }?.asString
            ?: when (status) {
                401 -> appContext.getString(R.string.xingdun_session_expired)
                429 -> appContext.getString(R.string.xingdun_error_rate_limited)
                in 500..599 -> appContext.getString(R.string.xingdun_error_service_unavailable)
                else -> appContext.getString(R.string.xingdun_error_request_failed, status)
            }
        return XingDunApiException(
            businessCode = json?.get("code")?.takeUnless { it.isJsonNull }?.asInt,
            httpStatus = status,
            message = message,
            traceId = json?.get("trace_id")?.takeUnless { it.isJsonNull }?.asString,
            reason = XingDunApiFailureReason.from(json),
            retryAfterMinutes = XingDunApiFailureReason.retryAfterMinutes(json)
        )
    }

    private fun endpointUrl(baseUrl: String, path: String): String =
        "${baseUrl.trimEnd('/')}/${path.trimStart('/')}"

    private fun centralBaseUrl(): String = BuildConfig.XINGDUN_API_BASE_URL.trimEnd('/')

    private fun userAgent(): String =
        "XingDunAndroid/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE}; ${Build.MODEL})"

    data class XingDunIMCredentialResponse(
        val imCredential: XingDunIMCredential? = null,
        val provider: String? = null,
        val imProvider: String? = null,
        val sdkAppId: Int? = null,
        val userId: String? = null,
        val userSig: String? = null,
        val expire: Long? = null,
        val expireAt: String? = null
    ) {
        fun resolved(): XingDunIMCredential = imCredential ?: XingDunIMCredential(
            provider = provider,
            imProvider = imProvider,
            sdkAppId = sdkAppId ?: 0,
            userId = userId.orEmpty(),
            userSig = userSig.orEmpty(),
            expire = expire,
            expireAt = expireAt
        )
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

data class XingDunUploadFile(
    val fieldName: String,
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray
)

private val QA_OPERATIONS = setOf(
    "team/detail", "friend/setBlacklist", "user/detail", "user/batch", "user/searchForFriend",
    "friend/applyUnreadCount", "team/invitationUnreadCount", "cs/identity", "message/c2cPeerState", "message/c2cRevokeAck",
    "message/c2cDelete", "message/c2cDeleted", "message/c2cDeletionDelta", "message/groupDeleted", "message/deletionSync", "message/groupDeletePermissions", "message/pins",
    "config/bootstrap", "friend/presence", "team/invitations", "friend/receivedApply", "friend/sentApply",
)
