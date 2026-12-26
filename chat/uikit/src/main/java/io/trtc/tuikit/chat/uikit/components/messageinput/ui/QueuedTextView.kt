package io.trtc.tuikit.chat.uikit.components.messageinput.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.trtc.tuikit.atomicx.theme.ThemeStore
import io.trtc.tuikit.atomicx.theme.tokens.ColorTokens
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.MessageInputViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Separate from SDK rows: a queued draft cannot be quoted, forwarded, read or retried. */
internal class QueuedTextView(context: Context) : ScrollView(context) {
    private val density = resources.displayMetrics.density
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
        setPadding(dp(12), 0, dp(12), dp(4))
    }
    private var job: Job? = null
    private fun dp(n: Int) = (n * density).toInt()

    init {
        isSaveEnabled = false
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        visibility = GONE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = minOf(dp(138), resources.displayMetrics.heightPixels / 5)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }

    fun bind(scope: CoroutineScope?, model: MessageInputViewModel?) {
        job?.cancel()
        column.removeAllViews()
        visibility = GONE
        val drafts = model?.queuedTexts ?: return
        job = scope?.launch {
            drafts.map { items -> items.filter { it.conversation == model.conversationID } }
                .distinctUntilChanged().collectLatest { rows ->
                    // Avoid flashing a placeholder during the normal fast path.
                    if (visibility == GONE && rows.isNotEmpty()) delay(220)
                    column.removeAllViews()
                    visibility = if (rows.isEmpty()) GONE else VISIBLE
                    if (rows.isEmpty()) return@collectLatest
                    rows.forEach { row ->
                        column.addView(TextView(context).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            textSize = 15f
                            text = row.text
                            setPadding(dp(12), dp(7), dp(12), dp(7))
                        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                            .apply { topMargin = dp(4) })
                    }
                    column.addView(TextView(context).apply {
                        textSize = 12f
                        setText(R.string.message_input_waiting_to_send)
                    })
                    updateColors(ThemeStore.shared(context).themeState.value.currentTheme.tokens.color)
                    post { scrollTo(0, column.height) }
                }
        }
    }

    fun updateColors(colors: ColorTokens) {
        for (index in 0 until column.childCount) {
            val label = column.getChildAt(index) as TextView
            val status = index == column.childCount - 1
            label.setTextColor(if (status) colors.textColorSecondary else colors.textColorPrimary)
            if (!status) label.background = GradientDrawable().apply {
                setColor(colors.bgColorInput)
                cornerRadius = dp(12).toFloat()
            }
        }
    }
}
