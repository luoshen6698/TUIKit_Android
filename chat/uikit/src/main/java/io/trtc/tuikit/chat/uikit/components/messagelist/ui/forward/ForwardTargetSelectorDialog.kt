package io.trtc.tuikit.chat.uikit.components.messagelist.ui.forward
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.chat.uikit.components.common.ConversationIDUtil
import io.trtc.tuikit.chat.uikit.components.common.expandTouchTarget
import io.trtc.tuikit.atomicx.common.util.ScreenUtil.dp2px
import io.trtc.tuikit.chat.uikit.components.common.WindowThemeUtil
import io.trtc.tuikit.chat.uikit.components.common.displayName
import io.trtc.tuikit.atomicx.theme.ThemeStore
import io.trtc.tuikit.atomicx.theme.tokens.ColorTokens
import io.trtc.tuikit.chat.uikit.components.widgets.Avatar
import io.trtc.tuikit.chat.uikit.components.widgets.DialogNavBar
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import android.widget.Toast
import io.trtc.tuikit.atomicxcore.api.group.GroupStore
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.forward.ForwardSelection.Target
import io.trtc.tuikit.chat.uikit.components.userpicker.model.UserPickerData
import io.trtc.tuikit.chat.uikit.components.userpicker.ui.UserPickerDialog
import io.trtc.tuikit.atomicxcore.api.contact.ContactStore
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class ForwardTargetSelectorDialog(
    context: Context,
    private val onConfirm: (List<String>) -> Unit
) : Dialog(context, android.R.style.Theme_NoTitleBar) {

    private val density = context.resources.displayMetrics.density
    private val dm = context.resources.displayMetrics
    private val themeStore = ThemeStore.shared(context)
    private val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val conversationStore = ForwardConversationStore(scope = dialogScope)
    private val contactStore: ContactStore = ContactStore.shared
    private val groupStore = GroupStore.shared
    private val owner = LoginStore.shared.loginState.loginUserInfo.value?.userID
    private val selection = ForwardSelection()
    private enum class Category(val title: Int, val selectAll: Int) {
        FRIENDS(R.string.message_list_select_from_contacts, R.string.forward_all_friends),
        GROUPS(R.string.forward_select_groups, R.string.forward_all_groups),
    }
    private val categories = mutableMapOf<Category, List<Target>>()
    private val pending = mutableSetOf<Category>()
    private val toggles = mutableMapOf<Category, TextView>()

    private lateinit var rootLayout: LinearLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: ConversationSelectorAdapter
    private lateinit var bottomBar: View
    private lateinit var avatarStrip: LinearLayout
    private lateinit var confirmButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)

        val colors = colors()
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            WindowThemeUtil.applyDialogSystemBarStyle(this, colors)
        }

        setContentView(buildContentView())
        collectState()
        Category.values().forEach(::loadCategory)
    }

    override fun dismiss() {
        dialogScope.cancel()
        super.dismiss()
    }

    private fun buildContentView(): View {
        val colors = colors()
        rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LOCALE
            setBackgroundColor(colors.bgColorOperate)
            fitsSystemWindows = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        rootLayout.addView(
            DialogNavBar.create(
                context,
                DialogNavBar.Config(
                    mode = DialogNavBar.Mode.CancelTitleConfirm,
                    title = context.getString(R.string.message_list_select_conversation),
                    colors = colors,
                    onLeadingClick = { dismiss() },
                    showConfirm = false,
                    horizontalPaddingDp = 16f
                )
            )
        )

        Category.values().forEach { category ->
            rootLayout.addView(
                buildCategoryEntry(colors, category),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }

        rootLayout.addView(
            buildSectionLabel(colors),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        adapter = ConversationSelectorAdapter(
            onToggle = { conversation -> toggleConversation(conversation) }
        )
        recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@ForwardTargetSelectorDialog.adapter
            overScrollMode = RecyclerView.OVER_SCROLL_NEVER
            setBackgroundColor(colors.bgColorOperate)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val total = lm.itemCount
                    val lastVisible = lm.findLastVisibleItemPosition()
                    if (total > 0 && lastVisible >= total - 3) {
                        conversationStore.loadMoreConversation()
                    }
                }
            })
        }
        rootLayout.addView(
            recyclerView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        bottomBar = buildBottomBar(colors)
        rootLayout.addView(
            bottomBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        refreshBottomBar()
        return rootLayout
    }

    private fun buildCategoryEntry(colors: ColorTokens, category: Category): View {
        val hPad = dp2px(16f, dm).roundToInt()
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(hPad, 0, hPad, 0)
            setBackgroundColor(colors.bgColorOperate)
            isClickable = true
            isFocusable = true
            minimumHeight = dp2px(56f, dm).roundToInt()
            setOnClickListener { pick(category, all = false) }

            val title = TextView(context).apply {
                setText(category.title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(colors.textColorPrimary)
            }
            addView(
                title,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )

            addView(TextView(context).apply {
                setText(category.selectAll)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(colors.buttonColorPrimaryDefault)
                gravity = Gravity.CENTER
                minimumHeight = dp2px(48f, dm).roundToInt()
                setPadding(hPad, 0, 0, 0)
                setOnClickListener { pick(category, all = true) }
                toggles[category] = this
            })
        }
    }

    private fun buildSectionLabel(colors: ColorTokens): View {
        val hPad = dp2px(16f, dm).roundToInt()
        val vPad = dp2px(8f, dm).roundToInt()
        return TextView(context).apply {
            text = context.getString(R.string.message_list_recent_conversations)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(colors.textColorSecondary)
            setPadding(hPad, vPad, hPad, vPad)
            setBackgroundColor(colors.bgColorInput)
        }
    }

    private fun buildBottomBar(colors: ColorTokens): View {
        val hPad = dp2px(12f, dm).roundToInt()
        val vPad = dp2px(10f, dm).roundToInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(hPad, vPad, hPad, vPad)
            setBackgroundColor(colors.bgColorOperate)
        }

        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        avatarStrip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scroll.addView(
            avatarStrip,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        )

        confirmButton = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            val btnHPad = dp2px(16f, dm).roundToInt()
            val btnVPad = dp2px(8f, dm).roundToInt()
            setPadding(btnHPad, btnVPad, btnHPad, btnVPad)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!sameAccount()) return@setOnClickListener
                val ids = selection.ids
                if (ids.isNotEmpty() && isEnabled) {
                    isEnabled = false
                    onConfirm(ids)
                    dismiss()
                }
            }
        }
        container.addView(
            confirmButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp2px(12f, dm).roundToInt()
            }
        )
        confirmButton.expandTouchTarget()
        return container
    }

    private fun sameAccount(): Boolean {
        if (!owner.isNullOrBlank() && owner == LoginStore.shared.loginState.loginUserInfo.value?.userID) return true
        dismiss()
        return false
    }

    private fun pick(category: Category, all: Boolean) {
        if (!sameAccount()) return
        val targets = categories[category]
        if (targets == null) {
            loadCategory(category)
            Toast.makeText(context, R.string.forward_loading, Toast.LENGTH_SHORT).show()
            return
        }
        if (targets.isEmpty()) {
            Toast.makeText(context, R.string.forward_empty, Toast.LENGTH_SHORT).show()
            return
        }
        if (all) {
            changed(selection.toggleAll(targets))
            return
        }
        val preselected = targets.map { it.key }.filter { it in selection }
        val remaining = ForwardSelection.MAX_TARGETS - selection.items.size + preselected.size
        if (remaining == 0) return changed(false)
        UserPickerDialog(
            context = context,
            title = context.getString(category.title),
            dataSource = targets.map { UserPickerData(it.key, it.fallback, it.avatarUrl, it) },
            maxCount = remaining,
            preSelectedKeys = preselected,
            allowEmptyConfirm = preselected.isNotEmpty(),
            onMaxCountExceeded = { changed(false) },
            onConfirm = { chosen ->
                if (sameAccount()) changed(selection.replace(targets, chosen))
            }
        ).show()
    }

    private fun changed(ok: Boolean) {
        if (!ok) {
            Toast.makeText(context, context.getString(R.string.forward_limit, ForwardSelection.MAX_TARGETS), Toast.LENGTH_LONG).show()
            return
        }
        refreshBottomBar()
        adapter.notifyDataSetChanged()
    }

    private fun toggleConversation(conversation: ConversationInfo) {
        if (!sameAccount()) return
        val target = Target(conversation.conversationID, conversation.avatarURL.orEmpty(),
            conversation.title?.takeIf { it.isNotBlank() } ?: conversation.conversationID)
        changed(selection.toggleAll(listOf(target)))
    }

    private fun collectState() {
        dialogScope.launch {
            conversationStore.conversationList.collectLatest { list ->
                adapter.submitList(list)
            }
        }
        dialogScope.launch {
            themeStore.themeState.collectLatest {
                val colors = it.currentTheme.tokens.color
                rootLayout.setBackgroundColor(colors.bgColorOperate)
                recyclerView.setBackgroundColor(colors.bgColorOperate)
                adapter.notifyDataSetChanged()
                refreshBottomBar()
            }
        }
    }

    private fun loadCategory(category: Category) {
        if (!pending.add(category)) return
        val callback = object : CompletionHandler {
            override fun onSuccess() {
                dialogScope.launch {
                    if (!sameAccount()) return@launch
                    pending.remove(category)
                    categories[category] = when (category) {
                        Category.FRIENDS -> contactStore.state.friendList.value
                            .filter { it.userID.isNotBlank() && it.userID != owner }
                            .map { Target(ConversationIDUtil.fromUser(it.userID), it.avatarURL.orEmpty(), it.displayName) }
                        Category.GROUPS -> groupStore.state.joinedGroupList.value
                            .filter { it.groupID.isNotBlank() }
                            .map { Target(ConversationIDUtil.fromGroup(it.groupID), it.avatarURL.orEmpty(),
                                it.groupName?.takeIf(String::isNotBlank) ?: it.groupID) }
                    }.distinctBy { it.key }
                    refreshBottomBar()
                }
            }
            override fun onFailure(code: Int, desc: String) {
                dialogScope.launch {
                    pending.remove(category)
                    Toast.makeText(context, R.string.forward_load_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
        when (category) {
            Category.FRIENDS -> contactStore.loadFriends(callback)
            Category.GROUPS -> groupStore.loadJoinedGroups(callback)
        }
    }

    private fun refreshBottomBar() {
        if (!::avatarStrip.isInitialized || !::confirmButton.isInitialized) {
            return
        }
        val colors = colors()
        avatarStrip.removeAllViews()

        toggles.forEach { (category, button) ->
            button.setText(if (selection.includesAll(categories[category].orEmpty())) R.string.forward_clear else category.selectAll)
            button.setTextColor(colors.buttonColorPrimaryDefault)
        }
        val avatarSize = dp2px(32f, dm).roundToInt()
        selection.items.take(8).forEach { info ->
            val avatar = Avatar(context).apply {
                setSize(Avatar.AvatarSize.XS)
                setContent(
                    Avatar.AvatarContent.Image(
                        url = info.avatarUrl,
                        fallbackName = info.fallback
                    )
                )
            }
            avatarStrip.addView(
                avatar,
                LinearLayout.LayoutParams(avatarSize, avatarSize).apply {
                    marginEnd = dp2px(6f, dm).roundToInt()
                }
            )
        }

        val count = selection.items.size
        val enabled = count > 0
        confirmButton.text = context.getString(R.string.message_list_forward_button_text, count)
        confirmButton.isEnabled = enabled
        confirmButton.setTextColor(
            if (enabled) colors.textColorButton else colors.textColorButtonDisabled
        )
        confirmButton.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp2px(6f, dm)
            setColor(
                if (enabled) colors.buttonColorPrimaryDefault else colors.buttonColorPrimaryDisabled
            )
        }
    }

    private inner class ConversationSelectorAdapter(
        private val onToggle: (ConversationInfo) -> Unit
    ) : RecyclerView.Adapter<ConversationViewHolder>() {

        private var items: List<ConversationInfo> = emptyList()

        fun submitList(data: List<ConversationInfo>) {
            items = data
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ConversationViewHolder {
            val hPad = dp2px(16f, dm).roundToInt()
            val vPad = dp2px(10f, dm).roundToInt()
            val itemView = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(hPad, vPad, hPad, vPad)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val avatarView = Avatar(parent.context).apply {
                setSize(Avatar.AvatarSize.S)
            }
            val titleView = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }
            val checkBox = ImageView(parent.context)
            val checkSize = dp2px(22f, dm).roundToInt()
            val avatarSize = dp2px(40f, dm).roundToInt()

            itemView.addView(
                checkBox,
                LinearLayout.LayoutParams(checkSize, checkSize).apply {
                    marginEnd = dp2px(12f, dm).roundToInt()
                }
            )
            itemView.addView(avatarView, LinearLayout.LayoutParams(avatarSize, avatarSize))
            itemView.addView(
                titleView,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginStart = dp2px(12f, dm).roundToInt()
                }
            )
            return ConversationViewHolder(itemView, avatarView, titleView, checkBox)
        }

        override fun onBindViewHolder(holder: ConversationViewHolder, position: Int) {
            val conversation = items[position]
            val colors = colors()
            val title = conversation.title?.takeIf { it.isNotBlank() } ?: conversation.conversationID
            holder.titleView.text = title
            holder.titleView.setTextColor(colors.textColorPrimary)
            holder.avatarView.setContent(
                Avatar.AvatarContent.Image(
                    url = conversation.avatarURL.orEmpty(),
                    fallbackName = title
                )
            )
            val isSelected = conversation.conversationID in selection
            holder.checkBox.setImageResource(
                if (isSelected) {
                    R.drawable.message_list_multi_select_checkbox_checked
                } else {
                    R.drawable.message_list_multi_select_checkbox_unchecked
                }
            )
            holder.itemView.setBackgroundColor(colors.bgColorOperate)
            holder.itemView.setOnClickListener { onToggle(conversation) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class ConversationViewHolder(
        itemView: View,
        val avatarView: Avatar,
        val titleView: TextView,
        val checkBox: ImageView
    ) : RecyclerView.ViewHolder(itemView)

    private fun colors(): ColorTokens {
        return themeStore.themeState.value.currentTheme.tokens.color
    }
}
