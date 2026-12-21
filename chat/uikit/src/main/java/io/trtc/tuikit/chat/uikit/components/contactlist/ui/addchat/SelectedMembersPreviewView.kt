package io.trtc.tuikit.chat.uikit.components.contactlist.ui.addchat
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.atomicx.common.util.ScreenUtil.dp2px
import io.trtc.tuikit.atomicx.theme.ThemeStore
import io.trtc.tuikit.atomicx.theme.tokens.ColorTokens
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo

internal class SelectedMembersPreviewView(
    context: Context,
    selectedContacts: List<ContactInfo>
) : LinearLayout(context) {

    private val strip = SelectedAvatarStrip(context)

    init {
        val colors = getColors()
        val dm = context.resources.displayMetrics

        orientation = VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setBackgroundColor(colors.bgColorTopBar)

        addView(TextView(context).apply {
            text = context.getString(R.string.contact_list_selected_group_member)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(colors.textColorPrimary)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(
                dp2px(16f, dm).toInt(),
                dp2px(12f, dm).toInt(),
                dp2px(16f, dm).toInt(),
                dp2px(8f, dm).toInt()
            )
        })

        addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, strip.layoutParams.height).apply {
            marginStart = dp2px(16f, dm).toInt()
            marginEnd = marginStart
            bottomMargin = marginStart
        })
        update(selectedContacts)
    }

    fun update(selectedContacts: List<ContactInfo>) {
        strip.update(selectedContacts)
    }

    private fun getColors(): ColorTokens {
        return ThemeStore.shared(context).themeState.value.currentTheme.tokens.color
    }
}
