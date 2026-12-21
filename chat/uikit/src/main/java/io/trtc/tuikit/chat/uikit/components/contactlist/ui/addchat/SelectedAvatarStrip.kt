package io.trtc.tuikit.chat.uikit.components.contactlist.ui.addchat

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.trtc.tuikit.atomicx.common.util.ScreenUtil.dp2px
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.chat.uikit.components.common.displayName
import io.trtc.tuikit.chat.uikit.components.widgets.Avatar

/** Bind only visible avatars, even when a tenant permits several thousand invitees. */
internal class SelectedAvatarStrip(
    context: Context,
    private val locked: Set<String> = emptySet(),
    private val remove: ((ContactInfo) -> Unit)? = null,
) : RecyclerView(context) {
    private fun dp(v: Float) = dp2px(v, resources.displayMetrics).toInt()
    private val avatarSize = if (remove == null) Avatar.AvatarSize.M else Avatar.AvatarSize.L
    private val itemSize = if (remove == null) dp(avatarSize.sizeDp) else dp(48f)
    private var contacts = emptyList<ContactInfo>()

    private inner class Holder(val frame: FrameLayout) : ViewHolder(frame) {
        val avatar = Avatar(context).apply {
            setSize(avatarSize)
            if (remove != null) setShape(Avatar.AvatarShape.RoundRectangle)
            val size = if (remove == null) itemSize else dp(40f)
            frame.addView(this, FrameLayout.LayoutParams(size, size, Gravity.START or Gravity.BOTTOM))
        }
        val clear = if (remove == null) null else TextView(context).apply {
            gravity = Gravity.CENTER
            text = "×"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(216, 67, 67)) }
            frame.addView(this, FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.END or Gravity.TOP))
        }
    }

    init {
        layoutManager = LinearLayoutManager(context, HORIZONTAL, false)
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, itemSize)
        itemAnimator = null
        adapter = object : Adapter<Holder>() {
            override fun getItemCount() = contacts.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                Holder(FrameLayout(context).apply {
                    layoutParams = LayoutParams(itemSize, itemSize).apply { marginEnd = dp(8f) }
                })

            override fun onBindViewHolder(holder: Holder, position: Int) {
                val contact = contacts[position]
                val url = contact.avatarURL
                holder.avatar.setContent(if (url.isNullOrEmpty()) Avatar.AvatarContent.Text(contact.displayName)
                    else Avatar.AvatarContent.Image(url, contact.displayName))
                holder.clear?.apply {
                    visibility = if (contact.userID in locked) View.GONE else View.VISIBLE
                    contentDescription = context.getString(R.string.contact_list_remove_selected_contact, contact.displayName)
                    setOnClickListener { remove?.invoke(contact) }
                }
            }
        }
    }

    fun update(selection: List<ContactInfo>) {
        if (contacts == selection) return
        val grew = selection.size > contacts.size
        contacts = selection
        adapter?.notifyDataSetChanged()
        if (grew && remove != null) scrollToPosition(selection.lastIndex)
    }
}
