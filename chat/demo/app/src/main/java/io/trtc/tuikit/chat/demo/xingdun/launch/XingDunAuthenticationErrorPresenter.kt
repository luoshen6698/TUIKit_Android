package io.trtc.tuikit.chat.demo.xingdun.launch

import androidx.annotation.StringRes
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import java.io.IOException
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunNetworkFailure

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
)

internal object XingDunAuthenticationErrorPresenter {
    @StringRes
    fun login(error: Throwable): Int {
        if (error is IOException) return when (XingDunNetworkFailure.from(error)) {
            XingDunNetworkFailure.DNS -> R.string.xingdun_network_dns_failed
            XingDunNetworkFailure.TIMEOUT -> R.string.xingdun_network_timeout
            XingDunNetworkFailure.TLS -> R.string.xingdun_network_tls_failed
            XingDunNetworkFailure.PERMISSION -> R.string.xingdun_network_permission_denied
            else -> R.string.xingdun_network_error
        }
        val apiError = error as? XingDunApiException ?: return R.string.xingdun_authentication_failed
        val message = apiError.message.trim()
        return when {
            apiError.businessCode == 40912 -> R.string.xingdun_login_device_limit
            apiError.businessCode == 42601 || message == "请更新客户端后重新登录 / Please update your client before signing in" ->
                R.string.xingdun_login_update_required
            apiError.businessCode == 42901 -> R.string.xingdun_registration_ip_limit
            apiError.reason == "login_ip_restricted" -> R.string.xingdun_login_ip_restricted
            apiError.httpStatus == 429 || apiError.businessCode == 429 || message.contains("频繁") || message.contains("尝试过多") ->
                R.string.xingdun_auth_rate_limited
            apiError.businessCode == 40010 -> R.string.xingdun_enterprise_lookup_required
            apiError.businessCode == 40911 -> R.string.xingdun_error_company_mismatch
            message == "用户名或密码错误或账户未注册" -> R.string.xingdun_login_invalid_credentials
            message.contains("未注册") -> R.string.xingdun_login_account_not_registered
            message.contains("禁用") || message.contains("停用") -> R.string.xingdun_login_account_disabled
            // The password login endpoint verifies the account before returning this legacy message.
            message.trimEnd('。', '.') in setOf("账号或者密码错误", "密码错误", "密码不正确") ->
                R.string.xingdun_login_wrong_password
            message.contains("密码错误") ->
                R.string.xingdun_login_invalid_credentials
            else -> R.string.xingdun_authentication_failed
        }
    }

    fun registration(error: Throwable): XingDunAuthenticationErrorPresentation {
        if (error is IOException) return XingDunAuthenticationErrorPresentation(R.string.xingdun_network_error)
        val apiError = error as? XingDunApiException
            ?: return XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_failed_safe)
        if (apiError.businessCode == 42901) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_ip_limit)
        }
        val message = apiError.message.trim()
        if (apiError.httpStatus == 429 || message.contains("频繁") || message.contains("尝试过多")) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_auth_rate_limited)
        }
        if (apiError.businessCode == 40911) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_error_company_mismatch)
        }
        if (apiError.businessCode == 42208) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_legal_version_changed)
        }
        if (apiError.businessCode == 42209) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_consent_invalid)
        }
        if (apiError.businessCode == 42601) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_client_update_required)
        }
        if (apiError.businessCode == 42210) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_client_invalid)
        }
        if (apiError.businessCode == 50020) {
            return XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_service_unavailable)
        }
        if (apiError.businessCode == 42204 && !message.contains("64")) {
            return presentation(R.string.xingdun_nickname_rejected, XingDunRegistrationField.NICKNAME)
        }
        return when {
            message.contains("用户名") && message.contains("存在") -> presentation(
                R.string.xingdun_registration_username_exists,
                XingDunRegistrationField.USERNAME
            )
            message.contains("用户名") -> presentation(
                R.string.xingdun_username_format,
                XingDunRegistrationField.USERNAME
            )
            message.contains("手机号") && message.contains("注册") -> presentation(
                R.string.xingdun_registration_phone_exists,
                XingDunRegistrationField.PHONE
            )
            message.contains("手机号") -> presentation(R.string.xingdun_phone_invalid, XingDunRegistrationField.PHONE)
            message.contains("验证码") -> presentation(R.string.xingdun_code_invalid, XingDunRegistrationField.CODE)
            message.contains("昵称") -> presentation(
                if (message.contains("64")) R.string.xingdun_nickname_too_long else R.string.xingdun_nickname_rejected,
                XingDunRegistrationField.NICKNAME
            )
            message.contains("确认密码") || message.contains("两次密码") -> presentation(
                R.string.xingdun_password_mismatch,
                XingDunRegistrationField.CONFIRM_PASSWORD
            )
            message.contains("密码") -> presentation(R.string.xingdun_registration_password_invalid, XingDunRegistrationField.PASSWORD)
            message.contains("邀请") -> presentation(R.string.xingdun_invitation_invalid, XingDunRegistrationField.INVITE_CODE)
            else -> XingDunAuthenticationErrorPresentation(R.string.xingdun_registration_failed_safe)
        }
    }

    @StringRes
    fun reset(error: Throwable): Int = when (error) {
        is IOException -> R.string.xingdun_network_error
        is XingDunApiException -> if (
            error.httpStatus == 429 || error.message.contains("频繁") || error.message.contains("尝试过多")
        ) R.string.xingdun_auth_rate_limited else R.string.xingdun_password_reset_failed_safe
        else -> R.string.xingdun_password_reset_failed_safe
    }

    @StringRes
    fun im(code: Int, description: String): Int = when {
        code == 6208 -> R.string.demo_force_offline
        code == -10108 -> R.string.xingdun_enterprise_service_unavailable
        code == 10108 -> R.string.xingdun_enterprise_service_expired
        code == -1 && description.contains("企业") -> R.string.xingdun_error_company_mismatch
        else -> R.string.xingdun_im_connection_failed
    }

    @StringRes
    fun startupIMFailure(code: Int, description: String): Int = when (im(code, description)) {
        R.string.demo_force_offline -> R.string.demo_force_offline
        R.string.xingdun_enterprise_service_unavailable -> R.string.xingdun_startup_enterprise_service_unavailable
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
