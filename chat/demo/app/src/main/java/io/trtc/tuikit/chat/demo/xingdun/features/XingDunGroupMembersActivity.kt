package io.trtc.tuikit.chat.demo.xingdun.features

import io.trtc.tuikit.chat.demo.xingdun.network.communicationError
import io.trtc.tuikit.chat.uikit.components.config.ChatFeedback
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import io.trtc.tuikit.atomicx.theme.ThemeStore
import io.trtc.tuikit.atomicx.theme.tokens.ColorTokens
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo
import io.trtc.tuikit.atomicxcore.api.contact.ContactStore
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.common.BaseActivity
import io.trtc.tuikit.chat.demo.xingdun.network.GroupImport
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunAdministratorContact
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.network.readGroupImport
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupDetail
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMemberPager
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.uikit.components.config.BusinessAction
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionCompletion
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionRegistry
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionResult
import io.trtc.tuikit.chat.uikit.components.chatsetting.ui.ContactPickerDialog
import io.trtc.tuikit.chat.uikit.components.widgets.Avatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tenant-authoritative group-member list aligned with the active iOS page. */
open class XingDunGroupMembersActivity : BaseActivity() {

    override val requiresLogin: Boolean
        get() = !isDebugPreview

    private val themeStore by lazy { ThemeStore.shared(this) }
    private val groupID by lazy { intent.getStringExtra(EXTRA_GROUP_ID).orEmpty() }
    private val isDebugPreview by lazy { intent.getBooleanExtra(EXTRA_DEBUG_PREVIEW, false) }
    private var activityScope: CoroutineScope? = null

    private lateinit var root: LinearLayout
    private lateinit var header: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var back: ImageView
    private lateinit var more: ImageView
    private lateinit var badge: FrameLayout
    private lateinit var divider: View
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout

    private var detail: XingDunGroupDetail? = null
    private var members: List<XingDunGroupMember> = emptyList()
    private var listContainer: LinearLayout? = null
    private val moderation by lazy { intent.getIntExtra(EXTRA_MODERATION, 0) }
    private var shown = DISPLAY_PAGE_SIZE
    private var listActive = false
    private var refreshOnReturn = false
    private var searchJob: Job? = null
    private var contactsJob: Job? = null
    private var contacts: Map<String, XingDunAdministratorContact>? = null
    private var contactsFailed = false
    private var loadVersion = 0
    private val account by lazy { XingDunSessionManager.currentUiSession() }
    private var memberImport: GroupImport? = null
    private var importing = false
    private fun sameOwner() = account?.let { XingDunSessionManager.currentUiSession()?.sameIMLogin(it) } == true
    private fun XingDunGroupMember.mutedNow() =
        isMuted && (muteUntil <= 0 || muteUntil > System.currentTimeMillis() / 1000)

    private var searchQuery = ""
    private var operatingUserID: String? = null
    private var warningMessage: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        if (groupID.isBlank()) {
            Toast.makeText(this, R.string.xingdun_invalid_group, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContentView(R.layout.xingdun_activity_group_info)
        bindViews()
        configureHeader()
        activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        activityScope?.launch {
            themeStore.themeState.collectLatest { state ->
                applyHeaderTheme(state.currentTheme.tokens.color)
                detail?.let(::render)
            }
        }
        if (isDebugPreview) {
            refresh.isEnabled = false
            detail = previewDetail()
            members = previewMembers()
            render(requireNotNull(detail))
        } else {
            showLoading()
            load()
        }
    }

    private val refreshExpiry = Runnable { detail?.let(::renderMemberList) }

    override fun onResume() {
        super.onResume()
        if (!isDebugPreview && !sameOwner()) { finish(); return }
        listActive = true
        if (refreshOnReturn && !importing && operatingUserID == null) {
            refreshOnReturn = false
            detail = null
            showLoading()
            load()
        } else {
            detail?.let(::renderMemberList)
        }
    }

    override fun onPause() {
        listActive = false
        searchJob?.cancel()
        if (::root.isInitialized) root.removeCallbacks(refreshExpiry)
        super.onPause()
    }

    override fun onStop() {
        // Recheck the viewer's role and private fields after leaving this screen.
        refreshOnReturn = !isDebugPreview && detail?.canEditManagement == true
        resetSearchData()
        super.onStop()
    }

    private fun resetSearchData() {
        searchJob?.cancel()
        contactsJob?.cancel()
        contactsJob = null
        contacts = null
        contactsFailed = false
    }

    override fun onDestroy() {
        if (::root.isInitialized) root.removeCallbacks(refreshExpiry)
        activityScope?.cancel()
        activityScope = null
        super.onDestroy()
    }

    private fun bindViews() {
        root = findViewById(R.id.xingdun_groupInfoRoot)
        header = findViewById(R.id.demo_chatHeaderContainer)
        titleView = findViewById(R.id.demo_tvChatTitle)
        back = findViewById(R.id.demo_btnBack)
        more = findViewById(R.id.demo_btnMore)
        badge = findViewById(R.id.demo_badgeContainer)
        divider = findViewById(R.id.demo_headerDivider)
        refresh = findViewById(R.id.xingdun_groupInfoRefresh)
        scroll = findViewById(R.id.xingdun_groupInfoScroll)
        content = findViewById(R.id.xingdun_groupInfoContent)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            header.updatePadding(top = bars.top)
            scroll.updatePadding(bottom = bars.bottom)
            insets
        }
    }

    private fun configureHeader() {
        titleView.setText(R.string.xingdun_group_members)
        findViewById<LinearLayout>(R.id.demo_leftContainer).setOnClickListener {
            if (operatingUserID == null) finish()
        }
        more.visibility = View.GONE
        badge.visibility = View.GONE
        refresh.setColorSchemeColors(BRAND)
        refresh.setOnRefreshListener { load() }
        applyHeaderTheme(colors())
    }

    private fun load(notice: String? = null) {
        if (importing) { refresh.isRefreshing = false; return }
        if (!sameOwner()) { finish(); return }
        val version = ++loadVersion
        activityScope?.launch {
            val result = runCatching {
                val session = XingDunSessionManager.currentSession()
                    ?: error(getString(R.string.xingdun_session_expired))
                check(sameOwner())
                val loadedDetail = XingDunSessionManager.apiClient().get<XingDunGroupDetail>(
                    session,
                    "team/detail",
                    mapOf("team_id" to groupID),
                    XingDunGroupDetail::class.java,
                )
                val loadedMembers = XingDunGroupMemberPager.loadAll(
                    XingDunSessionManager.apiClient(),
                    session,
                    groupID,
                    getString(R.string.xingdun_group_members_pagination_failed),
                )
                loadedDetail to withContext(Dispatchers.Default) { loadedMembers.sortedWith(memberComparator) }
            }
            result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            if (isDestroyed || version != loadVersion) return@launch
            if (!sameOwner()) { finish(); return@launch }
            resetSearchData()
            refresh.isRefreshing = false
            result.onSuccess { (loadedDetail, loadedMembers) ->
                detail = loadedDetail
                members = loadedMembers
                warningMessage = notice
                render(loadedDetail)
                if (moderation == 0 && loadedDetail.currentUserRole == "owner" && loadedDetail.groupId == groupID) {
                    checkImport(loadedDetail)
                } else memberImport = null
            }.onFailure(::showLoadError)
        }
    }

    private fun checkImport(value: XingDunGroupDetail, retry: Boolean = false) {
        if (isDebugPreview || !sameOwner() || value.currentUserRole != "owner" || value.groupId != groupID ||
            importing || operatingUserID != null || (retry && memberImport?.state != "partial")) return
        val version = loadVersion
        importing = true
        activityScope?.launch {
            val result = runCatching {
                val session = requireNotNull(XingDunSessionManager.currentSession())
                check(sameOwner())
                readGroupImport(XingDunSessionManager.apiClient(), session, groupID = groupID, retry = retry)
            }
            importing = false
            if (!sameOwner() || isDestroyed || version != loadVersion) return@launch
            result.onSuccess { group ->
                val previous = memberImport
                memberImport = group.progress
                if (retry && group.progress?.state == "completed") {
                    Toast.makeText(this@XingDunGroupMembersActivity, R.string.xingdun_import_complete, Toast.LENGTH_SHORT).show()
                }
                if (retry) load() else if (previous != memberImport) render(value)
            }.onFailure { failure ->
                val api = failure as? XingDunApiException
                if (api?.businessCode == 404 || api?.httpStatus == 404) {
                    memberImport = null // Old groups have no import operation.
                } else {
                    warningMessage = getString(R.string.xingdun_import_unknown)
                    memberImport = null
                }
                render(value)
            }
        }
    }

    private fun showImportRow(value: XingDunGroupDetail, progress: GroupImport) {
        val status = getString(R.string.xingdun_import_progress, progress.joined, progress.total,
            progress.pending.size, progress.failed.size)
        val canRetry = progress.state == "partial" && progress.failed.isNotEmpty()
        content.addView(infoView(status), matchWrap())
        content.addView(Button(this).apply {
            setText(if (canRetry) R.string.xingdun_import_retry else R.string.xingdun_import_refresh)
            isEnabled = operatingUserID == null
            setOnClickListener {
                if (importing || !sameOwner() || progress != memberImport) return@setOnClickListener
                if (canRetry) {
                    AlertDialog.Builder(this@XingDunGroupMembersActivity)
                        .setTitle(R.string.xingdun_import_retry)
                        .setMessage(getString(R.string.xingdun_import_retry_confirm) + "\n" + status)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            if (progress == memberImport && value == detail) checkImport(value, retry = true)
                        }.show()
                } else load()
            }
        }, matchWrap())
    }

    private fun showLoading() {
        content.removeAllViews()
        content.gravity = Gravity.CENTER_HORIZONTAL
        content.addView(ProgressBar(this), LinearLayout.LayoutParams(48.dp(), 48.dp()).apply { topMargin = 80.dp() })
        content.addView(TextView(this).apply {
            setText(R.string.xingdun_group_members_loading)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(colors().textColorSecondary)
            gravity = Gravity.CENTER
            setPadding(0, 16.dp(), 0, 0)
        })
    }

    private fun showLoadError(error: Throwable) {
        detail = null
        members = emptyList()
        listContainer = null
        val current = colors()
        content.removeAllViews()
        content.gravity = Gravity.CENTER_HORIZONTAL
        content.addView(TextView(this).apply {
            setText(R.string.xingdun_group_members_load_failed)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(current.textColorPrimary)
            gravity = Gravity.CENTER
        }, matchWrap().apply { topMargin = 72.dp() })
        content.addView(TextView(this).apply {
            text = context.communicationError(error, R.string.xingdun_group_info_load_failed_message)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(current.textColorSecondary)
            gravity = Gravity.CENTER
            setPadding(12.dp(), 12.dp(), 12.dp(), 18.dp())
        })
        content.addView(Button(this).apply {
            setText(R.string.xingdun_group_info_retry)
            setOnClickListener {
                showLoading()
                load()
            }
        })
    }

    private fun render(value: XingDunGroupDetail) {
        val current = colors()
        titleView.text = when (moderation) {
            1 -> getString(R.string.personal_mute)
            2 -> getString(R.string.personal_muted)
            else -> getString(R.string.xingdun_group_members_title_count, members.size)
        }
        content.removeAllViews()
        content.gravity = Gravity.NO_GRAVITY
        content.setBackgroundColor(current.bgColorTopBar)

        if (moderation == 0 && value.currentUserRole == "owner") {
            memberImport?.takeUnless { it.state == "completed" }?.let { showImportRow(value, it) }
        }
        if (moderation == 0 && XingDunGroupMemberPolicy.canInvite(value)) {
            content.addView(inviteMembersRow(current), matchWrap())
        }
        content.addView(searchField(current, value.canEditManagement), matchWrap())

        warningMessage?.takeIf(String::isNotBlank)?.let { message ->
            content.addView(infoView(message), matchWrap().apply { topMargin = 10.dp() })
        }

        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listContainer, matchWrap().apply { topMargin = 12.dp() })
        renderMemberList(value)
    }

    private fun searchField(colors: ColorTokens, canSearchProfiles: Boolean) = EditText(this).apply {
        setSingleLine(true)
        setText(searchQuery)
        setSelection(text.length)
        setHint(if (canSearchProfiles) R.string.xingdun_group_members_search_all else R.string.xingdun_group_members_search)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(colors.textColorPrimary)
        setHintTextColor(colors.textColorTertiary)
        background = rounded(colors.bgColorInput, 22f)
        setPadding(18.dp(), 10.dp(), 18.dp(), 10.dp())
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                shown = DISPLAY_PAGE_SIZE
                scroll.scrollTo(0, 0)
                listContainer?.removeAllViews()
                detail?.let(::renderMemberList)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun inviteMembersRow(colors: ColorTokens) = TextView(this).apply {
        setText(R.string.xingdun_group_invite_members)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(BRAND)
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(colors.bgColorOperate, 18f)
        compoundDrawablePadding = 10.dp()
        setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_input_add, 0, R.drawable.demo_ic_arrow_right, 0)
        setPadding(18.dp(), 0, 14.dp(), 0)
        minimumHeight = 58.dp()
        isClickable = operatingUserID == null
        isFocusable = operatingUserID == null
        alpha = if (operatingUserID == null) 1f else 0.5f
        setOnClickListener { showInviteMembersPicker() }
    }

    private fun loadSearchContacts(value: XingDunGroupDetail) {
        if (contactsJob != null || contacts != null || contactsFailed || !value.canEditManagement) return
        val version = loadVersion
        val roster = members
        contactsJob = activityScope?.launch {
            try {
                val directory = if (isDebugPreview) previewContacts() else loadGroupSearchContacts(::sameOwner)
                val byId = withContext(Dispatchers.Default) {
                    val ids = roster.mapTo(hashSetOf()) { it.userId }
                    directory.asSequence().filter { it.timUserId in ids }.associateBy { it.timUserId }
                }
                if (version != loadVersion || detail !== value || (!isDebugPreview && !sameOwner())) return@launch
                contacts = byId
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (version != loadVersion || detail !== value) return@launch
                contactsFailed = true
            }
            contactsJob = null
            renderMemberList(value)
        }
    }

    private fun renderMemberList(value: XingDunGroupDetail) {
        if (!listActive) return
        val container = listContainer ?: return
        if (!isDebugPreview && !sameOwner()) { finish(); return }
        root.removeCallbacks(refreshExpiry)
        val now = System.currentTimeMillis()
        members.asSequence().filter { it.isMuted && it.muteUntil > now / 1000 }
            .minOfOrNull { it.muteUntil }?.let { end ->
                root.postDelayed(refreshExpiry, minOf(60_000L, end * 1000 - now + 100))
            }
        val query = searchQuery.trim()
        val needsContacts = query.isNotEmpty() && value.canEditManagement && contacts == null
        if (needsContacts) loadSearchContacts(value)
        val viewer = currentUserID()
        val mode = moderation
        val eligible = members.asSequence().filter {
            mode == 0 || (XingDunGroupMemberPolicy.canMute(value, it, viewer) && (mode != 2 || it.mutedNow()))
        }
        val directory = contacts.orEmpty()
        searchJob?.cancel()
        searchJob = activityScope?.launch {
            val results = withContext(Dispatchers.Default) {
                value.searchMembers(eligible, query, directory)
            }
            if (container !== listContainer || detail !== value || (!isDebugPreview && !sameOwner())) return@launch
            showMatches(container, value, results, needsContacts)
        }
    }

    private fun showMatches(
        container: LinearLayout,
        value: XingDunGroupDetail,
        results: List<GroupMemberMatch>,
        needsContacts: Boolean,
    ) {
        val current = colors()
        container.removeAllViews()
        if (needsContacts) {
            container.addView(TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(12.dp(), 12.dp(), 12.dp(), 12.dp())
                if (contactsFailed) {
                    setText(R.string.xingdun_group_administrator_contacts_retry)
                    setTextColor(BRAND)
                    setOnClickListener {
                        contactsFailed = false
                        renderMemberList(value)
                    }
                } else {
                    setText(R.string.xingdun_group_administrator_contacts_loading)
                    setTextColor(current.textColorSecondary)
                }
            }, matchWrap())
        }
        if (results.isEmpty()) {
            if (needsContacts) return
            container.addView(TextView(this).apply {
                setText(if (searchQuery.isBlank()) R.string.xingdun_group_members_empty else R.string.xingdun_group_members_no_match)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(current.textColorTertiary)
                setPadding(16.dp(), 64.dp(), 16.dp(), 64.dp())
            }, matchWrap())
            return
        }
        val card = card(current)
        var rendered = 0
        fun appendRows() {
            while (rendered < minOf(shown, results.size)) {
                if (rendered > 0) card.addView(rowDivider(current))
                val match = results[rendered++]
                card.addView(memberRow(match.member, match.subtitle, value, current))
            }
        }
        appendRows()
        container.addView(card, matchWrap())
        if (rendered < results.size) {
            container.addView(Button(this).apply {
                setText(R.string.personal_more)
                setOnClickListener {
                    if (!isDebugPreview && !sameOwner()) { finish(); return@setOnClickListener }
                    shown += DISPLAY_PAGE_SIZE
                    appendRows()
                    if (rendered == results.size) container.removeView(this)
                }
            }, matchWrap())
        }
    }

    private fun memberRow(
        member: XingDunGroupMember,
        subtitle: String?,
        value: XingDunGroupDetail,
        colors: ColorTokens,
    ): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 68.dp()
            setPadding(14.dp(), 9.dp(), 12.dp(), 9.dp())
            val isOperating = operatingUserID == member.userId
            alpha = if (isOperating) 0.5f else 1f
            isClickable = !isOperating
            if (!isOperating) setOnClickListener {
                if (moderation == 0) openMember(member, value) else showMemberActions(member, value)
            }
            addView(Avatar(this@XingDunGroupMembersActivity).apply {
                setSize(Avatar.AvatarSize.M)
                setContent(Avatar.AvatarContent.Image(member.avatar, member.displayName()))
            })
            addView(LinearLayout(this@XingDunGroupMembersActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(12.dp(), 0, 8.dp(), 0)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply {
                        text = member.displayName()
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        setTextColor(colors.textColorPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    if (subtitle != null) addView(TextView(context).apply {
                        text = subtitle
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTextColor(colors.textColorSecondary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (member.role != XingDunGroupMemberPolicy.ROLE_MEMBER) {
                    addView(roleBadge(member.role, colors), LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = 6.dp() })
                }
                if (member.mutedNow()) {
                    addView(TextView(this@XingDunGroupMembersActivity).apply {
                        text = if (member.muteUntil > 0) getString(R.string.personal_remaining,
                            (member.muteUntil - System.currentTimeMillis() / 1000 + 59) / 60) else "🔇"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        contentDescription = getString(R.string.xingdun_group_member_muted)
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = 6.dp() })
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val canMute = XingDunGroupMemberPolicy.canMute(value, member, currentUserID())
            val canChangeRole = XingDunGroupMemberPolicy.canChangeAdministrator(value, member, currentUserID())
            val canRemove = XingDunGroupMemberPolicy.canRemove(value, member, currentUserID())
            if (canMute || canChangeRole || canRemove) {
                addView(TextView(this@XingDunGroupMembersActivity).apply {
                    text = "⋯"
                    contentDescription = getString(R.string.xingdun_group_member_manage, member.displayName())
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    setTextColor(colors.textColorSecondary)
                    setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
                    isClickable = !isOperating
                    if (!isOperating) setOnClickListener { showMemberActions(member, value) }
                })
            }
        }

    private fun roleBadge(role: String, colors: ColorTokens) = TextView(this).apply {
        setText(if (role == XingDunGroupMemberPolicy.ROLE_OWNER) {
            R.string.xingdun_group_member_owner
        } else {
            R.string.xingdun_group_member_administrator
        })
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(BRAND)
        setPadding(7.dp(), 2.dp(), 7.dp(), 2.dp())
        background = rounded(colors.buttonColorPrimaryDisabled, 5f)
    }

    private fun openMember(member: XingDunGroupMember, value: XingDunGroupDetail) {
        if (!XingDunGroupMemberPolicy.canViewCard(value, member, currentUserID())) {
            Toast.makeText(this, R.string.xingdun_group_member_card_restricted, Toast.LENGTH_LONG).show()
            return
        }
        XingDunContactDetailActivity.startFromGroup(this, groupID, member.userId, member.nickname, member.avatar)
    }

    private fun confirmRemove(member: XingDunGroupMember) {
        AlertDialog.Builder(this)
            .setTitle(R.string.xingdun_group_member_remove_title)
            .setMessage(R.string.xingdun_group_member_remove_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.xingdun_group_member_remove) { _, _ -> remove(member) }
            .show()
    }

    private fun showInviteMembersPicker() {
        if (operatingUserID != null) return
        if (importing) {
            Toast.makeText(this, R.string.xingdun_group_members_loading, Toast.LENGTH_SHORT).show()
            return
        }
        if (isDebugPreview) {
            Toast.makeText(this, R.string.xingdun_group_invite_preview, Toast.LENGTH_SHORT).show()
            return
        }
        operatingUserID = OPERATION_INVITE
        detail?.let(::render)
        ContactStore.shared.loadFriends(object : CompletionHandler {
            override fun onSuccess() = runOnUiThread {
                operatingUserID = null
                if (!sameOwner() || isDestroyed) return@runOnUiThread
                val existing = members.mapTo(mutableSetOf()) { it.userId }
                val slots = detail?.let { it.maxMember?.minus(maxOf(it.memberCount, existing.size)) } ?: 100
                if (slots <= 0) {
                    warningMessage = getString(R.string.xingdun_invite_full)
                    detail?.let(::render)
                    return@runOnUiThread
                }
                existing.addAll(memberImport?.pending.orEmpty())
                val contacts = ContactStore.shared.state.friendList.value.filterNot { it.userID in existing }
                detail?.let(::render)
                if (contacts.isEmpty()) {
                    Toast.makeText(
                        this@XingDunGroupMembersActivity,
                        R.string.xingdun_group_invite_no_contacts,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@runOnUiThread
                }
                ContactPickerDialog(
                    context = this@XingDunGroupMembersActivity,
                    title = getString(R.string.xingdun_group_invite_members),
                    contacts = contacts,
                    maxSelection = slots,
                    onConfirm = { selected -> inviteMembers(selected) },
                ).show()
            }

            override fun onFailure(code: Int, desc: String) = runOnUiThread {
                operatingUserID = null
                warningMessage = getString(ChatFeedback.sdk(code, R.string.xingdun_group_invite_contacts_failed))
                detail?.let(::render)
            }
        })
    }

    private fun inviteMembers(contacts: List<ContactInfo>) {
        if (contacts.isEmpty() || operatingUserID != null || !sameOwner()) return
        operatingUserID = OPERATION_INVITE
        warningMessage = null
        detail?.let(::render)
        val dispatched = BusinessActionRegistry.dispatch(
            BusinessAction.InviteGroupMembers(groupID, contacts.map(ContactInfo::userID)),
            object : BusinessActionCompletion {
                override fun onSuccess(result: BusinessActionResult) = runOnUiThread {
                    operatingUserID = null
                    Toast.makeText(
                        this@XingDunGroupMembersActivity,
                        R.string.xingdun_group_invite_sent,
                        Toast.LENGTH_SHORT,
                    ).show()
                    load()
                }

                override fun onFailure(code: Int, description: String) = runOnUiThread {
                    operatingUserID = null
                    load(description.ifBlank { getString(R.string.xingdun_group_invite_failed) })
                }
            },
        )
        if (!dispatched) {
            operatingUserID = null
            warningMessage = getString(R.string.xingdun_group_management_handler_unavailable)
            detail?.let(::render)
        }
    }

    private fun showMemberActions(member: XingDunGroupMember, value: XingDunGroupDetail) {
        val actions = mutableListOf<MemberAction>()
        if (XingDunGroupMemberPolicy.canMute(value, member, currentUserID())) {
            if (member.mutedNow()) {
                actions += MemberAction(getString(R.string.xingdun_unmute_member), 0L)
            }
            actions += MemberAction(getString(R.string.personal_custom), custom = true)
            run {
                actions += MemberAction(getString(R.string.xingdun_group_mute_ten_minutes), 10 * 60L)
                actions += MemberAction(getString(R.string.xingdun_group_mute_one_hour), 60 * 60L)
                actions += MemberAction(getString(R.string.personal_hours, 12), 43200L)
                for (days in listOf(1, 7, 30, 365)) {
                    actions += MemberAction(getString(R.string.personal_days, days), days * 86400L)
                }
            }
        }
        if (moderation == 0 && XingDunGroupMemberPolicy.canChangeAdministrator(value, member, currentUserID())) {
            actions += MemberAction(
                getString(if (member.role == XingDunGroupMemberPolicy.ROLE_ADMINISTRATOR) {
                    R.string.xingdun_group_administrator_cancel
                } else {
                    R.string.xingdun_group_administrator_set
                }),
                roleEnabled = member.role != XingDunGroupMemberPolicy.ROLE_ADMINISTRATOR,
            )
        }
        if (moderation == 0 && XingDunGroupMemberPolicy.canRemove(value, member, currentUserID())) {
            actions += MemberAction(getString(R.string.xingdun_group_member_remove), remove = true)
        }
        if (actions.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.xingdun_group_member_manage, member.displayName()))
            .setItems(actions.map(MemberAction::title).toTypedArray()) { _, index ->
                val action = actions[index]
                when {
                    action.custom -> customMute(member)
                    action.remove -> confirmRemove(member)
                    action.roleEnabled != null -> setAdministrator(member, action.roleEnabled)
                    action.muteDurationSeconds != null -> setMemberMuted(member, action.muteDurationSeconds)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun customMute(member: XingDunGroupMember) {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setHint(R.string.personal_minutes)
        }
        val dialog = AlertDialog.Builder(this).setTitle(member.displayName()).setView(input)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val minutes = input.text.toString().toIntOrNull()
            if (minutes == null || minutes !in 1..525600) {
                input.error = getString(R.string.personal_minutes)
            } else {
                dialog.dismiss()
                setMemberMuted(member, minutes * 60L)
            }
        }
    }

    private fun setMemberMuted(member: XingDunGroupMember, durationSeconds: Long) =
        dispatchMemberAction(
            member,
            BusinessAction.MuteGroupMember(groupID, member.userId, durationSeconds),
            if (durationSeconds == 0L) R.string.xingdun_group_member_unmuted else R.string.xingdun_group_member_muted_success,
        )

    private fun setAdministrator(member: XingDunGroupMember, enabled: Boolean) =
        dispatchMemberAction(
            member,
            BusinessAction.SetGroupAdministrator(groupID, member.userId, enabled),
            if (enabled) R.string.xingdun_group_administrator_added else R.string.xingdun_group_administrator_removed,
        )

    private fun dispatchMemberAction(member: XingDunGroupMember, action: BusinessAction, successMessage: Int) {
        if (operatingUserID != null) return
        operatingUserID = member.userId
        warningMessage = null
        detail?.let(::render)
        val dispatched = BusinessActionRegistry.dispatch(action, object : BusinessActionCompletion {
            override fun onSuccess(result: BusinessActionResult) = runOnUiThread {
                operatingUserID = null
                Toast.makeText(this@XingDunGroupMembersActivity, successMessage, Toast.LENGTH_SHORT).show()
                load()
            }

            override fun onFailure(code: Int, description: String) = runOnUiThread {
                operatingUserID = null
                warningMessage = description.ifBlank { getString(R.string.xingdun_group_management_action_failed) }
                detail?.let(::render)
            }
        })
        if (!dispatched) {
            operatingUserID = null
            warningMessage = getString(R.string.xingdun_group_management_handler_unavailable)
            detail?.let(::render)
        }
    }

    private fun remove(member: XingDunGroupMember) {
        if (operatingUserID != null) return
        if (isDebugPreview) {
            members = members.filterNot { it.userId == member.userId }
            detail?.let(::render)
            Toast.makeText(this, R.string.xingdun_group_member_removed, Toast.LENGTH_SHORT).show()
            return
        }
        operatingUserID = member.userId
        warningMessage = null
        detail?.let(::render)
        val dispatched = BusinessActionRegistry.dispatch(
            BusinessAction.RemoveGroupMembers(groupID, listOf(member.userId)),
            object : BusinessActionCompletion {
                override fun onSuccess(result: BusinessActionResult) {
                    runOnUiThread {
                        operatingUserID = null
                        members = members.filterNot { it.userId == member.userId }
                        detail?.let(::render)
                        Toast.makeText(
                            this@XingDunGroupMembersActivity,
                            R.string.xingdun_group_member_removed,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }

                override fun onFailure(code: Int, description: String) {
                    runOnUiThread {
                        operatingUserID = null
                        warningMessage = description.ifBlank { getString(R.string.xingdun_group_management_action_failed) }
                        detail?.let(::render)
                    }
                }
            },
        )
        if (!dispatched) {
            operatingUserID = null
            warningMessage = getString(R.string.xingdun_group_management_action_failed)
            detail?.let(::render)
        }
    }

    private fun currentUserID(): String = if (isDebugPreview) {
        PREVIEW_CURRENT_USER_ID
    } else {
        account?.timUserId.orEmpty()
    }

    private fun XingDunGroupMember.displayName(): String = nickname.ifBlank { userId }

    private fun infoView(message: String) = TextView(this).apply {
        text = message
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(WARNING)
        background = rounded(0xFFFFF4E5.toInt(), 12f)
        setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp())
    }

    internal open fun previewDetail() = XingDunGroupDetail(
        groupId = groupID,
        name = getString(R.string.xingdun_group_info_preview_name),
        ownerUserId = PREVIEW_CURRENT_USER_ID,
        currentUserRole = XingDunGroupMemberPolicy.ROLE_OWNER,
        groupType = "Public",
        viewMemberCardMode = 2,
    )

    internal open suspend fun previewContacts(): List<XingDunAdministratorContact> = emptyList()

    internal open fun previewMembers() = listOf(
        XingDunGroupMember(PREVIEW_CURRENT_USER_ID, getString(R.string.xingdun_group_preview_owner), role = XingDunGroupMemberPolicy.ROLE_OWNER),
        XingDunGroupMember("xd_admin_01", getString(R.string.xingdun_group_preview_administrator_one), role = XingDunGroupMemberPolicy.ROLE_ADMINISTRATOR),
        XingDunGroupMember("xd_member_01", getString(R.string.xingdun_group_preview_member_one), role = XingDunGroupMemberPolicy.ROLE_MEMBER, isMuted = true),
        XingDunGroupMember("xd_member_02", getString(R.string.xingdun_group_preview_member_two), role = XingDunGroupMemberPolicy.ROLE_MEMBER),
        XingDunGroupMember("xd_member_03", getString(R.string.xingdun_group_preview_member_three), role = XingDunGroupMemberPolicy.ROLE_MEMBER),
    ).sortedWith(memberComparator)

    private fun card(colors: ColorTokens) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(colors.bgColorOperate, 18f)
        clipToOutline = true
    }

    private fun rowDivider(colors: ColorTokens) = View(this).apply {
        setBackgroundColor(colors.strokeColorPrimary)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = 66.dp() }
    }

    private fun applyHeaderTheme(colors: ColorTokens) {
        root.setBackgroundColor(colors.bgColorTopBar)
        header.setBackgroundColor(colors.bgColorOperate)
        titleView.setTextColor(colors.textColorPrimary)
        back.imageTintList = ColorStateList.valueOf(colors.textColorSecondary)
        divider.setBackgroundColor(colors.strokeColorPrimary)
    }

    private fun colors(): ColorTokens = themeStore.themeState.value.currentTheme.tokens.color

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_MODERATION = "member_moderation"
        private const val EXTRA_GROUP_ID = "group_id"
        const val EXTRA_DEBUG_PREVIEW = "xingdun_debug_group_members_preview"
        private const val DISPLAY_PAGE_SIZE = 50
        private const val PREVIEW_CURRENT_USER_ID = "xd_owner"
        private const val BRAND = 0xFF23B39C.toInt()
        private const val WARNING = 0xFFB36A00.toInt()
        private const val DANGER = 0xFFE34D59.toInt()
        private const val OPERATION_INVITE = "__invite__"

        private val memberComparator = compareBy<XingDunGroupMember> {
            when (it.role) {
                XingDunGroupMemberPolicy.ROLE_OWNER -> 0
                XingDunGroupMemberPolicy.ROLE_ADMINISTRATOR -> 1
                else -> 2
            }
        }.thenBy { it.nickname.ifBlank { it.userId }.lowercase() }
            .thenBy { it.userId.lowercase() }

        fun intent(context: Context, groupID: String, debugPreview: Boolean = false): Intent =
            Intent(context, XingDunGroupMembersActivity::class.java)
                .putExtra(EXTRA_GROUP_ID, groupID)
                .putExtra(EXTRA_DEBUG_PREVIEW, debugPreview)

        fun start(context: Context, groupID: String) {
            context.startActivity(intent(context, groupID))
        }
    }

    private data class MemberAction(
        val title: String,
        val muteDurationSeconds: Long? = null,
        val roleEnabled: Boolean? = null,
        val remove: Boolean = false,
        val custom: Boolean = false,
    )
}
