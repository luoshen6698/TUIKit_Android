package io.trtc.tuikit.chat.demo.xingdun.features

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.tencent.mmkv.MMKV
import io.trtc.tuikit.chat.demo.common.AppConstants
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAdministratorContact
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupDetail
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember
import kotlinx.coroutines.delay
import java.util.Locale

/** Optional offline fixture for the member-list search. The ordinary preview stays unchanged. */
abstract class GroupMembersSearchPreview : XingDunGroupMembersActivity() {
    private val role by lazy {
        intent.getStringExtra("search_role")?.takeIf { it in setOf("owner", "administrator", "member") }
    }
    private var attempted = false

    override fun previewDetail(): XingDunGroupDetail {
        val base = super.previewDetail()
        val viewer = role ?: return base
        return base.copy(currentUserRole = viewer, ownerUserId = if (viewer == "owner") base.ownerUserId else "previewOwner")
    }

    override fun previewMembers(): List<XingDunGroupMember> {
        val viewer = role ?: return super.previewMembers()
        val self = super.previewMembers().first().copy(role = viewer, nickname = "Viewer")
        return buildList {
            if (viewer != "owner") add(XingDunGroupMember("previewOwner", "Owner", role = "owner"))
            add(self)
            while (size < 1000) add(XingDunGroupMember("uid$size", "Member$size"))
            add(XingDunGroupMember("Account8427", "ZebraCard", profileNickname = "PersonalSequoia"))
        }
    }

    override suspend fun previewContacts(): List<XingDunAdministratorContact> {
        if (role == null) return emptyList()
        delay(350)
        if (!attempted && intent.getBooleanExtra("fail_contacts_once", false)) {
            attempted = true
            error("Offline preview")
        }
        return listOf(XingDunAdministratorContact("Account8427", remark = "MemoSunset", customId = "Club471"))
    }
}

class XingDunGroupMembersPreviewActivity : GroupMembersSearchPreview() {
    // A standalone preview may run before the app has initialized MMKV. Keep locale local.
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(groupPreviewContext(newBase, Locale.SIMPLIFIED_CHINESE))

    override fun onCreate(savedInstanceState: Bundle?) {
        intent.putExtra("group_id", "@TGS#debug-members")
        intent.putExtra(EXTRA_DEBUG_PREVIEW, true)
        super.onCreate(savedInstanceState)
    }
}

class XingDunGroupTransferOwnerPreviewActivity : XingDunGroupTransferOwnerActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        applyGroupChineseAppLocale()
        intent.putExtra("group_id", "@TGS#debug-transfer-owner")
        intent.putExtra(EXTRA_DEBUG_PREVIEW, true)
        super.onCreate(savedInstanceState)
    }
}

private fun groupPreviewContext(base: Context, locale: Locale): Context {
    val configuration = Configuration(base.resources.configuration).apply { setLocale(locale) }
    return base.createConfigurationContext(configuration)
}

private fun applyGroupEnglishAppLocale() {
    MMKV.defaultMMKV().encode(AppConstants.KEY_APP_LANGUAGE, "en")
    val locales = LocaleListCompat.forLanguageTags("en")
    if (AppCompatDelegate.getApplicationLocales() != locales) {
        AppCompatDelegate.setApplicationLocales(locales)
    }
}

private fun applyGroupChineseAppLocale() {
    MMKV.defaultMMKV().encode(AppConstants.KEY_APP_LANGUAGE, "zh-Hans")
    val locales = LocaleListCompat.forLanguageTags("zh-Hans")
    if (AppCompatDelegate.getApplicationLocales() != locales) {
        AppCompatDelegate.setApplicationLocales(locales)
    }
}

class XingDunGroupMembersEnglishPreviewActivity : GroupMembersSearchPreview() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(groupPreviewContext(newBase, Locale.US))

    override fun onCreate(savedInstanceState: Bundle?) {
        intent.putExtra("group_id", "@TGS#debug-members-en")
        intent.putExtra(EXTRA_DEBUG_PREVIEW, true)
        super.onCreate(savedInstanceState)
    }
}

class XingDunGroupTransferOwnerEnglishPreviewActivity : XingDunGroupTransferOwnerActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(groupPreviewContext(newBase, Locale.US))

    override fun onCreate(savedInstanceState: Bundle?) {
        applyGroupEnglishAppLocale()
        intent.putExtra("group_id", "@TGS#debug-transfer-owner-en")
        intent.putExtra(EXTRA_DEBUG_PREVIEW, true)
        super.onCreate(savedInstanceState)
    }
}
