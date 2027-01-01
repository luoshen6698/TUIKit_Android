package io.trtc.tuikit.chat.demo.chat

import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunIMConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** A failed reconnect can alternate between CONNECTING and OFFLINE every few seconds.
 * Debounce the interruption as a whole so those attempts never hide or restart the notice. */
internal suspend fun observeChatConnection(
    connection: StateFlow<XingDunIMConnection>,
    gracePeriod: suspend () -> Unit = { delay(1_500) },
    display: (Int?) -> Unit,
) {
    var connectedBefore = false
    connection.map { it == XingDunIMConnection.ONLINE }.distinctUntilChanged().collectLatest { online ->
        if (online) {
            connectedBefore = true
            display(null)
        } else {
            gracePeriod()
            if (!connectedBefore && connection.value == XingDunIMConnection.CONNECTING) {
                display(R.string.xingdun_im_connecting_notice)
                connection.first { it != XingDunIMConnection.CONNECTING }
            }
            if (connection.value != XingDunIMConnection.ONLINE) {
                display(R.string.xingdun_im_disconnected_notice)
            }
        }
    }
}
