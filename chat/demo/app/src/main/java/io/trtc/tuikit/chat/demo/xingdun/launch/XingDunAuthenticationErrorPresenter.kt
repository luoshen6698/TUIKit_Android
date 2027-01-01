package io.trtc.tuikit.chat.demo.xingdun.launch

import android.content.Context
import androidx.annotation.StringRes
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAuthOutcomeUnknown
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunRegistrationCreated
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunNetworkFailure
import java.io.IOException

internal enum class XingDunRegistrationField {
    USERNAME,
    PHONE,
    CODE,
    NICKNAME,
    PASSWORD,
    CONFIRM_PASSWORD,
    INVITE_CODE
}

internal data class XingDunAuthenticationErrorPresentation(
    @StringRes val message: Int,
    val registrationField: XingDunRegistrationField? = null
) {
    val suggestLogin: Boolean
        get() = when (message) {
            R.string.auth_registration_unknown, R.string.auth_registration_created,
            R.string.auth_registration_restricted, R.string.xingdun_registration_service_unavailable -> true
            else -> false
        }
}

internal object XingDunAuthenticationErrorPresenter {
    private val legacyWait = Regex("请([1-9][0-9]{0,3})分钟后再试")

    fun waitMinutes(error: Throwable): Int? = (error as? XingDunApiException)?.let {
        it.retryAfterMinutes?.takeIf { value -> value in 1..1440 }
            ?: legacyWait.find(it.message)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { value -> value in 1..1440 }
    }

    fun text(context: Context, @StringRes id: Int, error: Throwable): String {
        if (id == R.string.xingdun_auth_rate_limited) {
            waitMinutes(error)?.let { return context.getString(R.string.auth_wait_minutes, it) }
        }
        return context.getString(id)
    }

    // Never interpolate server messages or exception details. Older servers did not send a reason.
    @StringRes
    fun common(error: Throwable): Int? {
        if (error is IOException) return when (XingDunNetworkFailure.from(error)) {
            XingDunNetworkFailure.DNS -> R.string.xingdun_network_dns_failed
            XingDunNetworkFailure.TIMEOUT -> R.string.xingdun_network_timeout
            XingDunNetworkFailure.TLS -> R.string.xingdun_network_tls_failed
            XingDunNetworkFailure.PERMISSION -> R.string.xingdun_network_permission_denied
            XingDunNetworkFailure.CONNECTION -> R.string.auth_connection_failed
            else -> R.string.xingdun_network_error
        }
        if (error !is XingDunApiException) return null
        val message = error.message.trim()
        return when (error.businessCode) {
            40010 -> if (message.contains("发布参数")) R.string.xingdun_registration_client_invalid else R.string.auth_select_company
            40310 -> if (message.contains("当前不可用")) R.string.auth_service_busy else R.string.auth_company_disabled
            40311 -> R.string.auth_company_expired
            40312 -> R.string.auth_company_brand
            40316 -> R.string.auth_registration_phone_only
            40317 -> R.string.xingdun_registration_closed
            40410 -> R.string.auth_company_missing
            40910 -> R.string.xingdun_enterprise_service_unavailable
            40911 -> R.string.xingdun_error_company_mismatch
            40912 -> R.string.xingdun_login_device_limit
            42210 -> R.string.xingdun_registration_client_invalid
            42601 -> R.string.xingdun_login_update_required
            42901 -> R.string.xingdun_registration_ip_limit
            42902, 429 -> R.string.xingdun_auth_rate_limited
            50301 -> R.string.xingdun_binding_retry
            50302 -> R.string.auth_service_busy
            else -> when {
                error.reason == "login_ip_restricted" -> R.string.xingdun_login_ip_restricted
                error.reason == "auth_rate_limited" || error.httpStatus == 429 ||
                    message.contains("频繁") || message.contains("尝试过多") -> R.string.xingdun_auth_rate_limited
                message.startsWith("请更新客户端后重新登录") -> R.string.xingdun_login_update_required
                message.startsWith("请先选择企业") -> R.string.auth_select_company
                message.contains("验证码服务暂") || message.contains("短信校验服务暂") ||
                    message.startsWith("短信服务暂") -> R.string.xingdun_binding_retry
                message.startsWith("未找到该企业") -> R.string.auth_company_missing
                message.startsWith("企业服务已停用") -> R.string.auth_company_disabled
                message.startsWith("企业服务已过期") -> R.string.auth_company_expired
                message.startsWith("企业服务暂时不可用") -> R.string.auth_service_busy
                error.httpStatus == 408 || error.httpStatus == 504 -> R.string.xingdun_network_timeout
                error.httpStatus in 500..599 || error.businessCode == 503 -> R.string.auth_service_busy
                error.businessCode == null || error.businessCode == 0 || error.businessCode == 200 -> R.string.auth_response_invalid
                else -> null
            }
        }
    }

    @StringRes
    fun recovery(error: Throwable): Int? {
        if (error is XingDunApiException) return common(error)
        // A permission or TLS failure needs user action even while automatic recovery continues.
        return common(error)?.takeIf {
            it == R.string.xingdun_network_permission_denied || it == R.string.xingdun_network_tls_failed
        }
    }

    @StringRes
    fun login(error: Throwable): Int {
        common(error)?.let { return it }
        if (error !is XingDunApiException) return R.string.xingdun_authentication_failed
        val message = error.message.trim().trimEnd('。', '.')
        return when (error.reason) {
            "account_not_registered" -> R.string.xingdun_login_account_not_registered
            "account_disabled" -> R.string.xingdun_login_account_disabled
            "wrong_password" -> R.string.xingdun_login_wrong_password
            else -> when {
                message == "用户名必须填写" -> R.string.xingdun_username_required
                message == "用户名长度为3-64个字符" -> R.string.xingdun_login_username_length
                message == "用户名只能包含字母、数字和下划线" -> R.string.xingdun_username_format
                message == "密码必须填写" -> R.string.xingdun_login_password_required
                message == "用户名或密码错误或账户未注册" -> R.string.xingdun_login_invalid_credentials
                message.contains("未注册") -> R.string.xingdun_login_account_not_registered
                message.contains("禁用") || message.contains("停用") -> R.string.xingdun_login_account_disabled
                message in setOf("账号或者密码错误", "密码错误", "密码不正确") -> R.string.xingdun_login_wrong_password
                message.contains("密码错误") -> R.string.xingdun_login_invalid_credentials
                else -> R.string.xingdun_authentication_failed
            }
        }
    }

    @StringRes
    private fun phoneError(message: String) =
        if (message == "请输入手机号" || message == "手机号必须填写") R.string.xingdun_phone_required else R.string.xingdun_phone_invalid

    @StringRes
    private fun codeError(message: String) = when {
        message.startsWith("请输入验证码") || message.contains("必须填写") -> R.string.xingdun_code_required
        message.contains("长度") -> R.string.xingdun_code_invalid
        else -> R.string.xingdun_binding_invalid
    }

    fun registration(error: Throwable): XingDunAuthenticationErrorPresentation {
        val api = error as? XingDunApiException
        val message = api?.message.orEmpty().trim()
        val code = api?.businessCode
        val general = when {
            error is XingDunAuthOutcomeUnknown -> R.string.auth_registration_unknown
            error is XingDunRegistrationCreated || code == 50022 -> R.string.auth_registration_created
            api?.reason == "login_ip_restricted" -> R.string.auth_registration_restricted
            code == 50020 -> R.string.xingdun_registration_service_unavailable
            code == 42208 -> R.string.xingdun_registration_legal_version_changed
            code == 42209 -> R.string.xingdun_registration_consent_invalid
            code == 42601 -> R.string.xingdun_registration_client_update_required
            else -> common(error)
        }
        if (general != null) return XingDunAuthenticationErrorPresentation(general)
        // Structured codes take precedence over legacy keyword matches.
        val fieldCode = when (code) {
            null, 400, 422 -> when {
                message.contains("用户名") && (message.contains("存在") || message.contains("已注册")) -> 40901
                message.contains("验证码") -> 42203
                message.contains("手机号") && message.contains("注册") -> 40902
                message.contains("手机号") -> 42202
                message.contains("用户名") -> 42201
                message.contains("昵称") -> 42204
                message.contains("确认密码") || message.contains("两次密码") -> 42206
                message.contains("密码") -> 42205
                message.contains("邀请") -> 42207
                else -> null
            }
            else -> code
        }
        return when (fieldCode) {
            40901 -> presentation(R.string.xingdun_registration_username_exists, XingDunRegistrationField.USERNAME)
            40902 -> presentation(R.string.xingdun_registration_phone_exists, XingDunRegistrationField.PHONE)
            42201 -> presentation(when {
                message.contains("长度") -> R.string.xingdun_username_length
                message.startsWith("请输入用户名") -> R.string.xingdun_username_required
                else -> R.string.xingdun_username_format
            }, XingDunRegistrationField.USERNAME)
            42202 -> presentation(phoneError(message), XingDunRegistrationField.PHONE)
            42203 -> presentation(codeError(message), XingDunRegistrationField.CODE)
            42204 -> presentation(
                if (message.contains("64")) R.string.xingdun_nickname_too_long else R.string.xingdun_nickname_rejected,
                XingDunRegistrationField.NICKNAME
            )
            42205 -> presentation(
                if (message == "请输入密码") R.string.xingdun_login_password_required else R.string.xingdun_registration_password_invalid,
                XingDunRegistrationField.PASSWORD
            )
            42206 -> presentation(
                if (message == "请再次输入密码") R.string.xingdun_confirm_password_required else R.string.xingdun_password_mismatch,
                XingDunRegistrationField.CONFIRM_PASSWORD
            )
            42207 -> presentation(R.string.xingdun_invitation_invalid, XingDunRegistrationField.INVITE_CODE)
            else -> XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_failed_safe)
        }
    }

    fun keepCooldown(@StringRes notice: Int): Boolean =
        notice == R.string.auth_delivery_unknown || notice == R.string.xingdun_auth_rate_limited

    fun expiryMinutes(seconds: Long?): Long = ((seconds?.takeIf { it in 1L..86400L } ?: 300L) + 59L) / 60L

    @StringRes
    fun verification(error: Throwable, sending: Boolean): Int {
        if (error is XingDunAuthOutcomeUnknown) return if (sending) R.string.auth_delivery_unknown else R.string.auth_reset_unknown
        val api = error as? XingDunApiException
        val message = api?.message.orEmpty().trim()
        if (api?.businessCode == 50021 || message.startsWith("密码重置结果无法确认")) return R.string.auth_reset_unknown
        common(error)?.let { return it }
        return when {
            api?.businessCode == 42202 || message.startsWith("手机号格式") || message == "手机号必须填写" -> phoneError(message)
            api?.businessCode == 42211 || message.startsWith("邮箱格式") -> R.string.xingdun_email_invalid
            sending -> R.string.auth_delivery_failed
            api?.businessCode == 42203 || message.startsWith("验证码不正确") || message.startsWith("验证码错误") ||
                message.startsWith("验证码已过期") || message.startsWith("请输入验证码") -> codeError(message)
            message == "新密码必须填写" -> R.string.xingdun_new_password_required
            message == "确认密码必须填写" -> R.string.xingdun_confirm_new_password_required
            api?.businessCode == 42206 || message.contains("两次密码") -> R.string.xingdun_password_mismatch
            api?.businessCode == 42205 || message.contains("密码长度") -> R.string.ta_reset_password_length
            else -> R.string.xingdun_password_reset_failed_safe
        }
    }

    @StringRes
    fun im(code: Int, description: String): Int = when {
        code == 6208 -> R.string.demo_force_offline
        code == -10108 -> R.string.xingdun_enterprise_service_unavailable
        code == 10108 -> R.string.xingdun_enterprise_service_expired
        code == -1 && (description.contains("企业") || description.contains("企業") ||
            description.contains("enterprise", ignoreCase = true) || description.contains("المؤسسة")) ->
            R.string.xingdun_error_company_mismatch
        else -> R.string.xingdun_im_connection_failed
    }

    @StringRes
    fun startupIMFailure(code: Int, description: String): Int = when (im(code, description)) {
        R.string.demo_force_offline -> R.string.demo_force_offline
        R.string.xingdun_enterprise_service_unavailable -> R.string.xingdun_startup_enterprise_service_unavailable
        R.string.xingdun_enterprise_service_expired -> R.string.auth_startup_expired
        R.string.xingdun_error_company_mismatch -> R.string.xingdun_error_company_mismatch
        else -> R.string.xingdun_startup_recovering_session
    }

    private fun presentation(
        @StringRes message: Int,
        field: XingDunRegistrationField
    ) = XingDunAuthenticationErrorPresentation(message, field)
}

internal object XingDunInteractiveIMLoginRetryPolicy {
    const val RETRY_DELAY_MILLIS = 1_200L

    fun shouldRetry(retriesRemaining: Int, code: Int): Boolean =
        retriesRemaining > 0 && code != 6208 && code != 10108 && code != -10108
}
