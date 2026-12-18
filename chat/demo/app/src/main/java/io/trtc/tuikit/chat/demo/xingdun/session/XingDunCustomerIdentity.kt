package io.trtc.tuikit.chat.demo.xingdun.session

import com.google.gson.JsonObject
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunRequestCoalescer
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunStoredSession

/** Coalesce the help, mine and dashboard entries without caching customer authorizations. */
internal object XingDunCustomerIdentity {
    private val requests = XingDunRequestCoalescer<String, JsonObject>()

    suspend fun load(session: XingDunStoredSession): JsonObject {
        val owner = checkNotNull(XingDunSessionManager.currentUiSession())
        check(owner.timUserId == session.timUserId && owner.sdkAppId == session.sdkAppId &&
            owner.companyCode == session.companyCode)
        val identity = requests.run(owner.scopeKey) {
            XingDunSessionManager.apiClient().get<JsonObject>(
                session, "cs/identity", emptyMap(), JsonObject::class.java
            ).also { data ->
                data.get("company_code")?.takeUnless { it.isJsonNull }?.let {
                    check(it.asString.equals(session.companyCode, ignoreCase = true))
                }
            }
        }
        check(owner.scopeKey == XingDunSessionManager.currentUiSession()?.scopeKey)
        return identity.deepCopy()
    }
}
