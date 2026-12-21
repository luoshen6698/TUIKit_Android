package io.trtc.tuikit.chat.uikit.components.contactlist.ui.addchat

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import io.trtc.tuikit.atomicx.common.util.ScreenUtil.dp2px
import io.trtc.tuikit.atomicx.theme.ThemeStore
import io.trtc.tuikit.atomicx.theme.tokens.ColorTokens
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo

internal class SelectedContactsBottomBar(
    context: Context,
    selectedContacts: List<ContactInfo>,
    private val lockedUserIDs: Set<String>,
    private val onContactRemove: (ContactInfo) -> Unit,
) : LinearLayout(context) {

    private val strip = SelectedAvatarStrip(context, lockedUserIDs, onContactRemove)

    init {
        val colors = getColors()
        val dm = context.resources.displayMetrics

        orientation = VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        setBackgroundColor(colors.bgColorOperate)
        setPadding(
            dp2px(12f, dm).toInt(),
            dp2px(8f, dm).toInt(),
            dp2px(12f, dm).toInt(),
            dp2px(8f, dm).toInt(),
        )

        addView(strip)
        addView(View(context).apply {
            setBackgroundColor(colors.strokeColorSecondary)
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                dp2px(0.5f, dm).toInt().coerceAtLeast(1),
            ).apply {
                topMargin = dp2px(8f, dm).toInt()
            }
        })

        update(selectedContacts)
    }

    fun update(selectedContacts: List<ContactInfo>) {
        visibility = if (selectedContacts.isEmpty()) View.GONE else View.VISIBLE
        strip.update(selectedContacts)
    }

    private fun getColors(): ColorTokens {
        return ThemeStore.shared(context).themeState.value.currentTheme.tokens.color
    }
}
