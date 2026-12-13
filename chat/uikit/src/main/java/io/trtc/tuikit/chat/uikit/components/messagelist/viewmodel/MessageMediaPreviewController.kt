package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel
import android.content.Context
import android.util.Log
import io.trtc.tuikit.chat.uikit.components.imageviewer.EventHandler
import io.trtc.tuikit.chat.uikit.components.imageviewer.ImageElement
import io.trtc.tuikit.chat.uikit.components.imageviewer.ImageViewer
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.ImageMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageLoadDirection
import io.trtc.tuikit.atomicxcore.api.message.MessageType
import io.trtc.tuikit.atomicxcore.api.message.VideoMessagePayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility

private data class ImageViewerMediaEntry(
    val messageId: String,
    val element: ImageElement
)

@Suppress("UNUSED_PARAMETER")
internal class MessageMediaPreviewController(
    private val scope: CoroutineScope,
    private val messageSource: MessageMediaPreviewMessageSource,
    private val downloadResource: (MessageInfo, MessageMediaFileType, CompletionHandler) -> Unit,
    private val enableBoundaryLoading: Boolean = true,
    private val reverseMessageOrderForPreview: Boolean = true,
    private val canPlayDirectlyByPath: (String) -> Boolean = {
        MessageVideoPlaybackController.canPlayDirectlyByPath(it)
    },
    private val conversationID: String? = null,
) {
    private var activeImageViewerSession: ImageViewer.Session? = null
    private val groupSourceSession = SearchMessageVisibility.currentSessionKey()
    private val deletionGate = MessageMediaDeletionGate(if (conversationID?.startsWith("group_") == true) SearchMessageVisibility::currentSessionKey else null)
    private var checkedMediaMessages = emptyList<MessageInfo>()
    private var deletionRefreshJob: Job? = null
    private val checksDeletions get() = conversationID?.let { it.startsWith("c2c_") || it.startsWith("group_") } == true
    private fun isSourceCurrent() = conversationID?.startsWith("group_") != true ||
        (groupSourceSession != null && groupSourceSession == SearchMessageVisibility.currentSessionKey())

    init {
        if (checksDeletions) scope.launch {
            SearchMessageVisibility.revision.collect {
                if (!isSourceCurrent() || deletionGate.shouldClose(::isDeleted)) clear()
            }
        }
    }

    private fun isDeleted(id: String): Boolean = !isSourceCurrent() || conversationID?.let {
        SearchMessageVisibility.isDeleted(it, id)
    } == true

    private fun authorizePage(messages: List<MessageInfo>, completion: (List<MessageInfo>) -> Unit) {
        if (!isSourceCurrent()) { completion(emptyList()); return }
        if (!checksDeletions) { completion(messages); return }
        scope.launch {
            try {
                val checked = SearchMessageVisibility.authoritativeMessages(requireNotNull(conversationID), messages)
                completion(if (isSourceCurrent()) checked else emptyList())
            }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { completion(emptyList()) }
        }
    }

    private fun currentAuthorizedMediaMessages(): List<MessageInfo> = if (!isSourceCurrent()) emptyList() else if (checksDeletions)
        checkedMediaMessages.filterNot { isDeleted(it.msgID) } else messageSource.currentMediaMessages()

    fun showImage(context: Context, messageInfo: MessageInfo) {
        clear()
        if (!isSourceCurrent()) return
        val token = deletionGate.begin(messageInfo.msgID)
        try {
            messageSource.loadInitialMediaMessages(messageInfo) { messages ->
                if (!isSourceCurrent() || !deletionGate.isCurrent(token)) return@loadInitialMediaMessages
                authorizePage(messages) { checked ->
                    if (deletionGate.isCurrent(token) && !isDeleted(messageInfo.msgID)) {
                        checkedMediaMessages = checked
                        openImageViewer(checked, messageInfo, token)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error showing media", e)
        }
    }

    private fun openImageViewer(messages: List<MessageInfo>, messageInfo: MessageInfo, token: Long) {
        try {
            val mediaEntries = buildImageViewerMediaEntries(messages)
            if (mediaEntries.isEmpty()) {
                Log.w(TAG, "No media data available to show")
                return
            }
            if (checksDeletions && mediaEntries.none { it.messageId == messageInfo.msgID }) return
            val initialIndex = mediaEntries.indexOfFirst { it.messageId == messageInfo.msgID }
                .takeIf { it >= 0 } ?: 0
            var viewerSession: ImageViewer.Session? = null
            val eventHandler = createImageViewerEventHandler { viewerSession }
            viewerSession = ImageViewer.view(
                imageElements = mediaEntries.map { it.element },
                initialIndex = initialIndex,
                onEventTriggered = eventHandler
            )
            activeImageViewerSession = viewerSession
            deletionGate.bind(token, mediaEntries.map { it.messageId }.toSet())
            viewerSession?.addOnClosedListener {
                if (activeImageViewerSession === viewerSession) {
                    activeImageViewerSession = null
                    deletionGate.invalidate()
                    deletionRefreshJob?.cancel()
                }
            }
            if (checksDeletions && viewerSession != null) {
                deletionRefreshJob = scope.launch {
                    while (isActive && activeImageViewerSession === viewerSession && !viewerSession.isClosed) {
                        delay(15_000)
                        if (!isSourceCurrent()) { clear(); return@launch }
                        if (!viewerSession.isVisible) continue
                        val ids = checkedMediaMessages.map { it.msgID }.toSet()
                        val checked = try {
                            SearchMessageVisibility.authoritativeMessages(requireNotNull(conversationID), checkedMediaMessages)
                        } catch (error: CancellationException) { throw error }
                        catch (_: Exception) { continue }
                        if (!isSourceCurrent() || !deletionGate.isCurrent(token) || activeImageViewerSession !== viewerSession) return@launch
                        if (checked.map { it.msgID }.toSet() != ids || deletionGate.shouldClose(::isDeleted)) {
                            clear(); return@launch
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error showing media", e)
        }
    }

    fun clear() {
        deletionGate.invalidate()
        deletionRefreshJob?.cancel()
        deletionRefreshJob = null
        val previous = activeImageViewerSession
        activeImageViewerSession = null
        checkedMediaMessages = emptyList()
        if (checksDeletions) previous?.requestClose()
    }

    private fun createImageViewerEventHandler(sessionProvider: () -> ImageViewer.Session?): EventHandler {
        return object : EventHandler {
            override fun onEvent(eventData: Map<String, Any>, callback: (Any?) -> Unit) {
                val eventName = eventData.keys.firstOrNull()
                when (eventName) {
                    ImageViewer.EVENT_LOAD_MORE_OLDER -> {
                        if (!enableBoundaryLoading) {
                            callback(null)
                            return
                        }
                        loadMoreImageViewerMediaList(MessageLoadDirection.OLDER, callback, sessionProvider)
                    }

                    ImageViewer.EVENT_LOAD_MORE_NEWER -> {
                        if (!enableBoundaryLoading) {
                            callback(null)
                            return
                        }
                        loadMoreImageViewerMediaList(MessageLoadDirection.NEWER, callback, sessionProvider)
                    }

                    ImageViewer.EVENT_DOWNLOAD_VIDEO -> {
                        val payload = eventData[eventName] as? Map<*, *>
                        val pathParam = payload?.get("path") as? String
                        val stableIdParam = payload?.get("stableId") as? String
                        handleImageViewerDownloadVideo(pathParam, stableIdParam, callback)
                    }

                    ImageViewer.EVENT_SAVE_MEDIA -> {
                        val payload = eventData[eventName] as? Map<*, *>
                        val pathParam = payload?.get("path") as? String
                        val stableIdParam = payload?.get("stableId") as? String
                        val mediaTypeParam = payload?.get("mediaType") as? Int
                        handleImageViewerSaveMedia(pathParam, stableIdParam, mediaTypeParam, callback)
                    }

                    ImageViewer.EVENT_IMAGE_TAP -> callback(null)

                    else -> callback(null)
                }
            }
        }
    }

    internal fun handleImageViewerDownloadVideo(
        imagePath: String?,
        stableId: String?,
        callback: (Any?) -> Unit
    ) {
        if (imagePath.isNullOrBlank() && stableId.isNullOrBlank()) {
            callback(null)
            return
        }
        val target = stableId?.takeIf { it.isNotBlank() }?.let { messageId ->
            currentAuthorizedMediaMessages().firstOrNull { message ->
                message.messageType == MessageType.VIDEO && message.msgID == messageId
            }
        } ?: currentAuthorizedMediaMessages().firstOrNull { message ->
            message.messageType == MessageType.VIDEO &&
                (message.messagePayload as? VideoMessagePayload)?.videoSnapshotPath == imagePath
        }
        if (target == null) {
            callback(null)
            return
        }
        val token = deletionGate.token()
        downloadResource(
            target,
            MessageMediaFileType.VIDEO,
            object : CompletionHandler {
                override fun onSuccess() {
                    resolveDownloadedVideo(target, token, callback)
                }

                override fun onFailure(code: Int, desc: String) {
                    callback(null)
                }
            }
        )
    }

    private fun resolveDownloadedVideo(target: MessageInfo, token: Long, callback: (Any?) -> Unit) {
        val id = target.msgID
        fun authorized() = deletionGate.isCurrent(token) && !isDeleted(id)
        fun localPath(messages: List<MessageInfo>): String? {
            val video = messages.firstOrNull { it.msgID == id && it.messageType == MessageType.VIDEO }
            return (video?.messagePayload as? VideoMessagePayload)?.videoPath?.takeIf(canPlayDirectlyByPath)
        }
        if (id.isNullOrBlank() || !authorized()) {
            callback(null)
            return
        }
        val path = localPath(messageSource.currentMediaMessages())
        if (path != null) {
            callback(path)
            return
        }
        // The SDK can finish the download before it publishes the updated video payload.
        messageSource.loadInitialMediaMessages(target) { refreshed ->
            callback(if (authorized()) localPath(refreshed) else null)
        }
    }

    private fun handleImageViewerSaveMedia(
        path: String?,
        stableId: String?,
        mediaType: Int?,
        callback: (Any?) -> Unit
    ) {
        val target = findMediaMessage(path, stableId, mediaType)
        if (target == null) {
            callback(null)
            return
        }
        val fileType = when (target.messageType) {
            MessageType.IMAGE -> MessageMediaFileType.ORIGINAL_IMAGE
            MessageType.VIDEO -> MessageMediaFileType.VIDEO
            else -> {
                callback(null)
                return
            }
        }
        val token = deletionGate.token()
        downloadResource(
            target,
            fileType,
            object : CompletionHandler {
                override fun onSuccess() {
                    if (!deletionGate.isCurrent(token) || isDeleted(target.msgID)) { callback(null); return }
                    if (fileType == MessageMediaFileType.VIDEO) {
                        resolveDownloadedVideo(target, token, callback)
                    } else {
                        callback(resolveLocalSavePath(target))
                    }
                }

                override fun onFailure(code: Int, desc: String) {
                    callback(null)
                }
            }
        )
    }

    private fun findMediaMessage(path: String?, stableId: String?, mediaType: Int?): MessageInfo? {
        val messages = currentAuthorizedMediaMessages()
        val stableTarget = stableId?.takeIf { it.isNotBlank() }?.let { messageId ->
            messages.firstOrNull { message ->
                message.msgID == messageId && matchesMediaType(message, mediaType)
            }
        }
        if (stableTarget != null) {
            return stableTarget
        }
        return path?.takeIf { it.isNotBlank() }?.let { sourcePath ->
            messages.firstOrNull { message ->
                matchesMediaType(message, mediaType) && mediaPaths(message).contains(sourcePath)
            }
        }
    }

    private fun matchesMediaType(message: MessageInfo, mediaType: Int?): Boolean {
        return when (mediaType) {
            0 -> message.messageType == MessageType.IMAGE
            1 -> message.messageType == MessageType.VIDEO
            else -> message.messageType == MessageType.IMAGE || message.messageType == MessageType.VIDEO
        }
    }

    private fun mediaPaths(message: MessageInfo): List<String> {
        return when (val payload = message.messagePayload) {
            is ImageMessagePayload -> listOfNotNull(
                payload.originalImagePath,
                payload.largeImagePath,
                payload.thumbImagePath
            ).filter { it.isNotBlank() }

            is VideoMessagePayload -> listOfNotNull(
                payload.videoSnapshotPath,
                payload.videoPath
            ).filter { it.isNotBlank() }

            else -> emptyList()
        }
    }

    private fun resolveLocalSavePath(message: MessageInfo): String? {
        return when (val payload = message.messagePayload) {
            is ImageMessagePayload -> payload.originalImagePath
                ?.takeIf { it.isNotBlank() }
                ?: payload.largeImagePath?.takeIf { it.isNotBlank() }
                ?: payload.thumbImagePath?.takeIf { it.isNotBlank() }

            is VideoMessagePayload -> payload.videoPath?.takeIf { it.isNotBlank() }
            else -> null
        }
    }

    private fun loadMoreImageViewerMediaList(
        direction: MessageLoadDirection,
        callback: (Any?) -> Unit,
        sessionProvider: () -> ImageViewer.Session?
    ) {
        val targetSession = sessionProvider()
        val token = deletionGate.token()
        if (targetSession == null || targetSession.isClosed) {
            callback(null)
            return
        }
        messageSource.loadMoreMediaMessages(direction) { messages ->
            if (!isSourceCurrent() || !deletionGate.isCurrent(token) || activeImageViewerSession !== targetSession) { callback(null); return@loadMoreMediaMessages }
            authorizePage(messages) { checked ->
                if (targetSession.isClosed || activeImageViewerSession !== targetSession || !deletionGate.isCurrent(token)) {
                    callback(null)
                } else {
                    checkedMediaMessages = checked
                    val entries = buildImageViewerMediaEntries(checked)
                    deletionGate.bind(token, entries.map { it.messageId }.toSet())
                    if (checksDeletions && entries.isEmpty()) clear()
                    else targetSession.submitMediaList(entries.map { it.element })
                    callback(null)
                }
            }
        }
    }

    private fun buildImageViewerMediaEntries(messages: List<MessageInfo>): List<ImageViewerMediaEntry> {
        val mediaEntries = mutableListOf<ImageViewerMediaEntry>()
        val orderedMessages = if (reverseMessageOrderForPreview) {
            messages.asReversed()
        } else {
            messages
        }
        orderedMessages.filterNot { isDeleted(it.msgID) }.forEach { message ->
            val mediaElement = createImageViewerElement(message) ?: return@forEach
            val messageId = message.msgID ?: return@forEach
            mediaEntries.add(ImageViewerMediaEntry(messageId = messageId, element = mediaElement))
        }
        return mediaEntries
    }

    private fun createImageViewerElement(message: MessageInfo): ImageElement? {
        return when (message.messageType) {
            MessageType.IMAGE -> createImageViewerImageElement(message)
            MessageType.VIDEO -> createImageViewerVideoElement(message)
            else -> null
        }
    }

    private fun createImageViewerImageElement(message: MessageInfo): ImageElement? {
        val payload = message.messagePayload as? ImageMessagePayload
        val localOriginPath = payload?.originalImagePath?.takeIf { it.isNotBlank() }
        val originUrl = payload?.originalImageURL?.takeIf { it.isNotBlank() }
        val data = localOriginPath ?: originUrl ?: return null
        return ImageElement(
            data = data,
            type = 0,
            width = payload?.originalImageWidth ?: 0,
            height = payload?.originalImageHeight ?: 0,
            stableId = message.msgID
        )
    }

    private fun createImageViewerVideoElement(message: MessageInfo): ImageElement? {
        val payload = message.messagePayload as? VideoMessagePayload ?: return null
        val snapshotSource = payload.videoSnapshotPath?.takeIf { it.isNotBlank() }
            ?: return null
        val rawVideoPath = payload.videoPath
        val canPlay = rawVideoPath?.takeIf { it.isNotBlank() }?.let { canPlayDirectlyByPath(it) } == true
        val localVideoPath = payload.videoPath?.takeIf { path ->
            path.isNotBlank() && canPlayDirectlyByPath(path)
        }
        Log.d(DIAG_TAG, "createVideoElement msgId=${message.msgID} snapshot=${snapshotSource.isNotBlank()} " +
            "videoPath=${rawVideoPath?.takeIf { it.isNotBlank() } ?: "<empty>"} canPlay=$canPlay " +
            "videoData=${localVideoPath != null}")
        return ImageElement(
            data = snapshotSource,
            type = 1,
            width = payload.videoSnapshotWidth,
            height = payload.videoSnapshotHeight,
            videoData = localVideoPath,
            stableId = message.msgID
        )
    }

    private companion object {
        const val IMAGE_VIEWER_VIDEO_TYPE = 1
        const val TAG = "MessageListViewModel"
        const val DIAG_TAG = "ImageViewerMediaDiag"
    }
}
