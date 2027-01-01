package io.trtc.tuikit.chat.demo.xingdun.launch

import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import org.junit.Assert.assertEquals
import org.junit.Test

class XingDunAuthenticationErrorPresenterTest {
    @Test fun displacedSessionCannotEnterAutomaticStartupOrInteractiveRetry() {
        assertEquals(R.string.demo_force_offline, XingDunAuthenticationErrorPresenter.startupIMFailure(6208, ""))
        assertEquals(false, XingDunInteractiveIMLoginRetryPolicy.shouldRetry(1, 6208))
    }

    @Test fun negativePrepaidArrearsUsesServiceNoticeWithoutDisplayingProviderDetails() {
        assertEquals(R.string.xingdun_enterprise_service_unavailable,
            XingDunAuthenticationErrorPresenter.im(-10108, "synthetic private provider description"))
    }

    @Test fun negativePrepaidArrearsIsNotRetriedAsATransientInteractiveLoginFailure() {
        assertEquals(false, XingDunInteractiveIMLoginRetryPolicy.shouldRetry(1, -10108))
        assertEquals(false, XingDunInteractiveIMLoginRetryPolicy.shouldRetry(0, -10108))
    }

    @Test fun startupKeepsAnExplicitSavedAccountServiceNoticeAndPreservesOtherRecoveryFallbacks() {
        assertEquals(R.string.xingdun_startup_enterprise_service_unavailable,
            XingDunAuthenticationErrorPresenter.startupIMFailure(-10108, "synthetic private provider description"))
        assertEquals(R.string.auth_startup_expired, XingDunAuthenticationErrorPresenter.startupIMFailure(10108, "expired"))
        assertEquals(R.string.xingdun_error_company_mismatch, XingDunAuthenticationErrorPresenter.startupIMFailure(-1, "企业"))
        for ((code, description) in listOf(6012 to "timeout", 60020 to "unknown")) {
            assertEquals(R.string.xingdun_startup_recovering_session,
                XingDunAuthenticationErrorPresenter.startupIMFailure(code, description))
        }
    }

    @Test fun loginDistinguishesDeviceLimitFromRegistrationAndCombinedAccountErrors() {
        for ((code, expected) in listOf(40912 to R.string.xingdun_login_device_limit,
            429 to R.string.xingdun_auth_rate_limited, 42601 to R.string.xingdun_login_update_required)) {
            assertEquals(expected, XingDunAuthenticationErrorPresenter.login(XingDunApiException(code, 200, "private")))
        }
        assertEquals(R.string.xingdun_login_invalid_credentials, XingDunAuthenticationErrorPresenter.login(
            XingDunApiException(400, 200, "用户名或密码错误或账户未注册")))
    }

    @Test fun ipRestrictionUsesExplicitReasonInsteadOfAllForbiddenResponses() {
        assertEquals(R.string.xingdun_login_ip_restricted,
            XingDunAuthenticationErrorPresenter.login(XingDunApiException(403, 403, "denied", reason = "login_ip_restricted")))
        assertEquals(R.string.xingdun_authentication_failed,
            XingDunAuthenticationErrorPresenter.login(XingDunApiException(403, 403, "unrelated permission")))
    }
    @Test
    fun loginMapsStableBusinessErrorsWithoutExposingUnknownServerText() {
        assertEquals(R.string.xingdun_registration_ip_limit,
            XingDunAuthenticationErrorPresenter.login(XingDunApiException(42901, 200, "注册已达上限")))
        assertEquals(
            R.string.xingdun_auth_rate_limited,
            XingDunAuthenticationErrorPresenter.login(
                XingDunApiException(422, 200, "认证尝试过于频繁，请15分钟后再试")
            )
        )
        assertEquals(
            R.string.xingdun_authentication_failed,
            XingDunAuthenticationErrorPresenter.login(
                XingDunApiException(50001, 200, "SQLSTATE internal table name")
            )
        )
    }

    @Test
    fun loginExplainsWrongPasswordOnTheFirstServerRejection() {
        for (message in listOf("账号或者密码错误", "密码错误", "密码不正确。")) {
            assertEquals(
                R.string.xingdun_login_wrong_password,
                XingDunAuthenticationErrorPresenter.login(XingDunApiException(400, 200, message))
            )
        }
        assertEquals(
            R.string.xingdun_login_invalid_credentials,
            XingDunAuthenticationErrorPresenter.login(XingDunApiException(400, 200, "用户名或密码错误"))
        )
        assertEquals(
            R.string.xingdun_login_account_not_registered,
            XingDunAuthenticationErrorPresenter.login(XingDunApiException(400, 200, "账号未注册"))
        )
    }

    @Test
    fun registrationSeparatesClientCompatibilityFromServiceOutage() {
        for ((code, resource) in listOf(
            42901 to R.string.xingdun_registration_ip_limit,
            42601 to R.string.xingdun_registration_client_update_required,
            42210 to R.string.xingdun_registration_client_invalid,
            50020 to R.string.xingdun_registration_service_unavailable,
        )) {
            val result = XingDunAuthenticationErrorPresenter.registration(
                XingDunApiException(code, 200, "private server details")
            )
            assertEquals(resource, result.message)
            assertEquals(null, result.registrationField)
        }
    }

    @Test
    fun registrationMapsFieldAndKeepsUnknownMessagePrivate() {
        assertEquals(
            XingDunAuthenticationErrorPresentation(
                R.string.xingdun_registration_username_exists,
                XingDunRegistrationField.USERNAME
            ),
            XingDunAuthenticationErrorPresenter.registration(
                XingDunApiException(40901, 200, "用户名已存在")
            )
        )
        assertEquals(
            R.string.xingdun_registration_failed_safe,
            XingDunAuthenticationErrorPresenter.registration(
                XingDunApiException(50001, 200, "private exception details")
            ).message
        )
    }

    @Test
    fun imErrorsSeparateTenantExpiryAndGenericConnectionFailure() {
        assertEquals(
            R.string.xingdun_enterprise_service_expired,
            XingDunAuthenticationErrorPresenter.im(10108, "expired")
        )
        assertEquals(
            R.string.xingdun_im_connection_failed,
            XingDunAuthenticationErrorPresenter.im(6012, "raw sdk description")
        )
    }

    @Test
    fun interactiveIMLoginRetriesTransientFailureOnlyOnce() {
        assertEquals(
            true,
            XingDunInteractiveIMLoginRetryPolicy.shouldRetry(retriesRemaining = 1, code = 6012)
        )
        assertEquals(
            false,
            XingDunInteractiveIMLoginRetryPolicy.shouldRetry(retriesRemaining = 0, code = 6012)
        )
        assertEquals(
            false,
            XingDunInteractiveIMLoginRetryPolicy.shouldRetry(retriesRemaining = 1, code = 10108)
        )
    }
}
