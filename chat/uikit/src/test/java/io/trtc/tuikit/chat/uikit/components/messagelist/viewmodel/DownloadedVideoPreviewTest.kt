package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel

import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageLoadDirection
import io.trtc.tuikit.atomicxcore.api.message.MessageType
import io.trtc.tuikit.atomicxcore.api.message.VideoMessagePayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadedVideoPreviewTest {
    private fun video(id: String, path: String? = null) = MessageInfo(
        msgID = id, messageType = MessageType.VIDEO, messagePayload = VideoMessagePayload(videoPath = path)
    )

    private class Source(val original: MessageInfo) : MessageMediaPreviewMessageSource {
        lateinit var finish: (List<MessageInfo>) -> Unit
        override fun currentMediaMessages() = listOf(original)
        override fun loadInitialMediaMessages(anchorMessage: MessageInfo, completion: (List<MessageInfo>) -> Unit) {
            finish = completion
        }
        override fun loadMoreMediaMessages(direction: MessageLoadDirection, completion: (List<MessageInfo>) -> Unit) {
            error("Unexpected pagination")
        }
    }

    private fun controller(source: Source) = MessageMediaPreviewController(
        CoroutineScope(Dispatchers.Unconfined), source,
        downloadResource = { _, _, completion -> completion.onSuccess() },
        canPlayDirectlyByPath = { it.startsWith("/cache/") }
    )

    @Test fun firstDownloadUsesFreshPathForTheRequestedMessage() {
        val source = Source(video("requested"))
        val results = mutableListOf<Any?>()
        controller(source).handleImageViewerDownloadVideo(null, "requested") { results.add(it) }
        source.finish(listOf(video("other", "/cache/other"), video("requested", "/cache/new")))
        assertEquals(listOf("/cache/new"), results)
    }

    @Test fun closedPreviewRejectsAnOutstandingDownload() {
        val source = Source(video("requested"))
        val viewer = controller(source)
        var result: Any? = "no callback"
        viewer.handleImageViewerDownloadVideo(null, "requested") { result = it }
        viewer.clear()
        source.finish(listOf(video("requested", "/cache/new")))
        assertNull(result)
    }
}
