package io.trtc.tuikit.chat.demo.xingdun.network

import android.content.Context
import android.net.Uri
import android.widget.Toast
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.tencent.imsdk.v2.V2TIMGroupMemberOperationResult
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMValueCallback
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.uikit.components.config.BusinessAction
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionCompletion
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionHandler
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class XingDunBusinessActionHandler(context: Context) : BusinessActionHandler {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val receipts by lazy {
        val prefs = appContext.getSharedPreferences("group_creation_receipts", Context.MODE_PRIVATE)
        GroupCreationReceipts({ prefs.getString(it, null) }, { key, value -> prefs.edit().putString(key, value).commit() })
    }
    private val inviting = mutableSetOf<Pair<String?, String>>()

    private fun checkOwner(owner: String?) {
        check(owner != null && owner == XingDunSessionManager.currentUiSession()?.scopeKey) {
            appContext.getString(R.string.xingdun_session_expired)
        }
    }

    override fun handle(action: BusinessAction, completion: BusinessActionCompletion): Boolean {
        // The existing server has no direct join endpoint. Keep the same Tencent SDK join path
        // used by iOS so callback synchronization can update the business database.
        if (action is BusinessAction.JoinGroup) return false
        // The existing team/update contract accepts an uploaded file, not a remote URL.
        if (action is BusinessAction.UpdateGroup && action.fields.keys == setOf("avatar_url")) return false

        val owner = XingDunSessionManager.currentUiSession()?.scopeKey
        scope.launch {
            try {
                val result = perform(action, owner)
                withContext(Dispatchers.Main) {
                    if (action is BusinessAction.CreateGroup || action is BusinessAction.InviteGroupMembers ||
                        action is BusinessAction.LoadGroupCapacity) checkOwner(owner)
                    if (action is BusinessAction.SetFriendBlacklist) {
                        check(owner != null && owner == XingDunSessionManager.currentUiSession()?.scopeKey) {
                            appContext.getString(R.string.xingdun_session_expired)
                        }
                        io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue.current?.invalidatePeers()
                    }
                    completion.onSuccess(result)
                }
            } catch (error: Throwable) {
                val code = (error as? XingDunApiException)?.businessCode
                    ?: (error as? XingDunApiException)?.httpStatus
                    ?: -1
                withContext(Dispatchers.Main) {
                    val message = when {
                        error is UncertainInvitation -> appContext.getString(
                            R.string.xingdun_invite_uncertain, error.confirmed, error.total,
                        )
                        error is UncertainCreation -> appContext.getString(R.string.xingdun_create_uncertain)
                        error is CreationStorageUnavailable -> appContext.getString(R.string.xingdun_create_storage_failed)
                        action is BusinessAction.LoadGroupCapacity && error !is XingDunApiException ->
                            appContext.getString(R.string.xingdun_capacity_unavailable)
                        else -> appContext.communicationError(error, write = action !is BusinessAction.LoadGroupCapacity)
                    }
                    if (action !is BusinessAction.CreateGroup) Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
                    completion.onFailure(code, message)
                }
            }
        }
        return true
    }

    private class UncertainInvitation(val confirmed: Int, val total: Int) : Exception()

    private suspend fun perform(action: BusinessAction, owner: String?): BusinessActionResult {
        val session = XingDunSessionManager.currentSession()
            ?: throw XingDunApiException(401, 401, appContext.getString(R.string.xingdun_session_expired))
        val client = XingDunSessionManager.apiClient()

        return when (action) {
            is BusinessAction.ApplyFriend -> {
                val targetID = resolveLocalUserID(action.targetUserID)
                client.postEmpty(
                    session,
                    "friend/apply",
                    mapOf("to_user_id" to targetID, "message" to action.message)
                )
                BusinessActionResult()
            }
            is BusinessAction.HandleFriendApplication -> {
                val applicationID = resolveFriendApplicationID(action.targetUserID)
                client.postEmpty(
                    session,
                    if (action.approve) "friend/agree" else "friend/reject",
                    mapOf("apply_id" to applicationID)
                )
                BusinessActionResult()
            }
            is BusinessAction.DeleteFriend -> {
                client.postEmpty(session, "friend/delete", mapOf("friend_id" to resolveLocalUserID(action.targetUserID)))
                BusinessActionResult()
            }
            is BusinessAction.SetFriendBlacklist -> {
                check(owner != null && owner == XingDunSessionManager.currentUiSession()?.scopeKey) {
                    appContext.getString(R.string.xingdun_session_expired)
                }
                val id = resolveLocalUserID(action.targetUserID)
                check(owner == XingDunSessionManager.currentUiSession()?.scopeKey) {
                    appContext.getString(R.string.xingdun_session_expired)
                }
                val data = client.postOptional(session, "friend/setBlacklist",
                    mapOf("friend_id" to id, "is_blacklist" to action.enabled))
                BusinessActionResult(relationshipStatus = blacklistRelationship(data, action.enabled))
            }
            is BusinessAction.SetFriendRemark -> {
                client.postEmpty(
                    session,
                    "friend/setAlias",
                    mapOf("friend_id" to resolveLocalUserID(action.targetUserID), "alias" to action.remark)
                )
                BusinessActionResult()
            }
            BusinessAction.LoadGroupCapacity -> {
                checkOwner(owner)
                val data = client.get<JsonObject>(session, "team/create-capacity", emptyMap(), JsonObject::class.java)
                val policy = data.creationPolicy(requireNotNull(owner))
                val account = GroupCreationReceipts.account(session.companyCode, session.sdkAppId, session.timUserId)
                val restored = if (policy.idempotent) receipts.resume(account) { id ->
                    checkOwner(owner)
                    readGroupImport(client, session, requestID = id)
                } else null
                if (restored != null) creationResult(restored.first, restored.second, true, restored = true)
                else if (policy.limit == 0) throw XingDunApiException(400, 200, appContext.getString(R.string.xingdun_invite_full))
                else BusinessActionResult(creationPolicy = policy)
            }
            is BusinessAction.CreateGroup -> {
                checkOwner(owner)
                val policy = action.policy
                val ids = action.memberUserIDs.distinct()
                check(policy != null && policy.scope == owner && policy.accepts(ids.size) &&
                    ids.none { it.isBlank() || it == session.timUserId || it == policy.autoFriend }) {
                    appContext.getString(R.string.xingdun_capacity_unavailable)
                }
                val key = GroupCreationReceipts.key(session.companyCode, session.sdkAppId, session.timUserId,
                    action.groupName, ids)
                var file: XingDunUploadFile? = null
                val (receipt, group) = receipts.submit(key, policy.idempotent, query = { id ->
                    checkOwner(owner)
                    readGroupImport(client, session, requestID = id)
                }, prepare = {
                    file = action.avatarURL?.takeIf(String::isNotBlank)?.let(::downloadGroupAvatar)
                    checkOwner(owner)
                }) { id ->
                    checkOwner(owner)
                    val response = client.postMultipart<JsonObject>(
                        session, "team/create",
                        mapOf(
                            "name" to action.groupName, "member_user_ids" to Gson().toJson(ids),
                            "client_request_id" to id, "be_invite_mode" to 2,
                            "app_language" to if (Locale.getDefault().language == "zh") "zh-Hans" else "en"
                        ), file?.let(::listOf).orEmpty(), JsonObject::class.java
                    )
                    CreatedGroup.parse(response, session.timUserId)
                }
                creationResult(receipt, group, policy.idempotent)
            }
            is BusinessAction.InviteGroupMembers -> {
                checkOwner(owner)
                val key = owner to action.groupID
                check(synchronized(inviting) { inviting.add(key) }) { appContext.getString(R.string.xingdun_invite_busy) }
                try {
                    val ids = action.memberUserIDs.distinct()
                    var confirmed = 0
                    try {
                        inviteInBatches(ids) { batch ->
                            checkOwner(owner)
                            client.postEmpty(session, "team/invite", mapOf(
                                "team_id" to action.groupID, "member_user_ids" to batch,
                                "app_language" to if (Locale.getDefault().language == "zh") "zh-Hans" else "en"))
                            confirmed += batch.size
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (confirmed == 0 && error is XingDunApiException && error.businessCode == 400) throw error
                        throw UncertainInvitation(confirmed, ids.size)
                    }
                } finally {
                    synchronized(inviting) { inviting.remove(key) }
                }
                BusinessActionResult()
            }
            is BusinessAction.HandleGroupApplication -> {
                val invitationID = resolveGroupInvitationID(action)
                client.postEmpty(
                    session,
                    "team/handleInvitation",
                    mapOf("invitation_id" to invitationID, "approve" to action.approve)
                )
                BusinessActionResult()
            }
            is BusinessAction.UpdateGroup -> {
                val body = mutableMapOf<String, Any?>("team_id" to action.groupID)
                body.putAll(action.fields)
                client.postEmpty(session, "team/update", body)
                BusinessActionResult()
            }
            is BusinessAction.SetGroupAdministrator -> {
                client.postEmpty(
                    session,
                    "team/setAdmin",
                    mapOf(
                        "team_id" to action.groupID,
                        "member_user_id" to action.memberUserID,
                        "is_admin" to action.enabled
                    )
                )
                BusinessActionResult()
            }
            is BusinessAction.MuteGroupMember -> {
                client.postEmpty(
                    session,
                    "team/muteMember",
                    mapOf(
                        "team_id" to action.groupID,
                        "member_user_id" to action.memberUserID,
                        "duration_seconds" to action.durationSeconds
                    )
                )
                BusinessActionResult()
            }
            is BusinessAction.SetGroupMuteAll -> {
                client.postEmpty(
                    session,
                    "team/setMuteAll",
                    mapOf("team_id" to action.groupID, "is_muted" to action.enabled)
                )
                BusinessActionResult()
            }
            is BusinessAction.TransferGroupOwner -> {
                client.postEmpty(
                    session,
                    "team/transfer",
                    mapOf("team_id" to action.groupID, "new_owner_user_id" to action.newOwnerUserID)
                )
                BusinessActionResult()
            }
            is BusinessAction.RemoveGroupMembers -> {
                val detail = client.get<XingDunGroupDetail>(
                    session,
                    "team/detail",
                    mapOf("team_id" to action.groupID),
                    XingDunGroupDetail::class.java
                )
                check(detail.groupId == action.groupID && detail.canEditManagement) {
                    appContext.getString(R.string.xingdun_group_management_action_failed)
                }
                if (!detail.isCustomerService && detail.assignedCustomerServiceUserId.isNullOrEmpty()) {
                    kickGroupMembers(action.groupID, action.memberUserIDs)
                } else {
                    action.memberUserIDs.forEach { memberUserID ->
                        client.postEmpty(
                            session,
                            "team/kick",
                            mapOf("team_id" to action.groupID, "member_user_id" to memberUserID)
                        )
                    }
                }
                BusinessActionResult()
            }
            is BusinessAction.LeaveGroup -> {
                client.postEmpty(session, "team/leave", mapOf("team_id" to action.groupID))
                BusinessActionResult()
            }
            is BusinessAction.DismissGroup -> {
                client.postEmpty(session, "team/dismiss", mapOf("team_id" to action.groupID))
                BusinessActionResult()
            }
            is BusinessAction.JoinGroup -> error("JoinGroup must use the Tencent SDK path")
        }
    }

    private fun creationResult(
        receipt: GroupCreationReceipts.Receipt,
        group: CreatedGroup,
        idempotent: Boolean,
        restored: Boolean = false,
    ): BusinessActionResult {
        val progress = group.progress
        val notice = when {
            progress != null && progress.state != "completed" ->
                appContext.getString(R.string.xingdun_create_progress, progress.joined, progress.total)
            progress == null && idempotent -> appContext.getString(R.string.xingdun_create_check_members)
            restored -> appContext.getString(R.string.xingdun_create_restored)
            else -> null
        }
        return BusinessActionResult(group.groupID, creationNotice = notice,
            acknowledgeCreation = { scope.launch { receipts.forget(receipt) } })
    }

    private suspend fun kickGroupMembers(groupID: String, userIDs: List<String>) =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Unit> { continuation ->
                V2TIMManager.getGroupManager().kickGroupMember(
                    groupID,
                    userIDs,
                    null,
                    object : V2TIMValueCallback<List<V2TIMGroupMemberOperationResult>> {
                        override fun onSuccess(results: List<V2TIMGroupMemberOperationResult>) {
                            val removed = results.filter { it.result == V2TIMGroupMemberOperationResult.OPERATION_RESULT_SUCC }
                                .map { it.memberID }.toSet()
                            if (!continuation.isActive) return
                            if (removed.containsAll(userIDs)) continuation.resume(Unit)
                            else continuation.resumeWithException(IllegalStateException(
                                appContext.getString(R.string.xingdun_group_management_action_failed)
                            ))
                        }

                        override fun onError(code: Int, description: String?) {
                            if (continuation.isActive) continuation.resumeWithException(
                                XingDunApiException(0, code, description.orEmpty())
                            )
                        }
                    }
                )
            }
        }

    private fun downloadGroupAvatar(url: String): XingDunUploadFile {
        val uri = Uri.parse(url)
        if (uri.scheme == "content" || uri.scheme == "file") {
            val mimeType = if (uri.scheme == "content") {
                appContext.contentResolver.getType(uri)
            } else {
                null
            }?.lowercase(Locale.ROOT)?.takeIf { it in SUPPORTED_AVATAR_MIME_TYPES }
                ?: if (uri.path?.endsWith(".png", true) == true) "image/png" else "image/jpeg"
            val bytes = when (uri.scheme) {
                "content" -> appContext.contentResolver.openInputStream(uri)?.use(::readAvatarBytes)
                else -> uri.path?.let(::File)?.inputStream()?.use(::readAvatarBytes)
            } ?: throw IllegalArgumentException(appContext.getString(R.string.xingdun_group_avatar_invalid))
            return groupAvatarFile(bytes, mimeType)
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.instanceFollowRedirects = true
        try {
            val mimeType = connection.contentType?.substringBefore(';')?.lowercase(Locale.ROOT)
                ?.takeIf { it in setOf("image/jpeg", "image/png", "image/webp") }
                ?: if (url.substringBefore('?').endsWith(".png", true)) "image/png" else "image/jpeg"
            return groupAvatarFile(connection.inputStream.use(::readAvatarBytes), mimeType)
        } finally {
            connection.disconnect()
        }
    }

    private fun readAvatarBytes(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_AVATAR_BYTES) {
                appContext.getString(R.string.xingdun_group_avatar_invalid)
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray().also { data ->
            require(data.isNotEmpty()) { appContext.getString(R.string.xingdun_group_avatar_invalid) }
        }
    }

    private fun groupAvatarFile(bytes: ByteArray, mimeType: String): XingDunUploadFile {
        val extension = when (mimeType) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
        return XingDunUploadFile("avatar", "xingdun-group-avatar.$extension", mimeType, bytes)
    }

    private suspend fun resolveLocalUserID(timUserID: String): Int {
        val session = XingDunSessionManager.currentSession()
            ?: throw XingDunApiException(401, 401, appContext.getString(R.string.xingdun_session_expired))
        val detail: JsonObject = XingDunSessionManager.apiClient().get(
            session,
            "user/detail",
            mapOf("tim_user_id" to timUserID),
            JsonObject::class.java
        )
        return detail.int("id") ?: throw IllegalStateException(appContext.getString(R.string.xingdun_error_member_not_found))
    }

    private suspend fun resolveFriendApplicationID(timUserID: String): Int {
        val session = XingDunSessionManager.currentSession()
            ?: throw XingDunApiException(401, 401, appContext.getString(R.string.xingdun_session_expired))
        val page: JsonObject = XingDunSessionManager.apiClient().get(
            session,
            "friend/receivedApply",
            mapOf("page" to "1", "pageSize" to "50"),
            JsonObject::class.java
        )
        val match = page.array("list").firstOrNull { item ->
            item.asJsonObject.obj("from_user")?.string("tim_user_id") == timUserID
        }?.asJsonObject
        return match?.int("id") ?: throw IllegalStateException(appContext.getString(R.string.xingdun_error_friend_application_expired))
    }

    private suspend fun resolveGroupInvitationID(action: BusinessAction.HandleGroupApplication): Int {
        action.applicationID.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val session = XingDunSessionManager.currentSession()
            ?: throw XingDunApiException(401, 401, appContext.getString(R.string.xingdun_session_expired))
        val invitations: JsonArray = XingDunSessionManager.apiClient().get(
            session,
            "team/invitations",
            emptyMap(),
            JsonArray::class.java
        )
        val match = invitations.firstOrNull { element ->
            val item = element.asJsonObject
            item.string("group_id") == action.groupID &&
                (action.fromUserID.isBlank() || item.string("inviter_user_id") == action.fromUserID)
        }?.asJsonObject
        return match?.int("id") ?: throw IllegalStateException(appContext.getString(R.string.xingdun_error_group_invitation_expired))
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.asString?.trim()?.takeIf(String::isNotEmpty)

    private fun JsonObject.int(name: String): Int? =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.asInt

    private fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.takeIf(JsonElement::isJsonObject)?.asJsonObject

    private fun JsonObject.array(name: String): JsonArray =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.takeIf(JsonElement::isJsonArray)?.asJsonArray ?: JsonArray()

    private companion object {
        const val MAX_AVATAR_BYTES = 5 * 1024 * 1024
        val SUPPORTED_AVATAR_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")
    }
}

internal fun blacklistRelationship(data: JsonElement?, enabled: Boolean): String? {
    val fields = data?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val status = fields.get("relationship_status")?.takeIf { it.isJsonPrimitive }?.asString
    return status?.takeIf { if (enabled) it == "blocked" else it == "friend" || it == "none" }
}
