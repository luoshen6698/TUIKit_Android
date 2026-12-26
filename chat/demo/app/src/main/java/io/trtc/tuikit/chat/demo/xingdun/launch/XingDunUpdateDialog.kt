package io.trtc.tuikit.chat.demo.xingdun.launch

import android.view.View
import androidx.appcompat.app.AlertDialog
import io.trtc.tuikit.chat.app.BuildConfig
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunXyf01Routes
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue

internal object XingDunUpdateGuard {
    fun applies(flavor: String, enterprise: () -> XingDunBootstrapConfiguration?) =
        flavor == "xuyinfangim" && enterprise()?.let(XingDunXyf01Routes::applies) == true

    enum class Status { CLEAR, BUSY, UNKNOWN }

    fun status(queue: IMSendQueue?, hasSession: () -> Boolean): Status = try {
        when {
            queue?.outgoingStatusUnavailable == true -> Status.UNKNOWN
            queue?.hasOutgoingWork == true -> Status.BUSY
            queue == null && hasSession() -> Status.UNKNOWN
            else -> Status.CLEAR
        }
    } catch (_: Exception) {
        Status.UNKNOWN
    }
}

// The browser or store controls installation once we leave this app. Recheck
// on the actual tap, without changing the version gate or retrying any message.
internal fun AlertDialog.Builder.createUpdateDialog(
    mandatory: Boolean,
    details: String,
    enterprise: () -> XingDunBootstrapConfiguration? = XingDunSessionManager::currentEnterprise,
    hasSession: () -> Boolean = XingDunSessionManager::hasStoredSession,
    open: () -> Unit,
): AlertDialog {
    if (!XingDunUpdateGuard.applies(BuildConfig.FLAVOR, enterprise)) {
        return setMessage(details).setPositiveButton(R.string.xingdun_update_now) { _, _ -> open() }.create()
    }
    val reminder = context.getString(R.string.xingdun_update_send_reminder)
    setMessage(listOf(reminder, details).filter(String::isNotBlank).joinToString("\n\n"))
    setPositiveButton(R.string.xingdun_update_now, null)
    // A mandatory update must remain accessible if the old client can no longer
    // connect. Show a separate explicit action only after the interruption warning.
    if (mandatory) setNegativeButton(R.string.xingdun_update_download_anyway, null)
    return create().apply {
        setOnShowListener {
            val continueButton = getButton(AlertDialog.BUTTON_NEGATIVE).takeIf { mandatory }
            continueButton?.visibility = View.GONE
            fun download() {
                if (!isShowing) return
                dismiss()
                open()
            }
            getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val queue = IMSendQueue.current
                val status = XingDunUpdateGuard.status(queue, hasSession)
                if (status == XingDunUpdateGuard.Status.CLEAR) {
                    download()
                } else {
                    val warning = when {
                        status == XingDunUpdateGuard.Status.UNKNOWN -> R.string.xingdun_update_unknown
                        mandatory -> R.string.xingdun_update_required_wait
                        else -> R.string.xingdun_update_wait
                    }
                    setMessage(context.getString(warning))
                    continueButton?.visibility = View.VISIBLE
                    continueButton?.setOnClickListener {
                        if (IMSendQueue.current === queue) download()
                        else continueButton.visibility = View.GONE
                    }
                }
            }
        }
    }
}
