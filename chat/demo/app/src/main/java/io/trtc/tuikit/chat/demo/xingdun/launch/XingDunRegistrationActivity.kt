package io.trtc.tuikit.chat.demo.xingdun.launch

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ProgressBar
import android.widget.FrameLayout
import android.view.Gravity
import android.graphics.Typeface
import android.os.Build
import io.trtc.tuikit.chat.demo.xingdun.features.travel.TravelFlow
import io.trtc.tuikit.chat.demo.xingdun.features.travel.TravelUi
import io.trtc.tuikit.chat.demo.xingdun.legal.XingDunLegalActivity
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.CancellationException
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.trtc.tuikit.atomicx.theme.tokens.ColorTokens
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.login.BaseLoginActivity
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunStoredSession
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunQRCodeParser
import io.trtc.tuikit.chat.demo.xingdun.routing.XingDunQRCodeRoute
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunTenantSessionCoordinator
import kotlinx.coroutines.launch

class XingDunRegistrationActivity : BaseLoginActivity() {
    private lateinit var bootstrap: XingDunBootstrapConfiguration
    private lateinit var status: TextView
    private lateinit var accountTab: Button
    private lateinit var phoneTab: Button
    private lateinit var accountGroup: LinearLayout
    private lateinit var phoneGroup: LinearLayout
    private lateinit var username: EditText
    private lateinit var phone: EditText
    private lateinit var code: EditText
    private lateinit var nickname: EditText
    private lateinit var password: EditText
    private lateinit var confirmation: EditText
    private lateinit var inviteCode: EditText
    private lateinit var agreementConsent: CheckBox
    private lateinit var primaryAction: View
    private lateinit var primaryActionLabel: TextView
    private lateinit var formUi: TravelAuthForm
    private lateinit var sendCode: Button
    private var cooldown: CountDownTimer? = null
    private var codeCooldown = XingDunResetCodeCooldown()
    private var phoneOnly = false
    private var policyReady = false
    private var pendingInvitation: String? = null
    private val invitationFormat = Regex("^[23456789abcdefghjkmnpqrstuvwxyz]{6,20}$")
    private var phoneMode = false
    private var loading = false
    private var pendingSession: XingDunStoredSession? = null

    private val qrScanner = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let(::applyScannedInvitation)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val selected = XingDunSessionManager.currentEnterprise()
        if (selected == null) {
            finish()
            return
        }
        bootstrap = selected
        setContentView(R.layout.xingdun_activity_registration)
        val deadlines = savedInstanceState?.getBundle("registration_code_deadlines")
        val now = SystemClock.elapsedRealtime()
        codeCooldown = XingDunResetCodeCooldown(deadlines?.keySet()?.associateWith { deadlines.getLong(it) }
            ?.filterValues { it > now && it <= now + 60_000L }?.toMutableMap() ?: mutableMapOf())
        bindViews()
        formUi = TravelAuthForm(this)
        bindBrand()
        bindActions()
        if (savedInstanceState?.getBoolean(STATE_PENDING_SESSION) == true) {
            pendingSession = XingDunSessionManager.currentSession()
            updatePendingState()
        }
        pendingInvitation = intent?.dataString
        if (pendingSession == null) loadRegistrationPolicy() else updateEnabled()
    }

    private fun loadRegistrationPolicy(explainChange: Boolean = false) {
        policyReady = false
        val fields = status.parent as View
        fields.visibility = View.INVISIBLE
        lifecycleScope.launch {
            try {
                val fresh = XingDunSessionManager.discoverEnterprise(bootstrap.companyCode, null)
                require(fresh.registrationMode in listOf(null, "default", "phone"))
                bootstrap = fresh
                if (fresh.registrationEnabled == false) {
                    showRegistrationClosed()
                    return@launch
                }
                updateInvitationField()
                pendingInvitation?.let {
                    pendingInvitation = null
                    applyScannedInvitation(it)
                }
                phoneOnly = fresh.registrationMode == "phone"
                updateMode(phoneOnly)
                if (explainChange) status.setText(if (phoneOnly) R.string.auth_registration_phone_only else R.string.auth_policy_updated)
                (accountTab.parent as View).visibility = if (phoneOnly) View.GONE else View.VISIBLE
                policyReady = true
                fields.visibility = View.VISIBLE
                updateEnabled()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!isFinishing && !isDestroyed) {
                    val notice = XingDunAuthenticationErrorPresenter.common(error) ?: R.string.xingdun_registration_policy_unavailable
                    androidx.appcompat.app.AlertDialog.Builder(this@XingDunRegistrationActivity)
                        .setMessage(XingDunAuthenticationErrorPresenter.text(this@XingDunRegistrationActivity, notice, error))
                        .setPositiveButton(R.string.xingdun_retry) { _, _ -> loadRegistrationPolicy() }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
                        .setOnCancelListener { finish() }
                        .show()
                }
            }
        }
    }

    override fun applyThemeColors(colors: ColorTokens) = Unit

    private fun bindViews() {
        status = findViewById(R.id.xingdun_registration_status)
        accountTab = findViewById(R.id.xingdun_registration_account_tab)
        phoneTab = findViewById(R.id.xingdun_registration_phone_tab)
        accountGroup = findViewById(R.id.xingdun_registration_account_group)
        phoneGroup = findViewById(R.id.xingdun_registration_phone_group)
        username = findViewById(R.id.xingdun_registration_username)
        phone = findViewById(R.id.xingdun_registration_phone)
        code = findViewById(R.id.xingdun_registration_code)
        nickname = findViewById(R.id.xingdun_registration_nickname)
        password = findViewById(R.id.xingdun_registration_password)
        confirmation = findViewById(R.id.xingdun_registration_confirm_password)
        inviteCode = findViewById(R.id.xingdun_registration_invite_code)
        agreementConsent = findViewById(R.id.xingdun_registration_consent)
        primaryAction = findViewById(R.id.xingdun_registration_primary_action)
        primaryActionLabel = findViewById(R.id.xingdun_registration_primary_action_label)
    }

    private fun bindBrand() {
        val displayName = XingDunAuthUiSupport.displayName(this, bootstrap)
        findViewById<TextView>(R.id.xingdun_registration_brand_name).text = displayName
        findViewById<XingDunEnterpriseLogoView>(R.id.xingdun_registration_logo).apply {
            contentDescription = displayName
            loadLogo(lifecycleScope, null)
        }
        val ui = TravelUi(this)
        val muted = ContextCompat.getColor(this, R.color.xingdun_registration_muted)
        val accent = ContextCompat.getColor(this, R.color.xingdun_registration_accent)
        findViewById<FrameLayout>(R.id.xingdun_registration_agreement_text).apply {
            removeAllViews()
            addView(ui.column().apply {
                addView(TextView(context).apply {
                    setText(R.string.ta_registration_consent_prefix)
                    textSize = 12f
                    setTextColor(muted)
                    setPadding(0, ui.d(8), 0, 0)
                })
                addView(TravelFlow(context, ui.d(12)).apply {
                    for ((viewId, title, privacy) in listOf(
                        Triple(R.id.travel_registration_terms, R.string.xingdun_user_agreement_link, false),
                        Triple(R.id.travel_registration_privacy, R.string.xingdun_privacy_policy_link, true)
                    )) addView(Button(context).apply {
                        id = viewId
                        text = getString(title).removeSurrounding("《", "》")
                        textSize = 12f
                        isAllCaps = false
                        typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(typeface, 600, false) else Typeface.DEFAULT_BOLD
                        setTextColor(accent)
                        setBackgroundColor(Color.TRANSPARENT)
                        minimumWidth = ui.d(48)
                        minimumHeight = ui.d(48)
                        setPadding(0, 0, 0, 0)
                        gravity = Gravity.CENTER
                        setOnClickListener {
                            if (!loading) runCatching { XingDunLegalActivity.open(this@XingDunRegistrationActivity, privacy) }
                                .onFailure { formUi.message(getString(R.string.xingdun_legal_document_unavailable), true) }
                        }
                    })
                })
            })
        }
        updateInvitationField()
    }

    private val invitationVisible: Boolean
        get() = bootstrap.showInviteCode || bootstrap.inviteCodeRequired == true

    private fun updateInvitationField() {
        TravelAuthForm.container(inviteCode)?.apply {
            visibility = if (invitationVisible) View.VISIBLE else View.GONE
            setHint(if (bootstrap.inviteCodeRequired == true) R.string.ta_invite_required else R.string.ta_invite_optional)
        }
        if (!invitationVisible) inviteCode.text.clear()
    }

    private fun showRegistrationClosed() {
        policyReady = false
        (status.parent as View).visibility = View.INVISIBLE
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setMessage(R.string.xingdun_registration_closed)
            .setPositiveButton(R.string.xingdun_login) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun invitationError(): Int? {
        if (!invitationVisible) return null
        val value = inviteCode.text.toString().trim().lowercase()
        if (value.isEmpty()) return if (bootstrap.inviteCodeRequired == true) R.string.ta_invite_missing else null
        return R.string.xingdun_invitation_invalid.takeUnless { invitationFormat.matches(value) }
    }

    private fun bindActions() {
        findViewById<View>(R.id.xingdun_registration_close).setOnClickListener { finish() }
        accountTab.setOnClickListener { updateMode(false) }
        phoneTab.setOnClickListener { updateMode(true) }
        sendCode = findViewById(R.id.xingdun_registration_get_code)
        phone.doAfterTextChanged {
            code.text?.clear()
            status.text = ""
            refreshCooldown()
            phoneGroup.visibility = if (phoneMode || !it.isNullOrBlank()) View.VISIBLE else View.GONE
        }
        sendCode.setOnClickListener {
            if (!policyReady || loading || pendingSession != null) return@setOnClickListener
            invitationError()?.let {
                formUi.error(inviteCode, it)
                formUi.reveal(inviteCode)
                return@setOnClickListener
            }
            val target = phone.text.toString().trim()
            val error = XingDunAuthenticationInputValidator.phoneError(target)
            if (error != null) {
                formUi.error(phone, error.messageResource())
                formUi.reveal(phone)
                return@setOnClickListener
            }
            val key = currentCooldownKey()
            val now = SystemClock.elapsedRealtime()
            if (codeCooldown.remaining(key, now) > 0) return@setOnClickListener
            codeCooldown.begin(key, now)
            setLoading(true, getString(R.string.xingdun_sending_verification_code))
            lifecycleScope.launch {
                try {
                    val response = XingDunSessionManager.sendRegistrationCode(bootstrap.companyCode, target)
                    setLoading(false, getString(R.string.auth_registration_code_requested,
                        XingDunAuthenticationErrorPresenter.expiryMinutes(response.expiresIn)))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val notice = XingDunAuthenticationErrorPresenter.verification(failure, sending = true)
                    if (!XingDunAuthenticationErrorPresenter.keepCooldown(notice)) codeCooldown.release(key)
                    setLoading(false, XingDunAuthenticationErrorPresenter.text(this@XingDunRegistrationActivity, notice, failure))
                    if (notice == R.string.xingdun_registration_closed) showRegistrationClosed()
                }
            }
        }
        findViewById<Button>(R.id.xingdun_registration_scan_invite).setOnClickListener {
            qrScanner.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt(getString(R.string.xingdun_scan_invitation_prompt))
                    .setBeepEnabled(false)
            )
        }
        agreementConsent.setOnCheckedChangeListener { _, _ -> updateEnabled() }
        primaryAction.setOnClickListener { submit() }
        listOf(phone, inviteCode).forEach { field -> field.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { submit(); true } else false
        } }
        findViewById<Button>(R.id.xingdun_registration_back_login).setOnClickListener { finish() }
    }

    private fun updateMode(phoneRegistration: Boolean) {
        if (pendingSession != null) return
        phoneMode = phoneOnly || phoneRegistration
        accountGroup.visibility = if (phoneMode) View.GONE else View.VISIBLE
        TravelAuthForm.container(phone)?.setHint(if (phoneMode) R.string.xingdun_phone else R.string.ta_phone_optional)
        phoneGroup.visibility = if (phoneMode || phone.text.isNotBlank()) View.VISIBLE else View.GONE
        accountTab.isSelected = !phoneMode
        phoneTab.isSelected = phoneMode
        status.text = ""
        if (phoneMode) status.setText(R.string.auth_phone_username)
    }

    private fun currentCooldownKey(): String =
        codeCooldown.key(bootstrap.companyCode, "phone", phone.text.toString())

    private fun refreshCooldown() {
        cooldown?.cancel()
        val remaining = codeCooldown.remaining(currentCooldownKey(), SystemClock.elapsedRealtime())
        sendCode.isEnabled = policyReady && !loading && pendingSession == null && remaining == 0L
        cooldown = sendCode.showCodeCooldown(remaining, ::refreshCooldown)
    }

    override fun onDestroy() {
        cooldown?.cancel()
        super.onDestroy()
    }

    private fun submit() {
        if (loading) return
        formUi.hideKeyboard()
        pendingSession?.let {
            loginToIM(it)
            return
        }
        if (!policyReady) return
        val identifier = if (phoneMode) phone.text.toString().trim() else username.text.toString().trim()
        if (!validateForm()) return
        if (!agreementConsent.isChecked) {
            formUi.message(getString(R.string.auth_registration_consent), true)
            return
        }
        setLoading(true, getString(R.string.xingdun_registering))
        lifecycleScope.launch {
            runCatching {
                if (phoneMode) {
                    XingDunSessionManager.registerByPhone(
                        bootstrap.companyCode,
                        identifier,
                        code.text.toString(),
                        password.text.toString(),
                        confirmation.text.toString(),
                        nickname.text.toString(),
                        inviteCode.text.toString().trim().lowercase().takeIf { invitationVisible }.orEmpty()
                    )
                } else {
                    XingDunSessionManager.register(
                        bootstrap.companyCode,
                        identifier,
                        password.text.toString(),
                        confirmation.text.toString(),
                        nickname.text.toString(),
                        inviteCode.text.toString().trim().lowercase().takeIf { invitationVisible }.orEmpty(),
                        phone.text.toString(),
                        code.text.toString()
                    )
                }
            }.onSuccess { session ->
                pendingSession = session
                clearSensitiveInputs()
                updatePendingState()
                formUi.message(getString(if (phoneMode) R.string.auth_phone_registered else R.string.ta_registered))
                loginToIM(session)
            }.onFailure { errorValue ->
                if (errorValue is CancellationException) throw errorValue
                val businessCode = (errorValue as? XingDunApiException)?.businessCode
                if (businessCode == 40317) {
                    setLoading(false, "")
                    showRegistrationClosed()
                    return@launch
                }
                if (businessCode == 42207 && inviteCode.text.isNullOrBlank()) {
                    bootstrap = bootstrap.copy(inviteCodeRequired = true)
                    updateInvitationField()
                    setLoading(false, "")
                    formUi.error(inviteCode, R.string.ta_invite_missing)
                    formUi.reveal(inviteCode)
                    return@launch
                }
                if (businessCode == 40316) {
                    setLoading(false, "")
                    loadRegistrationPolicy(explainChange = true)
                    return@launch
                }
                val presentation = XingDunAuthenticationErrorPresenter.registration(errorValue)
                setLoading(false, "")
                val message = XingDunAuthenticationErrorPresenter.text(this@XingDunRegistrationActivity, presentation.message, errorValue)
                when {
                    presentation.suggestLogin -> {
                        val detail = if (phoneMode) message + "\n" + getString(R.string.auth_phone_username_recover) else message
                        status.text = detail
                        androidx.appcompat.app.AlertDialog.Builder(this@XingDunRegistrationActivity)
                            .setMessage(detail)
                            .setPositiveButton(R.string.xingdun_back_to_login) { _, _ -> finish() }
                            .show()
                    }
                    presentation.registrationField != null -> focusRegistrationField(presentation.registrationField, presentation.message)
                    else -> status.text = message
                }
            }
        }
    }

    private fun validateForm(): Boolean {
        formUi.clearErrors()
        val checks = mutableListOf<Pair<EditText, XingDunAuthenticationInputError?>>()
        if (!phoneMode) checks += username to XingDunAuthenticationInputValidator.usernameError(username.text.toString())
        if (phoneMode || phone.text.isNotBlank()) {
            checks += phone to XingDunAuthenticationInputValidator.phoneError(phone.text.toString())
            checks += code to XingDunAuthenticationInputValidator.codeError(code.text.toString())
        }
        checks += password to when {
            password.text.isEmpty() -> XingDunAuthenticationInputError.PASSWORD_REQUIRED
            !TravelAuthPolicy.validPassword(password.text.toString()) -> XingDunAuthenticationInputError.PASSWORD_LENGTH
            else -> null
        }
        checks += confirmation to XingDunAuthenticationInputValidator.confirmationError(password.text.toString(), confirmation.text.toString())
        checks += nickname to XingDunAuthenticationInputError.NICKNAME_LENGTH.takeIf { nickname.text.toString().trim().length > 20 }
        checks.forEach { (field, error) -> if (error != null) formUi.error(field, error.messageResource()) }
        val inviteError = invitationError()
        if (inviteError != null) formUi.error(inviteCode, inviteError)
        val first = checks.firstOrNull { it.second != null }?.first ?: inviteCode.takeIf { inviteError != null }
        first?.let(formUi::reveal)
        return first == null
    }

    private fun loginToIM(session: XingDunStoredSession) {
        setLoading(true, getString(R.string.xingdun_connecting_im))
        performLogin(
            session.sdkAppId,
            session.timUserId,
            session.userSig,
            onFailure = { code, description ->
                val reason = getString(XingDunAuthenticationErrorPresenter.im(code, description))
                setLoading(false, getString(R.string.auth_registered_im_failed, reason))
            }
        )
    }

    private fun applyScannedInvitation(payload: String) {
        val route = runCatching { XingDunQRCodeParser.parse(payload) }.getOrNull()
        if (route !is XingDunQRCodeRoute.Invitation) {
            status.setText(R.string.xingdun_qr_unrecognized)
            return
        }
        if (route.companyCode != null && !route.companyCode.equals(bootstrap.companyCode, ignoreCase = true)) {
            switchToInvitationEnterprise(route)
            return
        }
        if (!invitationVisible) return
        inviteCode.setText(route.code)
        status.setText(R.string.xingdun_invitation_applied)
    }

    private fun setLoading(value: Boolean, message: String) {
        loading = value
        status.text = message
        primaryActionLabel.visibility = if (value) View.INVISIBLE else View.VISIBLE
        findViewById<ProgressBar>(R.id.travel_registration_progress).apply {
            visibility = if (value) View.VISIBLE else View.GONE
            contentDescription = message
        }
        updateEnabled()
    }

    private fun updateEnabled() {
        refreshCooldown()
        primaryAction.isEnabled = !loading
        primaryAction.alpha = if(loading).55f else 1f
        listOf(username,phone,code,nickname,password,confirmation,inviteCode,agreementConsent).forEach { it.isEnabled = !loading && pendingSession == null }
        findViewById<Button>(R.id.xingdun_registration_back_login).isEnabled = !loading
        listOf(R.id.travel_registration_terms, R.id.travel_registration_privacy).forEach {
            findViewById<View>(it).isEnabled = !loading
        }
        listOf(accountTab, phoneTab).forEach { it.isEnabled = !loading && pendingSession == null }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_PENDING_SESSION, pendingSession != null)
        outState.putBundle("registration_code_deadlines", Bundle().apply {
            codeCooldown.snapshot(SystemClock.elapsedRealtime()).forEach { (key, deadline) -> putLong(key, deadline) }
        })
        super.onSaveInstanceState(outState)
    }

    private fun clearSensitiveInputs() {
        password.text?.clear()
        confirmation.text?.clear()
        code.text?.clear()
    }

    private fun updatePendingState() {
        primaryActionLabel.setText(if (pendingSession == null) R.string.xingdun_create_account else R.string.xingdun_continue_login)
        primaryAction.contentDescription = primaryActionLabel.text
        updateEnabled()
    }

    private fun focusRegistrationField(field: XingDunRegistrationField, message: Int) {
        val input = when (field) {
            XingDunRegistrationField.USERNAME -> username
            XingDunRegistrationField.PHONE -> phone
            XingDunRegistrationField.CODE -> code
            XingDunRegistrationField.NICKNAME -> nickname
            XingDunRegistrationField.PASSWORD -> password
            XingDunRegistrationField.CONFIRM_PASSWORD -> confirmation
            XingDunRegistrationField.INVITE_CODE -> inviteCode
        }
        if (input.isShown) {
            formUi.error(input, message)
            formUi.reveal(input)
        } else status.setText(message)
    }

    private fun switchToInvitationEnterprise(invitation: XingDunQRCodeRoute.Invitation) {
        val uri = Uri.Builder()
            .scheme("xingdun")
            .authority("invite")
            .appendQueryParameter("code", invitation.code)
            .appendQueryParameter("company_code", invitation.companyCode)
            .build()
        setLoading(true, getString(R.string.xingdun_switching_enterprise))
        XingDunTenantSessionCoordinator.switchEnterprise {
            startActivity(Intent(this, XingDunEnterpriseAccessActivity::class.java).apply {
                data = uri
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            finish()
        }
    }

    private fun XingDunAuthenticationInputError.messageResource(): Int = when (this) {
        XingDunAuthenticationInputError.USERNAME_REQUIRED -> R.string.xingdun_username_required
        XingDunAuthenticationInputError.USERNAME_LENGTH -> R.string.xingdun_username_length
        XingDunAuthenticationInputError.USERNAME_FORMAT -> R.string.xingdun_username_format
        XingDunAuthenticationInputError.PHONE_REQUIRED -> R.string.xingdun_phone_required
        XingDunAuthenticationInputError.PHONE_FORMAT -> R.string.xingdun_phone_invalid
        XingDunAuthenticationInputError.CODE_REQUIRED -> R.string.xingdun_code_required
        XingDunAuthenticationInputError.CODE_FORMAT -> R.string.xingdun_code_invalid
        XingDunAuthenticationInputError.NICKNAME_LENGTH -> R.string.ta_nickname_limit
        XingDunAuthenticationInputError.PASSWORD_LENGTH -> R.string.ta_password_length
        XingDunAuthenticationInputError.PASSWORD_REQUIRED -> R.string.xingdun_login_password_required
        XingDunAuthenticationInputError.CONFIRM_PASSWORD_REQUIRED -> R.string.xingdun_confirm_password_required
        XingDunAuthenticationInputError.PASSWORD_MISMATCH -> R.string.xingdun_password_mismatch
        else -> R.string.xingdun_registration_fields_invalid
    }

    companion object {
        private const val STATE_PENDING_SESSION = "pending_registration_session"
    }
}
