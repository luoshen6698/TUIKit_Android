package io.trtc.tuikit.chat.demo.xingdun.network

internal data class XingDunEnvelope<T>(
    val code: Int = -1,
    val message: String = "",
    val data: T? = null,
    val traceId: String? = null
)

data class XingDunBootstrapConfiguration(
    val appCode: String? = null,
    val registrationMode: String? = null,
    val registrationEnabled: Boolean? = null,
    val inviteCodeRequired: Boolean? = null,
    val mode: String? = null,
    val showCompanyCode: Boolean? = null,
    val showInviteCode: Boolean = false,
    val imProvider: String = "",
    val configured: Boolean = false,
    val companyCode: String = "",
    val sdkAppId: Int = 0,
    val apiBaseUrl: String? = null,
    val backupDomains: List<String?>? = null,
    val centralBackupDomains: List<String?>? = null,
    val company: XingDunCompany? = null,
    val platform: XingDunPlatformConfiguration? = null,
    val push: XingDunPushConfiguration = XingDunPushConfiguration(),
    val features: XingDunFeatures = XingDunFeatures(),
    val privacy: XingDunPrivacy = XingDunPrivacy()
)

data class XingDunCompany(
    val id: Int? = null,
    val code: String = "",
    val name: String = "",
    val logoUrl: String? = null,
    val domain: String? = null,
    val apiBaseUrl: String? = null,
    val expireTime: String? = null
)

data class XingDunPushConfiguration(
    val businessIdDev: String = "",
    val businessIdProd: String = "",
    val voipCertificateIdDev: String = "",
    val voipCertificateIdProd: String = "",
    val androidCertificates: Map<String, Map<String, Long>>? = null
) {
    fun certificateFor(packageName: String, manufacturer: String): Long? {
        val vendor = when (manufacturer.lowercase(java.util.Locale.ROOT)) {
            "xiaomi", "redmi", "poco" -> "xiaomi"
            "huawei" -> "huawei"
            "honor" -> "honor"
            "vivo", "iqoo" -> "vivo"
            "oppo", "realme", "oneplus" -> "oppo"
            else -> return null
        }
        return androidCertificates?.get(packageName)?.get(vendor)?.takeIf { it > 0 }
    }
}

data class XingDunPlatformConfiguration(
    val platformName: String? = null,
    val platformLogo: String? = null,
    val aboutUrl: String? = null,
    val siteCopyright: String? = null,
    val siteRecordNumber: String? = null,
)

data class XingDunFeatures(
    val redpacket: Boolean = false,
    val customerService: Boolean = false,
    val audioCall: Boolean = false,
    val videoCall: Boolean = false,
    val groupCall: Boolean = false,
    val messageFavorite: Boolean = false,
    val messagePin: Boolean = false,
    val readReceipt: Boolean = false,
    val autoDelete: Boolean = false,
    val community: Boolean = false,
    val remoteLanguagePack: Boolean = false
)

/** Tenant-scoped shared message retention configuration. */
data class XingDunAutoDeleteConfiguration(
    val conversationId: String = "",
    val syncConversationId: String? = null,
    val conversationType: String? = null,
    val ttlSeconds: Int = 0,
    val enabled: Boolean = false,
    val version: Int = 0,
    val updatedAt: String? = null,
    val updatedBy: String? = null,
    val allowedTtlSeconds: List<Int> = emptyList()
)

/** Tenant-scoped group pin returned by `/message/pin`, `/message/unpin`, and `/message/pins`. */
data class XingDunPinnedMessage(
    val messageId: String = "",
    val conversationId: String = "",
    val isPinned: Boolean = false,
    val version: Int = 0,
    val operator: String? = null,
    val operatorNickname: String? = null,
    val updatedAt: String? = null,
    val message: XingDunPinnedMessageSnapshot? = null,
    val messageSequence: Long? = null,
)

data class XingDunPinnedMessageSnapshot(
    val messageId: String? = null,
    val sender: String? = null,
    val senderNickname: String? = null,
    val messageType: String? = null,
    val text: String? = null,
)

data class XingDunPinnedMessagePage(
    val items: List<XingDunPinnedMessage> = emptyList(),
    val page: Int = 1,
    val pageSize: Int = 100,
    val total: Int = 0,
)

data class XingDunPrivacy(
    val privacyUrl: String = "",
    val userAgreementUrl: String = ""
)

data class XingDunVersionCheckResult(
    val hasUpdate: Boolean = false,
    val isForce: Boolean = false,
    val latestVersion: XingDunVersionInformation? = null
)

data class XingDunVersionInformation(
    val versionCode: String = "",
    val versionName: String? = null,
    val downloadUrl: String? = null,
    val updateLog: String? = null,
    val publishTime: String? = null
)

data class XingDunAuthResponse(
    val accessToken: String = "",
    val tokenType: String? = null,
    val expiresIn: Long? = null,
    val refreshToken: String? = null,
    val refreshExpiresIn: Long? = null,
    val user: XingDunUserProfile? = null,
    val company: XingDunCompany? = null,
    val imCredential: XingDunIMCredential? = null,
    val companyCode: String? = null,
    val timSdkAppId: Int? = null,
    val timUserId: String? = null,
    val username: String? = null,
    val nickname: String? = null
)

data class XingDunIMCredential(
    val provider: String? = null,
    val imProvider: String? = null,
    val sdkAppId: Int = 0,
    val userId: String = "",
    val userSig: String = "",
    val expire: Long? = null,
    val expireAt: String? = null
)

data class XingDunUserProfile(
    val id: Int? = null,
    val userId: Int? = null,
    val username: String? = null,
    val timUserId: String? = null,
    val customId: String? = null,
    val nickname: String? = null,
    val avatar: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val companyCode: String? = null,
    val status: String? = null,
    val accountType: String? = "normal"
)

/** Tenant-scoped business profile returned by `/user/detail`. */
data class XingDunContactDetail(
    val id: Int = 0,
    val customId: String? = null,
    val nickname: String? = null,
    val avatar: String? = null,
    val birthday: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val signature: String? = null,
    val timUserId: String = "",
    val alias: String? = null,
    val isBlacklist: Boolean = false,
    val isBlockedByPeer: Boolean = false,
    val departmentPath: List<String> = emptyList(),
    val profileVisibility: com.google.gson.JsonObject? = null,
    val accountType: String? = "normal",
    val isFriend: Boolean? = null,
)

/** Business metadata merged into the Tencent IM joined-group list. */
data class XingDunGroupMetadata(
    val groupId: String = "",
    val name: String? = null,
    val avatar: String? = null,
    val announcement: String? = null,
    val isOfficial: Boolean = false,
    val isCustomerService: Boolean = false
)

/** Tenant-scoped group details returned by `/team/detail`. */
data class XingDunGroupDetail(
    val groupId: String = "",
    val displayGroupId: String? = null,
    val name: String = "",
    val avatar: String? = null,
    val announcement: String? = null,
    val intro: String? = null,
    val memberCount: Int = 0,
    val maxMember: Int? = null,
    val ownerUserId: String? = null,
    val currentUserRole: String = "unknown",
    val groupType: String = "unknown",
    val joinMode: Int = JOIN_MODE_APPROVAL,
    val inviteMode: Int = MODE_ADMINISTRATORS,
    val updateTeamMode: Int = 2,
    val atAllMode: Int = MODE_ADMINISTRATORS,
    val beInviteMode: Int = BE_INVITE_CONFIRM,
    val viewMemberCardMode: Int = MODE_ADMINISTRATORS,
    val pinMessageMode: Int = MODE_ADMINISTRATORS,
    val memberPrivateChat: Int? = null,
    val historyQueryMode: Int? = null,
    val deleteMessageMode: Int? = null,
    val groupNoticeVisibility: Int? = null,
    val groupReceiptVisibility: Int? = null,
    val muteAll: Boolean = false,
    val muteAllLevel: Int = 0,
    val isOfficial: Boolean = false,
    val isCustomerService: Boolean = false,
    val currentUserIsAssignedCs: Boolean = false,
    val assignedCustomerServiceUserId: String? = null,
    // Epoch seconds from Tencent's authenticated self member. Never deserialize it from a public policy.
    @Transient val currentUserMuteUntil: Long = 0L,
) {
    val publicGroupId: String?
        get() = displayGroupId?.trim()?.takeIf { value -> value.isNotEmpty() && value.all(Char::isDigit) }
            ?: groupId.trim().takeIf { value -> value.isNotEmpty() && value.all(Char::isDigit) }

    val canEditGroupInfo: Boolean
        get() = currentUserRole == "owner" || currentUserRole == "administrator" ||
            (currentUserRole == "member" && updateTeamMode == MODE_ALL)

    /** Matches the iOS group-announcement screen: members can view, owners/admins can save. */
    val canEditAnnouncement: Boolean
        get() = currentUserRole == "owner" || currentUserRole == "administrator"

    val canEditManagement: Boolean
        get() = currentUserRole == "owner" || currentUserRole == "administrator"

    val canManagePolicies: Boolean
        get() = currentUserRole == "owner" ||
            (currentUserIsAssignedCs && currentUserRole == "administrator")

    /** Matches iOS: @all is allowed for everyone mode, owners/admins, and assigned customer service. */
    val canMentionAll: Boolean
        get() = (currentUserRole == "member" && atAllMode == MODE_ALL) ||
            currentUserRole == "owner" ||
            currentUserRole == "administrator" ||
            currentUserIsAssignedCs

    val canSetMuteAll: Boolean
        get() = currentUserIsAssignedCs ||
            (muteAllLevel != MUTE_LEVEL_CUSTOMER_SERVICE && canEditManagement)

    /** A group exemption never overrides an explicit SDK mute on this member. */
    val canSendMessages: Boolean
        get() = sendRestrictionAt(System.currentTimeMillis() / 1000) == null

    internal fun sendRestrictionAt(nowSeconds: Long): Int? = when {
        muteAll && !currentUserIsAssignedCs &&
            (muteAllLevel == MUTE_LEVEL_CUSTOMER_SERVICE || !canEditManagement) ->
            io.trtc.tuikit.chat.app.R.string.xingdun_group_sending_disabled
        currentUserMuteUntil > nowSeconds ->
            io.trtc.tuikit.chat.app.R.string.xingdun_group_personally_muted
        else -> null
    }

    internal fun muteRecheckDelay(nowSeconds: Long): Long? =
        currentUserMuteUntil.takeIf { it > nowSeconds }?.let {
            (it - nowSeconds).coerceAtMost(31_536_000L) * 1000L + 100L
        }

    val supportsJoinMode: Boolean
        get() = groupType.equals("public", ignoreCase = true) ||
            groupType.equals("community", ignoreCase = true)

    val canLeave: Boolean
        get() = currentUserRole != "owner" && !currentUserIsAssignedCs

    val canDismiss: Boolean
        get() = currentUserRole == "owner" && !isOfficial && !isCustomerService

    private companion object {
        const val MODE_ALL = 1
        const val MODE_ADMINISTRATORS = 2
        const val JOIN_MODE_APPROVAL = 2
        const val BE_INVITE_CONFIRM = 1
        const val MUTE_LEVEL_CUSTOMER_SERVICE = 2
    }
}

data class XingDunGroupMemberPage(
    val total: Int = 0,
    val list: List<XingDunGroupMember> = emptyList(),
    val page: Int = 1,
    val pageSize: Int = 50,
)

data class XingDunGroupMember(
    val userId: String = "",
    val nickname: String = "",
    val avatar: String? = null,
    val role: String = "member",
    val isMuted: Boolean = false,
    val muteEndTime: String? = null,
    val muteUntil: Long = 0,
    val joinTime: String? = null,
    val profileNickname: String? = null,
)

/** Only the current user's friend fields needed for group member searches. */
internal data class XingDunAdministratorContact(
    val timUserId: String = "",
    val nickname: String? = null,
    val remark: String? = null,
    val customId: String? = null,
)

data class XingDunLoginRequest(
    val username: String,
    val password: String,
    val companyCode: String
)

data class XingDunRegisterRequest(
    val username: String,
    val password: String,
    val confirmPassword: String,
    val nickname: String,
    val inviteCode: String?,
    val companyCode: String,
    val adultDeclaration: Boolean,
    val consent: Boolean,
    val userAgreementVersion: String,
    val privacyPolicyVersion: String,
    val consentSource: String = "android_registration",
    val consentEvidenceId: String,
    val phone: String? = null,
    val code: String? = null,
    val registrationPolicyVersion: Int = 2
)

data class XingDunPhoneRegisterRequest(
    val phone: String,
    val code: String,
    val password: String,
    val confirmPassword: String,
    val nickname: String?,
    val inviteCode: String?,
    val companyCode: String,
    val adultDeclaration: Boolean,
    val consent: Boolean,
    val userAgreementVersion: String,
    val privacyPolicyVersion: String,
    val consentSource: String = "android_registration",
    val consentEvidenceId: String,
    val registrationPolicyVersion: Int = 2
)

data class XingDunSendResetCodeRequest(
    val verifyType: String,
    val target: String,
    val companyCode: String
)

data class XingDunResetCodeResponse(
    val verifyType: String? = null,
    val expiresIn: Long? = null
)

data class XingDunResetPasswordRequest(
    val verifyType: String,
    val target: String,
    val code: String,
    val newPassword: String,
    val confirmPassword: String,
    val companyCode: String
)

data class XingDunAccountDeletionStatus(
    val status: String = "",
    val requestedAt: String? = null,
    val purgeAfter: String? = null,
    val retentionDays: Int? = null,
    val completedAt: String? = null
)

data class XingDunRefreshRequest(
    val refreshToken: String,
    val companyCode: String
)

data class XingDunStoredSession(
    val tenantSchemaVersion: Int = 2,
    val accessToken: String,
    val tokenType: String,
    val accessExpiresAtMillis: Long,
    val refreshToken: String? = null,
    val refreshExpiresAtMillis: Long? = null,
    val companyCode: String,
    val companyId: Int? = null,
    val companyName: String,
    val apiBaseUrl: String,
    val sdkAppId: Int,
    val timUserId: String,
    val userSig: String,
    val userSigExpiresAtMillis: Long,
    val username: String? = null,
    val nickname: String,
    val push: XingDunPushConfiguration = XingDunPushConfiguration(),
    val features: XingDunFeatures = XingDunFeatures(),
    val privacy: XingDunPrivacy = XingDunPrivacy(),
    val outboxGeneration: String? = null
)

class XingDunApiException(
    val businessCode: Int?,
    val httpStatus: Int?,
    override val message: String,
    val traceId: String? = null,
    val reason: String? = null,
    val retryAfterMinutes: Int? = null,
) : Exception(message) {
    val isUnauthorized: Boolean
        get() = httpStatus == 401 || businessCode == 401 || businessCode == 40100 || businessCode == 40101
}


internal class XingDunGroupNameChangedException : Exception()

/** The editor's opened name is the server CAS baseline; a fresh read alone is not atomic. */
internal fun groupNameUpdatePayload(
    groupID: String,
    openedName: String,
    latestName: String,
    candidate: String,
): Map<String, Any>? {
    if (latestName == candidate) return null
    if (latestName != openedName) throw XingDunGroupNameChangedException()
    return mapOf(
        "team_id" to groupID,
        "name" to candidate,
        "expected_fields" to mapOf("name" to openedName),
    )
}

internal fun isGroupNameChangeConflict(error: Exception): Boolean =
    error is XingDunGroupNameChangedException ||
        (error is XingDunApiException && (error.httpStatus == 409 || error.businessCode == 409))
