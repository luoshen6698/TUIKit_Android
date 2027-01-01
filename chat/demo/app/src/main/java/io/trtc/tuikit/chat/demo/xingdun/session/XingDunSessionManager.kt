package io.trtc.tuikit.chat.demo.xingdun.session

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import com.google.gson.JsonObject
import com.tencent.mmkv.MMKV
import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.network.retainedSessionRoute
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunXyf01Routes
import okhttp3.HttpUrl.Companion.toHttpUrl
import io.trtc.tuikit.chat.demo.xingdun.network.API_158
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAccountDeletionStatus
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiClient
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunRegistrationCreated
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAuthResponse
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunClientReleaseIdentity
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunIMCredential
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunLoginRequest
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunPhoneRegisterRequest
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunRegisterRequest
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunResetCodeResponse
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunResetPasswordRequest
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunSendResetCodeRequest
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunStoredSession
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunVersionCheckResult
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunVersionGate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.time.Instant
import java.util.UUID

object XingDunSessionManager {

    const val USER_AGREEMENT_VERSION = io.trtc.tuikit.chat.demo.xingdun.legal.XingDunLegalDocuments.USER_AGREEMENT_VERSION
    const val PRIVACY_VERSION = io.trtc.tuikit.chat.demo.xingdun.legal.XingDunLegalDocuments.PRIVACY_POLICY_VERSION

    private lateinit var store: XingDunSessionStore
    private lateinit var client: XingDunApiClient
    private lateinit var appContext: Context
    private val refreshMutex = Mutex()
    private val enterpriseReads =
        io.trtc.tuikit.chat.demo.xingdun.network.XingDunRequestCoalescer<Pair<String?, String?>, XingDunBootstrapConfiguration>()
    private val authenticationCommitGate = XingDunAuthenticationCommitGate()
    private lateinit var accessTokenRecoveryCoordinator: XingDunAccessTokenRecoveryCoordinator

    fun initialize(context: Context) {
        if (::store.isInitialized) return
        appContext = context.applicationContext
        store = XingDunSessionStore(context.applicationContext)
        client = XingDunApiClient(context.applicationContext, store)
        accessTokenRecoveryCoordinator = XingDunAccessTokenRecoveryCoordinator(
            loadCurrentSession = store::loadBoundSession,
            refreshCurrentSession = ::refreshSessionAfterUnauthorized,
            mutex = refreshMutex,
        )
        client.configureAuthenticatedSessionRecovery(
            recoverSession = accessTokenRecoveryCoordinator::recover,
            rejectSession = ::rejectSessionIfCurrent,
        )
    }

    fun currentSession(): XingDunStoredSession? = if (::store.isInitialized) store.loadBoundSession() else null

    private val uiSessionCache by lazy {
        XingDunUiSessionCache(::currentMessageReadStamp) {
            if (::store.isInitialized) store.loadDisplayBoundSession() else null
        }
    }

    internal fun currentUiSession(): XingDunUiSession? = uiSessionCache.current()


    internal fun currentAuthenticationGeneration(): Long? =
        if (currentSession() != null) authenticationCommitGate.currentGeneration() else null

    /** Non-secret publication stamp. Reads never enter the authentication writer monitor or Keystore. */
    internal fun currentMessageReadStamp(): XingDunSessionReadStamp? {
        if (!::store.isInitialized || XingDunTenantSessionCoordinator.isLeaving()) return null
        val revision = store.currentReadRevision() ?: return null
        val generation = authenticationCommitGate.currentReadGeneration() ?: return null
        return if (revision == store.currentReadRevision() && generation == authenticationCommitGate.currentReadGeneration())
            XingDunSessionReadStamp(revision, generation) else null
    }

    /** Caller uses IO. The credentials exist only in this local return value, never a global cache. */
    internal fun readMessageSessionSnapshot(): Pair<XingDunSessionReadStamp, XingDunStoredSession>? {
        if (!::store.isInitialized) return null
        return readConsistentSessionSnapshot(::currentMessageReadStamp, store::loadDisplayBoundSession)
    }

    internal fun commitIfAuthenticationGeneration(generation: Long, action: () -> Unit) {
        authenticationCommitGate.commitLocalState(generation) {
            check(currentSession() != null) { "Session ended" }
            action()
        }
    }

    fun hasStoredSession(): Boolean = ::store.isInitialized && store.hasStoredSession()

    fun currentEnterprise(): XingDunBootstrapConfiguration? {
        if (!::store.isInitialized) return null
        val enterprise = store.loadEnterprise() ?: return null
        val hasPushSnapshot = runCatching { enterprise.push }.getOrNull() != null
        val tenantIdentity = runCatching { XingDunTenantBoundary.identity(enterprise) }.getOrNull()
        if (tenantIdentity == null || !hasPushSnapshot) {
            // An unreadable/incomplete cached bootstrap is not a confirmed tenant change.
            // Keep encrypted records for recovery, but do not expose an unbound session.
            return null
        }
        return enterprise
    }

    fun deviceId(): String = store.deviceId()

    internal fun apiClient(): XingDunApiClient = client

    internal val rememberedLoginConsentVersion: String
        get() = "$USER_AGREEMENT_VERSION|$PRIVACY_VERSION" +
            BuildConfig.LOCAL_DOCUMENT_REVISION.let { if (it.isEmpty()) "" else "|$it" }

    private fun registrationEvidenceId(): String {
        val revision = BuildConfig.LOCAL_DOCUMENT_REVISION
        return if (revision.isEmpty()) "android:${store.deviceId()}:${UUID.randomUUID()}".take(64)
        else "android:${BuildConfig.XINGDUN_APP_CODE}:$revision:${UUID.randomUUID()}".take(64)
    }

    internal fun setRememberLoginEnabled(enabled: Boolean) = store.setRememberLoginEnabled(enabled)

    internal fun currentRememberedLoginScope(): String? = rememberedScopeFor(currentEnterprise())

    internal fun rememberedScopeFor(configuration: XingDunBootstrapConfiguration?): String? = configuration?.let { bootstrap ->
        rememberedLoginScope(XingDunTenantBoundary.identity(bootstrap)?.key, resolveApiBaseUrl(bootstrap))
    }

    internal fun rememberedLogin(scope: String? = currentRememberedLoginScope()): XingDunRememberedLogin? = store.rememberedLogin(scope)

    internal fun forgetRememberedPassword() = store.forgetRememberedPassword(currentRememberedLoginScope())

    suspend fun resolveEnterprise(
        companyCode: String?,
        domain: String?
    ): XingDunBootstrapConfiguration {
        val bootstrap = discoverEnterprise(companyCode, domain)
        selectEnterprise(bootstrap)
        return bootstrap
    }

    suspend fun discoverEnterprise(
        companyCode: String?,
        domain: String?
    ): XingDunBootstrapConfiguration {
        val normalizedCode = companyCode?.let(::normalizedCompanyCode)
        val normalizedDomain = domain?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
        require(normalizedCode != null || normalizedDomain != null || (companyCode == null && domain == null)) {
            message(R.string.xingdun_enterprise_lookup_required)
        }
        val bootstrap = enterpriseReads.run(normalizedCode to normalizedDomain) {
            client.resolveEnterprise(normalizedCode, normalizedDomain)
        }
        validateBootstrap(bootstrap, normalizedCode)
        return bootstrap
    }

    fun selectEnterprise(bootstrap: XingDunBootstrapConfiguration) {
        validateBootstrap(bootstrap, bootstrap.companyCode)
        val selectedIdentity = requireNotNull(XingDunTenantBoundary.identity(bootstrap))
        authenticationCommitGate.updateContext(
            isSameContext = {
                runCatching { XingDunTenantBoundary.identity(store.loadEnterprise())?.matches(selectedIdentity) }
                    .getOrDefault(false) == true
            },
            action = { storeEnterprise(bootstrap) },
        )
    }

    /** Read the server-owned login policy without persisting an unresolved/default selection. */
    suspend fun startupConfiguration(): XingDunBootstrapConfiguration {
        val value = enterpriseReads.run(null to null) { client.resolveEnterprise(null, null) }
        if (value.configured) validateBootstrap(value, value.companyCode)
        return value
    }

    suspend fun attemptSimpleEnterprise(): XingDunBootstrapConfiguration? {
        val bootstrap = discoverEnterprise(null, null)
        if (!bootstrap.mode.equals("simple", ignoreCase = true)) return null
        selectEnterprise(bootstrap)
        return bootstrap
    }

    suspend fun refreshSelectedEnterprise(fromForeground: Boolean = false): XingDunBootstrapConfiguration? {
        val selected = store.loadEnterprise() ?: return null
        val owner = if (fromForeground && XingDunXyf01Routes.applies(selected)) {
            currentMessageReadStamp()?.authenticationGeneration ?: throw CancellationException("Session changing")
        } else null
        val refreshed = discoverEnterprise(selected.companyCode, null)
        currentCoroutineContext().ensureActive()
        if (store.loadEnterprise()?.companyCode != selected.companyCode) {
            throw CancellationException("Enterprise selection changed")
        }
        val selectedIdentity = XingDunTenantBoundary.identity(selected)
        val refreshedIdentity = XingDunTenantBoundary.identity(refreshed)
        require(selectedIdentity != null && refreshedIdentity != null && selectedIdentity.matches(refreshedIdentity)) {
            message(R.string.xingdun_error_company_mismatch)
        }
        if (owner == null) {
            selectEnterprise(refreshed)
        } else {
            // Serialize with login/logout, but leave the session readable on
            // picker return. Only selectEnterprise needs the writer barrier.
            authenticationCommitGate.commitLocalState(owner) {
                val stamp = currentMessageReadStamp() ?: throw CancellationException("Session changing")
                if (store.loadEnterprise() != selected) throw CancellationException("Enterprise selection changed")
                val unchanged = unchangedPilotRefresh(selected, refreshed, store::load)
                if (currentMessageReadStamp() != stamp) throw CancellationException("Session changed")
                if (!unchanged) selectEnterprise(refreshed)
            }
        }
        return refreshed
    }

    fun shouldRetainCachedEnterprise(error: Throwable): Boolean = when (error) {
        is CancellationException -> true
        is IOException -> true
        // The public directory also wraps outages in HTTP 200. An unreadable
        // gateway page is not an enterprise decision and must not revoke a login.
        is XingDunApiException -> when (error.businessCode) {
            40010, 40310, 40311, 40312, 40410, 40910, 40911 -> false
            null, 408, 429, 42902, 50302, in 500..599 -> true
            else -> error.httpStatus == 429 || (error.httpStatus ?: 500) >= 500
        }
        else -> false
    }

    suspend fun bootstrap(companyCode: String): XingDunBootstrapConfiguration {
        val code = normalizedCompanyCode(companyCode)
        store.loadEnterprise()?.takeIf { it.companyCode.equals(code, ignoreCase = true) }?.let {
            validateBootstrap(it, code)
            return it
        }
        return resolveEnterprise(code, null)
    }

    private fun validateBootstrap(bootstrap: XingDunBootstrapConfiguration, requestedCode: String?) {
        require(XingDunClientReleaseIdentity.acceptsBrand(bootstrap.appCode)) { message(R.string.xingdun_error_company_mismatch) }
        require(bootstrap.configured) { message(R.string.xingdun_error_im_not_configured) }
        require(bootstrap.imProvider.equals("tencent", ignoreCase = true)) { message(R.string.xingdun_error_im_provider) }
        require(bootstrap.companyCode.isNotBlank()) { message(R.string.xingdun_error_company_mismatch) }
        require(bootstrap.company?.code?.equals(bootstrap.companyCode, ignoreCase = true) == true) {
            message(R.string.xingdun_error_company_mismatch)
        }
        require((bootstrap.company?.id ?: 0) > 0) { message(R.string.xingdun_error_company_mismatch) }
        if (requestedCode != null) {
            require(bootstrap.companyCode.equals(requestedCode, ignoreCase = true)) {
                message(R.string.xingdun_error_company_mismatch)
            }
        }
        require(bootstrap.sdkAppId > 0) { message(R.string.xingdun_error_sdk_app_id) }
        val primary = resolveApiBaseUrl(bootstrap)
        validateBaseUrl(primary)
        require(XingDunXyf01Routes.validPrimary(primary.toHttpUrl(), bootstrap)) {
            message(R.string.xingdun_error_company_mismatch)
        }
    }

    private fun storeEnterprise(bootstrap: XingDunBootstrapConfiguration) {
        store.saveEnterprise(bootstrap)
        XingDunReadReceiptFeatureSynchronizer.apply(bootstrap)
        val session = XingDunSessionBindingPolicy.resolve(store.load(), bootstrap, store::clearSession) ?: return
        store.save(sessionWithEnterprise(session, bootstrap))
    }

    internal fun unchangedPilotRefresh(
        current: XingDunBootstrapConfiguration,
        refreshed: XingDunBootstrapConfiguration,
        loadSession: () -> XingDunStoredSession?
    ): Boolean {
        if (!XingDunXyf01Routes.applies(refreshed) || current != refreshed) return false
        val session = loadSession() ?: return false
        return XingDunTenantBoundary.matches(session, refreshed) && session == sessionWithEnterprise(session, refreshed)
    }

    private fun sessionWithEnterprise(session: XingDunStoredSession, bootstrap: XingDunBootstrapConfiguration) =
        session.copy(
            companyName = bootstrap.company?.name?.takeIf(String::isNotBlank) ?: session.companyName,
            apiBaseUrl = retainedSessionRoute(resolveApiBaseUrl(bootstrap), session.apiBaseUrl, bootstrap.backupDomains),
            companyId = bootstrap.company?.id,
            push = bootstrap.push,
            features = bootstrap.features,
            privacy = bootstrap.privacy
        )

    suspend fun login(companyCode: String, username: String, password: String): XingDunStoredSession {
        val ticket = authenticationCommitGate.begin()
        val (bootstrap, route) = authenticationBootstrap(companyCode, ticket)
        val response = client.login(
            route,
            XingDunLoginRequest(username.trim(), password, normalizedCompanyCode(companyCode))
        )
        return persistAuthentication(ticket, bootstrap, route, response, username, password)
    }

    suspend fun register(
        companyCode: String,
        username: String,
        password: String,
        confirmPassword: String,
        nickname: String,
        inviteCode: String?,
        phone: String? = null,
        code: String? = null
    ): XingDunStoredSession {
        val ticket = authenticationCommitGate.begin()
        val (bootstrap, route) = authenticationBootstrap(companyCode, ticket)
        val response = client.register(
            route,
            XingDunRegisterRequest(
                username = username.trim(),
                phone = phone?.trim()?.takeIf(String::isNotEmpty),
                code = code?.takeIf { !phone.isNullOrBlank() },
                password = password,
                confirmPassword = confirmPassword,
                nickname = nickname.trim(),
                inviteCode = inviteCode?.trim()?.takeIf(String::isNotEmpty),
                companyCode = normalizedCompanyCode(companyCode),
                adultDeclaration = true,
                consent = true,
                userAgreementVersion = USER_AGREEMENT_VERSION,
                privacyPolicyVersion = PRIVACY_VERSION,
                consentEvidenceId = registrationEvidenceId()
            )
        )
        return persistRegistration(ticket, bootstrap, route, response, username, password)
    }

    suspend fun registerByPhone(
        companyCode: String,
        phone: String,
        code: String,
        password: String,
        confirmPassword: String,
        nickname: String,
        inviteCode: String?
    ): XingDunStoredSession {
        val ticket = authenticationCommitGate.begin()
        val (bootstrap, route) = authenticationBootstrap(companyCode, ticket)
        val response = client.registerByPhone(
            route,
            XingDunPhoneRegisterRequest(
                phone = phone.trim(),
                code = code.trim(),
                password = password,
                confirmPassword = confirmPassword,
                nickname = nickname.trim().takeIf(String::isNotEmpty),
                inviteCode = inviteCode?.trim()?.takeIf(String::isNotEmpty),
                companyCode = normalizedCompanyCode(companyCode),
                adultDeclaration = true,
                consent = true,
                userAgreementVersion = USER_AGREEMENT_VERSION,
                privacyPolicyVersion = PRIVACY_VERSION,
                consentEvidenceId = registrationEvidenceId()
            )
        )
        return persistRegistration(ticket, bootstrap, route, response, phone, password)
    }

    private suspend fun persistRegistration(
        ticket: Long, bootstrap: XingDunBootstrapConfiguration, route: String, response: XingDunAuthResponse,
        account: String, password: String,
    ): XingDunStoredSession = try {
        persistAuthentication(ticket, bootstrap, route, response, account, password)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        // The registration response was successful even if the local session could not be saved.
        throw XingDunRegistrationCreated(failure)
    }

    private suspend fun authenticationBootstrap(companyCode: String, ticket: Long): Pair<XingDunBootstrapConfiguration, String> {
        val code = normalizedCompanyCode(companyCode)
        // Discovery for an old attempt must not change the enterprise before its commit is checked.
        val bootstrap = store.loadEnterprise()?.takeIf { it.companyCode.equals(code, ignoreCase = true) }
            ?: discoverEnterprise(code, null)
        validateBootstrap(bootstrap, code)
        val route = client.authenticationBaseUrl(resolveApiBaseUrl(bootstrap), bootstrap)
        val coroutineContext = currentCoroutineContext()
        return authenticationCommitGate.commit(ticket) {
            coroutineContext.ensureActive()
            bootstrap to route
        }
    }

    private suspend fun persistAuthentication(
        ticket: Long,
        bootstrap: XingDunBootstrapConfiguration,
        route: String,
        response: XingDunAuthResponse,
        account: String,
        password: String,
    ): XingDunStoredSession {
        val coroutineContext = currentCoroutineContext()
        return authenticationCommitGate.commit(ticket) {
            coroutineContext.ensureActive()
            persist(bootstrap, route, response).also { session ->
                // Same ownership gate as the session: failed/replaced attempts cannot overwrite this cache.
                // Remembering is optional; an unavailable local cache must not fail a valid login.
                runCatching {
                    val scope = rememberedScopeFor(bootstrap)
                    if (scope != null && password.isNotEmpty()) {
                        // Successful authentication always remembers credentials, including old opt-outs.
                        store.setRememberLoginEnabled(true)
                        store.rememberLogin(XingDunRememberedLogin(
                            scope, session.username?.takeIf(String::isNotBlank) ?: account.trim(), password,
                            rememberedLoginConsentVersion,
                        ))
                    }
                }
            }
        }
    }

    suspend fun deletionStatus(deletionReceipt: String): XingDunAccountDeletionStatus {
        val bootstrap = currentEnterprise() ?: throw IllegalStateException(message(R.string.xingdun_enterprise_lookup_required))
        val primary = resolveApiBaseUrl(bootstrap)
        require(XingDunXyf01Routes.validPrimary(primary.toHttpUrl(), bootstrap)) {
            message(R.string.xingdun_error_company_mismatch)
        }
        val route = if (XingDunXyf01Routes.applies(bootstrap))
            client.authenticationBaseUrl(primary, bootstrap) else primary
        return client.deletionStatus(route, deletionReceipt)
    }

    suspend fun sendRegistrationCode(companyCode: String, phone: String): XingDunResetCodeResponse {
        val enterprise = bootstrap(companyCode)
        val route = client.authenticationBaseUrl(resolveApiBaseUrl(enterprise), enterprise)
        return client.sendRegistrationCode(route, normalizedCompanyCode(companyCode), phone)
    }

    suspend fun sendResetCode(
        companyCode: String,
        verifyType: String,
        target: String
    ): XingDunResetCodeResponse {
        val bootstrap = bootstrap(companyCode)
        return client.sendResetCode(
            client.authenticationBaseUrl(resolveApiBaseUrl(bootstrap), bootstrap),
            XingDunSendResetCodeRequest(
                verifyType = verifyType,
                target = target.trim(),
                companyCode = normalizedCompanyCode(companyCode)
            )
        )
    }

    suspend fun resetPassword(
        companyCode: String,
        verifyType: String,
        target: String,
        code: String,
        newPassword: String,
        confirmPassword: String
    ) {
        val bootstrap = bootstrap(companyCode)
        client.resetPassword(
            client.authenticationBaseUrl(resolveApiBaseUrl(bootstrap), bootstrap),
            XingDunResetPasswordRequest(
                verifyType = verifyType,
                target = target.trim(),
                code = code.trim(),
                newPassword = newPassword,
                confirmPassword = confirmPassword,
                companyCode = normalizedCompanyCode(companyCode)
            )
        )
        val scope = rememberedLoginScope(XingDunTenantBoundary.identity(bootstrap)?.key, resolveApiBaseUrl(bootstrap))
        store.forgetRememberedPassword(scope)
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun restore(
        preferCachedCredentials: Boolean = false,
        retainCachedCredentialsOnFailure: Boolean = true,
    ): XingDunStoredSession? = refreshMutex.withLock {
        val bound = store.loadBoundSession() ?: return null
        val plan = XingDunSessionRestorePolicy.plan(bound, System.currentTimeMillis(), preferCachedCredentials)
        // Managed refreshes select the verified transport in onBoundRoute.
        // A temporary gateway must never replace the session's canonical address.
        val enterprise = currentEnterprise()
        val existing = if (bound.companyCode == "158158" && enterprise != null &&
            !XingDunXyf01Routes.applies(bound.companyCode, bound.sdkAppId) &&
            XingDunTenantBoundary.matches(bound, enterprise) && resolveApiBaseUrl(enterprise) == API_158 &&
            (plan == XingDunSessionRestorePlan.REFRESH_SESSION || plan == XingDunSessionRestorePlan.REFRESH_IM_CREDENTIAL)
        ) {
            val route = client.authenticationBaseUrl(API_158, enterprise)
            currentCoroutineContext().ensureActive()
            requireCurrentSession(bound)
            bound.copy(apiBaseUrl = route)
        } else bound
        when (plan) {
            XingDunSessionRestorePlan.USE_CACHED -> existing
            XingDunSessionRestorePlan.EXPIRED -> {
                store.clearSession()
                null
            }
            XingDunSessionRestorePlan.REFRESH_IM_CREDENTIAL -> try {
                refreshIMCredentialLocked(existing)
            } catch (error: XingDunApiException) {
                if (error.isUnauthorized) {
                    requireCurrentSession(existing)
                    store.clearSession()
                    null
                } else {
                    throw error
                }
            }
            XingDunSessionRestorePlan.REFRESH_SESSION -> try {
                persist(existing, client.refresh(existing))
            } catch (error: XingDunApiException) {
                if (error.isUnauthorized) {
                    requireCurrentSession(existing)
                    store.clearSession()
                    null
                } else {
                    throw error
                }
            }
        }
    }

    suspend fun refreshIMCredential(): XingDunStoredSession = refreshMutex.withLock {
        val existing = store.loadBoundSession()
            ?: throw XingDunApiException(401, 401, message(R.string.xingdun_session_expired))
        refreshIMCredentialLocked(existing)
    }

    private suspend fun refreshIMCredentialLocked(existing: XingDunStoredSession): XingDunStoredSession {
        val credential = client.refreshIMCredential(existing)
        currentCoroutineContext().ensureActive()
        requireCurrentSession(existing)
        validateIMCredential(credential, existing.sdkAppId)
        require(credential.userId == existing.timUserId) { message(R.string.xingdun_error_company_mismatch) }
        return existing.copy(
            timUserId = credential.userId,
            userSig = credential.userSig,
            userSigExpiresAtMillis = credentialExpiryMillis(credential)
        ).also(store::save)
    }

    private suspend fun refreshSessionAfterUnauthorized(existing: XingDunStoredSession): XingDunStoredSession? {
        val canRefresh = !existing.refreshToken.isNullOrBlank()
        if (!canRefresh) return null
        return try {
            persist(existing, client.refresh(existing))
        } catch (error: XingDunApiException) {
            if (error.isUnauthorized) null else throw error
        }
    }

    private fun rejectSessionIfCurrent(rejected: XingDunStoredSession) {
        Handler(Looper.getMainLooper()).post {
            XingDunSessionRejectionPolicy.rejectIfCurrent(rejected, store::loadBoundSession) {
                store.clearSession()
                XingDunCredentialRecoveryCoordinator.redirectToLogin()
            }
        }
    }

    // /version/check is scoped to the installed app, not the selected tenant.
    internal val versionScope = listOf(
        BuildConfig.APPLICATION_ID, BuildConfig.XINGDUN_APP_CODE, BuildConfig.XINGDUN_ENVIRONMENT,
        BuildConfig.XINGDUN_RELEASE_CHANNEL, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE,
    ).joinToString("|")

    private val versionGate by lazy {
        val key = "xingdun.version.required.$versionScope"
        XingDunVersionGate(
            readRequired = { MMKV.defaultMMKV().decodeBool(key, false) },
            writeRequired = { MMKV.defaultMMKV().encode(key, it) },
        ) {
            client.publicGet<JsonObject>(
                "version/check",
                mapOf(
                    "platform" to "android",
                    "environment" to BuildConfig.XINGDUN_ENVIRONMENT,
                    "current_version" to BuildConfig.VERSION_NAME,
                    "current_build" to BuildConfig.VERSION_CODE.toString(),
                    "client_package" to BuildConfig.APPLICATION_ID.takeIf { BuildConfig.FLAVOR == "xuyinfangim" }
                ),
                JsonObject::class.java
            ).also(XingDunClientReleaseIdentity::verifyUpdate)
        }
    }

    internal fun updateRequired() = versionGate.required()
    suspend fun checkVersion(): XingDunVersionCheckResult = try {
        versionGate.check()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        throw IOException(appContext.getString(R.string.xingdun_about_update_failed), error)
    }

    fun clear() {
        authenticationCommitGate.invalidateAndRun {
            if (::store.isInitialized) {
                // Existing installations have no saved password. Preserve their known account only.
                runCatching {
                    store.loadBoundSession()?.let { session ->
                        val scope = rememberedScopeFor(store.loadEnterprise()?.takeIf { XingDunTenantBoundary.matches(session, it) })
                        val account = session.username?.takeIf(String::isNotBlank)
                        if (scope != null && account != null && store.rememberedLogin(scope) == null) {
                            store.rememberLogin(XingDunRememberedLogin(scope, account, "", ""))
                        }
                    }
                }
                store.clearSession()
            }
        }
    }

    fun clearEnterpriseSelection() {
        authenticationCommitGate.invalidateAndRun {
            if (::store.isInitialized) {
                store.clearSession()
                store.clearEnterprise()
                XingDunReadReceiptFeatureSynchronizer.reset()
            }
        }
    }

    private fun persist(
        bootstrap: XingDunBootstrapConfiguration,
        route: String,
        response: XingDunAuthResponse
    ): XingDunStoredSession {
        val companyCode = normalizedCompanyCode(bootstrap.companyCode)
        val tenantIdentity = requireNotNull(XingDunTenantBoundary.identity(bootstrap)) {
            message(R.string.xingdun_error_company_mismatch)
        }
        require(XingDunTenantBoundary.responseMatches(response, tenantIdentity, bootstrap.company?.id)) {
            message(R.string.xingdun_error_company_mismatch)
        }
        val credential = requireNotNull(response.imCredential) { message(R.string.xingdun_error_im_credential_missing) }
        validateIMCredential(credential, bootstrap.sdkAppId)
        val now = System.currentTimeMillis()
        val accessExpiresIn = requirePositive(response.expiresIn, message(R.string.xingdun_error_credential_expiry))
        val refreshToken = response.refreshToken?.trim()?.takeIf(String::isNotEmpty)
        val refreshExpiresAtMillis = if (refreshToken == null) {
            null
        } else {
            now + requirePositive(response.refreshExpiresIn, message(R.string.xingdun_error_credential_expiry)) * 1000L
        }
        require(response.accessToken.isNotBlank()) { message(R.string.xingdun_error_credential_missing) }
        return XingDunStoredSession(
            outboxGeneration = java.util.UUID.randomUUID().toString(),
            accessToken = response.accessToken,
            tokenType = response.tokenType?.takeIf(String::isNotBlank) ?: "Bearer",
            accessExpiresAtMillis = now + accessExpiresIn * 1000L,
            refreshToken = refreshToken,
            refreshExpiresAtMillis = refreshExpiresAtMillis,
            companyCode = companyCode,
            companyId = bootstrap.company?.id,
            companyName = response.company?.name?.takeIf(String::isNotBlank)
                ?: bootstrap.company?.name?.takeIf(String::isNotBlank)
                ?: companyCode,
            apiBaseUrl = if (XingDunXyf01Routes.applies(bootstrap)) resolveApiBaseUrl(bootstrap) else route,
            sdkAppId = bootstrap.sdkAppId,
            timUserId = credential.userId,
            userSig = credential.userSig,
            userSigExpiresAtMillis = credentialExpiryMillis(credential),
            username = response.user?.username?.takeIf(String::isNotBlank)
                ?: response.username?.takeIf(String::isNotBlank)
                ?: response.user?.nickname?.takeIf(String::isNotBlank)
                ?: credential.userId,
            nickname = response.user?.nickname?.takeIf(String::isNotBlank)
                ?: response.nickname?.takeIf(String::isNotBlank)
                ?: response.username?.takeIf(String::isNotBlank)
                ?: credential.userId,
            push = bootstrap.push,
            features = bootstrap.features,
            privacy = bootstrap.privacy
        ).also {
            storeEnterprise(bootstrap)
            store.save(it)
        }
    }

    private fun persist(existing: XingDunStoredSession, response: XingDunAuthResponse): XingDunStoredSession {
        requireCurrentSession(existing)
        val tenantIdentity = requireNotNull(XingDunTenantBoundary.identity(existing)) {
            message(R.string.xingdun_error_company_mismatch)
        }
        require(XingDunTenantBoundary.responseMatches(response, tenantIdentity, existing.companyId)) {
            message(R.string.xingdun_error_company_mismatch)
        }
        val credential = requireNotNull(response.imCredential) { message(R.string.xingdun_error_im_credential_missing) }
        validateIMCredential(credential, existing.sdkAppId)
        require(credential.userId == existing.timUserId) { message(R.string.xingdun_error_company_mismatch) }
        val now = System.currentTimeMillis()
        return existing.copy(
            accessToken = response.accessToken.takeIf(String::isNotBlank)
                ?: throw IllegalArgumentException(message(R.string.xingdun_error_credential_missing)),
            tokenType = response.tokenType?.takeIf(String::isNotBlank) ?: existing.tokenType,
            accessExpiresAtMillis = now + requirePositive(response.expiresIn, message(R.string.xingdun_error_credential_expiry)) * 1000L,
            refreshToken = response.refreshToken?.takeIf(String::isNotBlank) ?: existing.refreshToken,
            refreshExpiresAtMillis = response.refreshExpiresIn?.takeIf { it > 0 }
                ?.let { now + it * 1000L } ?: existing.refreshExpiresAtMillis,
            timUserId = credential.userId,
            userSig = credential.userSig,
            userSigExpiresAtMillis = credentialExpiryMillis(credential),
            nickname = response.user?.nickname?.takeIf(String::isNotBlank) ?: existing.nickname
        ).also(store::save)
    }

    private fun requireCurrentSession(expected: XingDunStoredSession) {
        val current = store.loadBoundSession()
        if (current == null || !XingDunAccessTokenRecoveryCoordinator.sameIdentity(current, expected) ||
            current.accessToken != expected.accessToken || current.userSig != expected.userSig
        ) {
            throw CancellationException("Session replaced while renewing credentials")
        }
    }

    private fun validateIMCredential(credential: XingDunIMCredential, expectedSDKAppId: Int) {
        require(credential.sdkAppId == expectedSDKAppId) { message(R.string.xingdun_error_company_mismatch) }
        require(credential.userId.isNotBlank() && credential.userSig.isNotBlank()) { message(R.string.xingdun_error_im_credential_missing) }
        require(credentialExpiryMillis(credential) > System.currentTimeMillis()) { message(R.string.xingdun_error_im_credential_expired) }
    }

    fun matchesCurrentIMIdentity(sdkAppId: Int, userId: String): Boolean {
        val session = currentSession() ?: return false
        return session.sdkAppId == sdkAppId && session.timUserId == userId
    }

    private fun credentialExpiryMillis(credential: XingDunIMCredential): Long {
        credential.expireAt?.let { value ->
            runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()?.let { return it }
        }
        val seconds = requirePositive(credential.expire, message(R.string.xingdun_error_credential_expiry))
        return System.currentTimeMillis() + seconds * 1000L
    }

    private fun resolveApiBaseUrl(bootstrap: XingDunBootstrapConfiguration): String =
        bootstrap.apiBaseUrl?.trim()?.takeIf(String::isNotEmpty)
            ?: bootstrap.company?.apiBaseUrl?.trim()?.takeIf(String::isNotEmpty)
            ?: BuildConfig.XINGDUN_API_BASE_URL

    private fun validateBaseUrl(value: String) {
        val uri = Uri.parse(value)
        val allowedScheme = uri.scheme.equals("https", ignoreCase = true) ||
            (BuildConfig.DEBUG && uri.scheme.equals("http", ignoreCase = true))
        require(allowedScheme && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) {
            message(R.string.xingdun_error_service_url)
        }
    }

    private fun normalizedCompanyCode(value: String): String {
        val normalized = value.trim().lowercase()
        require(normalized.length in 4..20 && normalized.all(Char::isLetterOrDigit)) { message(R.string.xingdun_error_company_code) }
        return normalized
    }

    private fun requirePositive(value: Long?, message: String): Long {
        require(value != null && value > 0) { message }
        return value
    }

    private fun message(@StringRes id: Int): String = appContext.getString(id)

}

/** Re-evaluate ownership when a queued rejection runs, not before posting it to the UI thread. */
internal object XingDunSessionRejectionPolicy {
    fun rejectIfCurrent(
        rejected: XingDunStoredSession,
        loadCurrentSession: () -> XingDunStoredSession?,
        reject: () -> Unit,
    ) {
        val current = loadCurrentSession() ?: return
        if (XingDunAccessTokenRecoveryCoordinator.sameIdentity(current, rejected) &&
            current.accessToken == rejected.accessToken
        ) {
            reject()
        }
    }
}

/** Changes on every secure-store write and on authentication begin, including same-account replacement. */
internal data class XingDunSessionReadStamp(val storageRevision: Long, val authenticationGeneration: Long)

/** A stamp obtained only after a read cannot establish that the read belonged to that stamp. */
internal fun <T> readConsistentSessionSnapshot(
    stamp: () -> XingDunSessionReadStamp?,
    read: () -> T?,
): Pair<XingDunSessionReadStamp, T>? {
    val before = stamp() ?: return null
    val value = read() ?: return null
    return if (before == stamp()) before to value else null
}
