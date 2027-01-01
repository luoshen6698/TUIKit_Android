package io.trtc.tuikit.chat.demo.xingdun.launch

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiFailureReason
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAuthOutcomeUnknown
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunRegistrationCreated
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class XingDunAuthFeedbackTest {
    private val ui = XingDunAuthenticationErrorPresenter
    private fun api(code: Int, message: String = "provider detail", reason: String? = null) =
        XingDunApiException(code, 200, message, reason = reason)

    @Test fun loginReasonsWorkWithoutMatchingServerLanguage() {
        for ((reason, notice) in mapOf(
            "account_not_registered" to R.string.xingdun_login_account_not_registered,
            "wrong_password" to R.string.xingdun_login_wrong_password,
            "account_disabled" to R.string.xingdun_login_account_disabled,
            "auth_rate_limited" to R.string.xingdun_auth_rate_limited,
            "login_ip_restricted" to R.string.xingdun_login_ip_restricted,
        )) assertEquals(notice, ui.login(api(400, reason = reason)))
    }

    @Test fun typedMinutesAndLegacyLimitsNeverExposeRawText() {
        val data = JsonObject()
        val envelope = JsonObject().apply { add("data", data) }
        data.addProperty("retry_after_minutes", 8)
        assertEquals(8, XingDunApiFailureReason.retryAfterMinutes(envelope))
        data.add("retry_after_minutes", JsonObject())
        assertNull(XingDunApiFailureReason.retryAfterMinutes(envelope))
        val limited = api(42902, "认证尝试过于频繁，请15分钟后再试")
        assertEquals(15, ui.waitMinutes(limited))
        assertEquals(4, ui.waitMinutes(XingDunApiException(42902, 200, limited.message, retryAfterMinutes = 4)))
        assertNull(ui.waitMinutes(api(42902, "private text")))
        assertNull(ui.waitMinutes(api(42902, "请1441分钟后再试")))
        assertNull(ui.waitMinutes(XingDunApiException(42902, 200, "", retryAfterMinutes = Int.MAX_VALUE)))
        assertEquals(R.string.xingdun_auth_rate_limited, ui.verification(limited, true))
        assertEquals(R.string.xingdun_auth_rate_limited, ui.verification(limited, false))
    }

    @Test fun legacyFieldsAndOutagesStayDistinctFromCredentials() {
        assertEquals(R.string.xingdun_binding_retry, ui.verification(api(400, "短信服务暂不可用，请稍后重试"), false))
        assertEquals(R.string.auth_service_busy, ui.login(api(40310, "企业服务当前不可用，请联系企业管理员")))
        assertEquals(R.string.auth_company_disabled, ui.login(api(400, "企业服务已停用，请联系企业管理员")))
        assertEquals(R.string.xingdun_phone_required, ui.registration(api(42202, "请输入手机号")).message)
        assertEquals(R.string.xingdun_login_password_required, ui.registration(api(42205, "请输入密码")).message)
        assertEquals(R.string.xingdun_confirm_password_required, ui.registration(api(42206, "请再次输入密码")).message)
        assertEquals(R.string.xingdun_confirm_new_password_required, ui.verification(api(400, "确认密码必须填写"), false))
        assertEquals(R.string.xingdun_login_username_length, ui.login(api(400, "用户名长度为3-64个字符")))
        assertEquals(R.string.xingdun_network_tls_failed, ui.recovery(SSLException("private")))
        assertNull(ui.recovery(SocketTimeoutException()))
        assertEquals(R.string.xingdun_error_company_mismatch, ui.startupIMFailure(-1, "The enterprise does not match"))
    }

    @Test fun beforeWriteNetworkAndEnterpriseFailuresAgreeAcrossScreens() {
        for ((failure, notice) in listOf(
            UnknownHostException("private") to R.string.xingdun_network_dns_failed,
            SocketTimeoutException() to R.string.xingdun_network_timeout,
            SSLException("private") to R.string.xingdun_network_tls_failed,
            IOException("EACCES") to R.string.xingdun_network_permission_denied,
            ConnectException() to R.string.auth_connection_failed,
            IOException("provider detail") to R.string.xingdun_network_error,
            api(40010) to R.string.auth_select_company,
            api(40310) to R.string.auth_company_disabled,
            api(40311) to R.string.auth_company_expired,
            api(40312) to R.string.auth_company_brand,
            api(40410) to R.string.auth_company_missing,
            api(40910) to R.string.xingdun_enterprise_service_unavailable,
            api(40911) to R.string.xingdun_error_company_mismatch,
            api(50302) to R.string.auth_service_busy,
        )) {
            assertEquals(notice, ui.common(failure))
            assertEquals(notice, ui.login(failure))
            assertEquals(notice, ui.registration(failure).message)
            assertEquals(notice, ui.verification(failure, true))
            assertEquals(notice, ui.verification(failure, false))
        }
    }

    @Test fun registrationPrioritizesStableCodesAndSeparatesInvalidFromMalformedCodes() {
        for ((failure, notice) in listOf(
            api(40901) to R.string.xingdun_registration_username_exists,
            api(40902) to R.string.xingdun_registration_phone_exists,
            api(42201, "用户名长度为3-20个字符") to R.string.xingdun_username_length,
            api(42202) to R.string.xingdun_phone_invalid,
            api(42203, "手机号验证码不正确或已过期") to R.string.xingdun_binding_invalid,
            api(400, "验证码不正确或已过期") to R.string.xingdun_binding_invalid,
            api(42203, "验证码长度为6位") to R.string.xingdun_code_invalid,
            api(42203, "请输入验证码") to R.string.xingdun_code_required,
            api(42205) to R.string.xingdun_registration_password_invalid,
            api(42206) to R.string.xingdun_password_mismatch,
            api(42207) to R.string.xingdun_invitation_invalid,
            api(50301) to R.string.xingdun_binding_retry,
            api(40316) to R.string.auth_registration_phone_only,
            api(40317) to R.string.xingdun_registration_closed,
        )) assertEquals(notice, ui.registration(failure).message)
    }

    @Test fun creationAndUncertainWritesNeverPromptBlindResubmission() {
        val unknown = XingDunAuthOutcomeUnknown(SocketTimeoutException())
        assertEquals(R.string.auth_registration_unknown, ui.registration(unknown).message)
        assertEquals(R.string.auth_registration_created, ui.registration(XingDunRegistrationCreated(IOException())).message)
        assertEquals(R.string.auth_registration_created, ui.registration(api(50022)).message)
        assertEquals(R.string.auth_registration_restricted, ui.registration(api(403, reason = "login_ip_restricted")).message)
        for (failure in listOf(unknown, api(50020), api(50022), api(403, reason = "login_ip_restricted"))) {
            assertTrue(ui.registration(failure).suggestLogin)
        }
        assertFalse(ui.registration(SocketTimeoutException()).suggestLogin)
        assertFalse(ui.registration(api(42203)).suggestLogin)
        assertEquals(R.string.auth_reset_unknown, ui.verification(unknown, false))
        assertEquals(R.string.auth_reset_unknown, ui.verification(api(50021), false))
        assertEquals(R.string.auth_reset_unknown, ui.verification(api(400, "密码重置结果无法确认，请返回登录核对新密码"), false))
        assertEquals(R.string.auth_delivery_unknown, ui.verification(unknown, true))
    }

    @Test fun resetAndDeliveryErrorsUseTheRightOperation() {
        assertEquals(R.string.xingdun_phone_invalid, ui.verification(api(42202), true))
        assertEquals(R.string.xingdun_email_invalid, ui.verification(api(42211), true))
        assertEquals(R.string.xingdun_binding_invalid, ui.verification(api(42203), false))
        assertEquals(R.string.xingdun_binding_retry, ui.verification(api(50301), false))
        assertEquals(R.string.auth_delivery_failed, ui.verification(api(400), true))
        assertEquals(R.string.xingdun_password_reset_failed_safe, ui.verification(api(400), false))
        assertEquals(5L, ui.expiryMinutes(null))
        assertEquals(2L, ui.expiryMinutes(90L))
    }

    @Test fun definitivePreflightFailureReleasesOnlyItsOwnCooldown() {
        val cooldown = XingDunResetCodeCooldown()
        cooldown.begin("a", 0L)
        cooldown.begin("b", 0L)
        assertTrue(ui.keepCooldown(R.string.auth_delivery_unknown))
        assertTrue(ui.keepCooldown(R.string.xingdun_auth_rate_limited))
        assertFalse(ui.keepCooldown(R.string.xingdun_network_dns_failed))
        cooldown.release("a")
        assertEquals(0L, cooldown.remaining("a", 10L))
        assertEquals(59_990L, cooldown.remaining("b", 10L))
    }
}
