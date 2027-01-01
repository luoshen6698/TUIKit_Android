package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel
import io.trtc.tuikit.chat.uikit.components.config.ChatFeedback
import io.trtc.tuikit.chat.uikit.components.common.MediaTiming
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tencent.cloud.tuikit.engine.common.ContextProvider
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.atomicx.albumpicker.AlbumMedia
import io.trtc.tuikit.atomicx.albumpicker.AlbumMediaType
import io.trtc.tuikit.atomicx.albumpicker.AlbumPickerConfig
import io.trtc.tuikit.atomicx.albumpicker.AlbumPickerMediaFilter
import io.trtc.tuikit.atomicx.albumpicker.AlbumPickerStyle
import io.trtc.tuikit.atomicx.albumpicker.AlbumPickerTheme
import io.trtc.tuikit.chat.uikit.components.messageinput.utils.MessageInputAlbumPickerActivity
import io.trtc.tuikit.chat.uikit.components.ai.AiMediaProcessManager
import io.trtc.tuikit.chat.uikit.components.ai.tts.TtsPlaybackHelper
import io.trtc.tuikit.chat.uikit.components.ai.tts.TtsTextSanitizer
import io.trtc.tuikit.chat.uikit.components.ai.tts.VoiceMessageConfig
import io.trtc.tuikit.chat.uikit.components.common.AtomicCallEventPublisher
import io.trtc.tuikit.chat.uikit.components.common.ConversationIDUtil
import io.trtc.tuikit.chat.uikit.components.common.MessageOfflinePushInfoFactory
import io.trtc.tuikit.chat.uikit.components.config.AppBuilderConfig
import io.trtc.tuikit.chat.uikit.components.emojipicker.EmojiSpanHelper
import io.trtc.tuikit.chat.uikit.components.filepicker.FilePicker
import io.trtc.tuikit.chat.uikit.components.filepicker.FilePickerListener
import io.trtc.tuikit.chat.uikit.components.messageinput.config.ChatMessageInputConfig
import io.trtc.tuikit.chat.uikit.components.messageinput.config.MessageInputConfigProtocol
import io.trtc.tuikit.chat.uikit.components.messageinput.data.MessageInputMenuAction
import io.trtc.tuikit.chat.uikit.components.messageinput.model.MentionInfo
import io.trtc.tuikit.chat.uikit.components.messageinput.model.MentionAllPermissionPolicy
import io.trtc.tuikit.chat.uikit.components.messageinput.ui.GroupMemberPickerDialog
import io.trtc.tuikit.chat.uikit.components.messageinput.utils.VideoFrameExtractor
import io.trtc.tuikit.chat.uikit.components.messageinput.utils.VideoSendNormalizer
import io.trtc.tuikit.chat.uikit.components.videorecorder.RecordMode
import io.trtc.tuikit.chat.uikit.components.videorecorder.VideoRecordListener
import io.trtc.tuikit.chat.uikit.components.videorecorder.VideoRecorder
import io.trtc.tuikit.chat.uikit.components.videorecorder.VideoRecorderConfig
import io.trtc.tuikit.atomicx.widget.basicwidget.toast.AtomicToast
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationInfo
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationListStore
import io.trtc.tuikit.atomicxcore.api.conversation.GetConversationInfoCompletionHandler
import io.trtc.tuikit.atomicxcore.api.group.GroupMember
import io.trtc.tuikit.atomicxcore.api.group.GroupMemberFilterRole
import io.trtc.tuikit.atomicxcore.api.group.GroupMemberStore
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.atomicxcore.api.message.MessageInputStore
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.OfflinePushInfo
import io.trtc.tuikit.atomicxcore.api.message.SendMessageOption
import io.trtc.tuikit.atomicxcore.api.message.SendMessagePayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.roundToInt

const val FILE_MAX_SIZE = 100 * 1024 * 1024
const val VIDEO_MAX_SIZE = 100 * 1024 * 1024
const val IMAGE_MAX_SIZE = 28 * 1024 * 1024
const val GIF_IMAGE_MAX_SIZE = 10 * 1024 * 1024
const val AUDIO_MAX_RECORD_TIME = 60 * 1000
const val AUDIO_MIN_RECORD_TIME = 2 * 1000

class MessageInputViewModel(
    private val messageInputStore: MessageInputStore,
    val conversationID: String,
    private val messageInputConfig: MessageInputConfigProtocol = ChatMessageInputConfig(),
    val conversationListStore: ConversationListStore = ConversationListStore.create()
) : ViewModel() {

    private val sendQueue = IMSendQueue.current
    internal val queuedTexts get() = sendQueue?.texts?.queued
    private var savingText: SavedText? = null
    private var currentConversationTitle: String? = null
    private val attachmentFileResolver = MessageInputAttachmentFileResolver()
    private val audioTranscriber = AudioTranscriber()
    private val recordTranslationTtsHelper = TtsPlaybackHelper()

    private val conversationState = conversationListStore.state

    private val _conversationInfo = MutableStateFlow<ConversationInfo?>(null)
    val conversationInfo: StateFlow<ConversationInfo?> = _conversationInfo.asStateFlow()

    val canMentionAll: Boolean
        get() = messageInputConfig.canMentionAll

    init {
        sendQueue?.checkConnection()
        conversationListStore.getConversationInfo(conversationID, object : GetConversationInfoCompletionHandler {
            override fun onSuccess(conversationInfo: ConversationInfo) {
                _conversationInfo.value = conversationInfo
            }
            override fun onFailure(code: Int, desc: String) {}
        })
        viewModelScope.launch {
            conversationState.conversationList.collectLatest { list ->
                list.firstOrNull { it.conversationID == conversationID }?.let { info ->
                    _conversationInfo.value = info
                }
            }
        }
        viewModelScope.launch {
            conversationInfo.collectLatest { info ->
                currentConversationTitle = info?.title
            }
        }
    }

    fun getActions(
        context: Context,
        config: MessageInputConfigProtocol = messageInputConfig,
    ): List<MessageInputMenuAction> {
        return MessageInputMenuActionFactory(
            config = config,
            callbacks = MessageInputMenuActionCallbacks(
                onPickMedia = { pickMediaAndSend(context) },
                onCaptureImage = { captureImageAndSend(context) },
                onRecordVideo = { recordVideoAndSend(context) },
                onPickFile = { pickFileAndSend(context) },
                onStartAudioCall = { startAudioCall(context) },
                onStartVideoCall = { startVideoCall(context) }
            )
        ).create(context, conversationID)
    }

    fun pickMediaAndSend(context: Context) {
        val config = AlbumPickerConfig(
            mediaFilter = AlbumPickerMediaFilter.ALL,
            maxSelectionCount = ALBUM_PICKER_MAX_SELECTION,
            style = AlbumPickerStyle.LIKE_WECHAT,
        )
        MessageInputAlbumPickerActivity.start(
            context = context,
            config = config,
            theme = AlbumPickerTheme(),
            listener = AlbumPickerMediaSendCoordinator(
                onProcessingStarted = { media ->
                    AlbumPickerProcessingMessageStore.upsert(conversationID, media, progress = 0)
                },
                onProcessingProgress = { media, progress ->
                    AlbumPickerProcessingMessageStore.upsert(conversationID, media, progress)
                },
                onProcessingFinished = { media ->
                    AlbumPickerProcessingMessageStore.remove(conversationID, media.id)
                },
                onSendProcessedMedia = { media, path ->
                    enqueueMedia { sendAlbumPickerMedia(context, media, path) }
                },
                onSendOriginalMedia = { media ->
                    Log.w(TAG, "AlbumPicker media processing error: id=${media.id}")
                    sendOriginalAlbumPickerMedia(context, media)
                },
                onSendText = { text ->
                    enqueueMedia { withContext(Dispatchers.Main.immediate) { sendTextMessage(context, text, emptyList()) } }
                },
                shouldProcessMedia = { media ->
                    isAlbumPickerMediaWithinSizeLimit(context, media)
                },
                onMediaRejected = {
                    showFileTooLarge(context)
                }
            )
        )
    }

    // Serialize local preparation through SDK submission, not through network completion.
    private var mediaTail: kotlinx.coroutines.Job? = null

    @Synchronized
    private fun enqueueMedia(block: suspend () -> Unit) {
        val previous = mediaTail
        mediaTail = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            block()
        }.also { sendQueue?.trackPreparation(it) }
    }

    private suspend fun sendAlbumPickerMedia(context: Context, media: AlbumMedia, path: String) {
        if (media.mediaType == AlbumMediaType.VIDEO) {
            prepareVideoMessage(context, path)
        } else {
            prepareImageMessage(context, path)
        }
    }

    private fun sendOriginalAlbumPickerMedia(context: Context, media: AlbumMedia) {
        enqueueMedia {
            val mediaPath = media.mediaPath?.takeIf { it.isNotBlank() }
            if (mediaPath != null) {
                if (!isAlbumPickerPathWithinSizeLimit(context, media, mediaPath)) {
                    showFileTooLarge(context)
                    return@enqueueMedia
                }
                sendAlbumPickerMedia(context, media, mediaPath)
                return@enqueueMedia
            }

            val uri = media.uri
            if (uri == null) {
                showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
                return@enqueueMedia
            }
            val resolvedFile = attachmentFileResolver.resolveFileForSend(
                context = context,
                uri = uri,
                maxFileSizeBytes = getAlbumPickerMediaMaxSizeBytes(context, media)
            )
            when (resolvedFile) {
                is MessageInputAttachmentFileResolver.ResolvedFile.Success -> {
                    sendAlbumPickerMedia(context, media, resolvedFile.filePath)
                }
                MessageInputAttachmentFileResolver.ResolvedFile.FileTooLarge -> {
                    showFileTooLarge(context)
                }
                MessageInputAttachmentFileResolver.ResolvedFile.Failure -> {
                    showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
                }
            }
        }
    }

    private fun isAlbumPickerMediaWithinSizeLimit(context: Context, media: AlbumMedia): Boolean {
        val fileSize = media.mediaPath
            ?.takeIf { it.isNotBlank() && File(it).exists() }
            ?.let { attachmentFileResolver.getFileSize(it) }
            ?: media.uri?.let { attachmentFileResolver.getDeclaredFileSize(context, it) }
        if (fileSize == null) {
            return true
        }
        return !AlbumPickerMediaSizeGuard.isTooLarge(
            fileSize = fileSize,
            mediaType = media.mediaType,
            mimeType = getAlbumPickerMediaMimeType(context, media),
            fileName = getAlbumPickerMediaFileName(context, media)
        )
    }

    private fun isAlbumPickerPathWithinSizeLimit(
        context: Context,
        media: AlbumMedia,
        path: String
    ): Boolean {
        return !AlbumPickerMediaSizeGuard.isTooLarge(
            fileSize = attachmentFileResolver.getFileSize(path),
            mediaType = media.mediaType,
            mimeType = getAlbumPickerMediaMimeType(context, media),
            fileName = attachmentFileResolver.getFileName(path) ?: getAlbumPickerMediaFileName(context, media)
        )
    }

    private fun getAlbumPickerMediaMaxSizeBytes(context: Context, media: AlbumMedia): Long {
        return AlbumPickerMediaSizeGuard.maxSizeBytes(
            mediaType = media.mediaType,
            mimeType = getAlbumPickerMediaMimeType(context, media),
            fileName = getAlbumPickerMediaFileName(context, media)
        )
    }

    private fun getAlbumPickerMediaMimeType(context: Context, media: AlbumMedia): String? {
        val uriMimeType = media.uri?.let { uri ->
            runCatching { context.contentResolver.getType(uri) }.getOrNull()
        }
        if (!uriMimeType.isNullOrBlank()) {
            return uriMimeType
        }
        val fileName = getAlbumPickerMediaFileName(context, media).orEmpty()
        val extension = attachmentFileResolver.getFileExtensionFromUrl(fileName)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
    }

    private fun getAlbumPickerMediaFileName(context: Context, media: AlbumMedia): String? {
        return media.mediaPath
            ?.let { attachmentFileResolver.getFileName(it) }
            ?: media.uri?.let { attachmentFileResolver.getFileName(context, it) }
    }

    fun captureImageAndSend(context: Context) {
        VideoRecorder.startRecord(
            VideoRecorderConfig(recordMode = RecordMode.PHOTO_ONLY),
            object : VideoRecordListener {
                override fun onPhotoCaptured(filePath: String?) {
                    if (!filePath.isNullOrEmpty()) {
                        sendImageMessage(context, filePath)
                    }
                }
            }
        )
    }

    fun recordVideoAndSend(context: Context) {
        VideoRecorder.startRecord(
            VideoRecorderConfig(recordMode = RecordMode.VIDEO_ONLY),
            object : VideoRecordListener {
                override fun onPhotoCaptured(filePath: String?) {
                    if (!filePath.isNullOrEmpty()) {
                        sendImageMessage(context, filePath)
                    }
                }

                override fun onVideoCaptured(filePath: String?, durationMs: Int, thumbnailPath: String?) {
                    if (!filePath.isNullOrEmpty()) {
                        sendVideoMessage(context, filePath)
                    }
                }
            }
        )
    }

    private fun submitMessage(payload: SendMessagePayload, option: SendMessageOption, callback: CompletionHandler,
                              directText: Boolean = false, saved: (() -> Unit)? = null): Boolean {
        fun timed(handler: CompletionHandler): CompletionHandler = when (payload) {
            is SendMessagePayload.ImageSendMessagePayload -> MediaTiming.completion("image", handler)
            is SendMessagePayload.VideoSendMessagePayload -> MediaTiming.completion("video", handler)
            is SendMessagePayload.AudioSendMessagePayload -> MediaTiming.completion("audio", handler)
            else -> handler
        }
        val queue = sendQueue
        if (queue == null) {
            if (IMSendQueue.current != null || conversationID.startsWith("c2c_")) {
                callback.onFailure(-1, "Session changed")
                return false
            }
            messageInputStore.sendMessage(payload, option, timed(callback))
            return true
        }
        val completion = object : CompletionHandler by callback {
            override fun onFailure(code: Int, desc: String) {
                val context = ContextProvider.getApplicationContext()
                if (context == null || IMSendQueue.rejectionHint(conversationID, code) == null) {
                    callback.onFailure(code, desc)
                    return
                }
                viewModelScope.launch {
                    val hint = queue.failureHint(conversationID, code) ?: return@launch
                    if (queue === IMSendQueue.current) showErrorOnMain(context, context.getString(hint))
                }
            }
        }
        val delivery = queue.texts
        if (delivery != null && directText && payload is SendMessagePayload.TextSendMessagePayload) {
            if (savingText?.text == payload.text) return false
            val item = SavedText(conversationID, payload.text, option)
            savingText = item
            return delivery.enqueue(item, completion, { saved?.invoke() }, savingFinished = {
                if (savingText === item) savingText = null
            }) {
                messageInputStore.sendMessage(payload, option, timed(it))
            }
        }
        return queue.submit(conversationID, completion, directText && payload is SendMessagePayload.TextSendMessagePayload,
            failureOnlyShowsNotice = true) {
            messageInputStore.sendMessage(payload, option, timed(it))
        }
    }

    fun sendTextMessage(
        context: Context?,
        text: String,
        mentionList: List<MentionInfo>,
        quotedMessage: MessageInfo? = null,
        directText: Boolean = false,
        onSuccess: (() -> Unit)? = null,
        onSubmitted: (() -> Unit)? = null,
    ): Boolean {
        var submitted = false
        val synchronous = withAuthorizedQuote(context, quotedMessage) { quote ->
            val durable = directText && quotedMessage == null && mentionList.isEmpty() && sendQueue?.texts != null
            submitted = performTextSend(context, text, mentionList, quote, directText, onSuccess, onSubmitted)
            if (submitted && !durable) onSubmitted?.invoke()
        }
        return synchronous && submitted
    }

    private fun performTextSend(context: Context?, text: String, mentionList: List<MentionInfo>,
                                quotedMessage: MessageInfo?, directText: Boolean, onSuccess: (() -> Unit)?, saved: (() -> Unit)?): Boolean {
        if (!MentionAllPermissionPolicy.canSend(messageInputConfig.canMentionAll, mentionList)) {
            context?.let { showMentionAllNotAllowed(it) }
            return false
        }
        val outgoingText = messageInputConfig.transformOutgoingText(text)
        val payload = SendMessagePayload.TextSendMessagePayload(outgoingText)
        val option = createSendMessageOption(
            context = context,
            payload = payload,
            atUserList = mentionList.map { it.userID }.takeIf { it.isNotEmpty() },
            quotedMessage = quotedMessage
        )
        return submitMessage(payload, option, object : CompletionHandler {
            override fun onSuccess() {
                onSuccess?.invoke()
            }

            override fun onFailure(code: Int, desc: String) {
                context?.let { showSendError(it, code, desc) }
            }
        }, directText = directText && quotedMessage == null && mentionList.isEmpty(), saved = saved)
    }

    fun sendFaceMessage(
        context: Context?,
        faceIndex: Int,
        faceData: String,
        quotedMessage: MessageInfo? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        withAuthorizedQuote(context, quotedMessage) { quote -> performFaceSend(context, faceIndex, faceData, quote, onSuccess) }
    }

    private fun performFaceSend(context: Context?, faceIndex: Int, faceData: String, quotedMessage: MessageInfo?, onSuccess: (() -> Unit)?) {
        if (faceData.isEmpty()) {
            return
        }
        val payload = SendMessagePayload.FaceSendMessagePayload(index = faceIndex, data = faceData)
        val option = createSendMessageOption(
            context = context,
            payload = payload,
            quotedMessage = quotedMessage
        )
        submitMessage(payload, option, object : CompletionHandler {
            override fun onSuccess() {
                onSuccess?.invoke()
            }

            override fun onFailure(code: Int, desc: String) {
                context?.let { showSendError(it, code, desc) }
            }
        })
    }

    fun sendImageMessage(context: Context, filePath: String) {
        enqueueMedia { prepareImageMessage(context, filePath) }
    }

    private suspend fun prepareImageMessage(context: Context, filePath: String) {
        if (!MessageInputSendGuards.isReadableFilePath(filePath)) {
            showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
            return
        }
        val imageStart = System.nanoTime()
        val prepared = OutgoingImagePreparer.prepare(File(filePath), File(context.cacheDir, DOCUMENTS_DIR))
        MediaTiming.record("image-prepare", imageStart)
        if (prepared == null) {
            showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
            return
        }
        val path = prepared.file.absolutePath
        val fileSize = attachmentFileResolver.getFileSize(path)
        val fileName = attachmentFileResolver.getFileName(path) ?: ""
        val fileExtension = attachmentFileResolver.getFileExtensionFromUrl(fileName)
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(fileExtension)
        if (TextUtils.equals(mimeType, "image/gif")) {
            if (fileSize > GIF_IMAGE_MAX_SIZE) {
                showFileTooLarge(context)
                return
            }
        } else if (fileSize > IMAGE_MAX_SIZE) {
            showFileTooLarge(context)
            return
        }
        val payload = SendMessagePayload.ImageSendMessagePayload(
            imagePath = path,
            imageWidth = prepared.width,
            imageHeight = prepared.height
        )
        val option = createSendMessageOption(context, payload)
        withContext(Dispatchers.Main.immediate) {
            submitMessage(payload, option, object : CompletionHandler {
                override fun onSuccess() {}

                override fun onFailure(code: Int, desc: String) {
                    showSendError(context, code, desc)
                }
            })
        }
    }

    fun sendVideoMessage(context: Context, filePath: String) {
        enqueueMedia { prepareVideoMessage(context, filePath) }
    }

    private suspend fun prepareVideoMessage(context: Context, filePath: String) {
        if (!MessageInputSendGuards.isReadableFilePath(filePath)) {
            showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
            return
        }
        val fileSize = attachmentFileResolver.getFileSize(filePath)
        if (fileSize > VIDEO_MAX_SIZE) {
            showFileTooLarge(context)
            return
        }
        val videoStart = System.nanoTime()
        val compatiblePath = try {
            VideoSendNormalizer.normalize(filePath, File(context.filesDir, "atomicx_data/video"))
        } catch (error: Exception) {
            Log.e(TAG, "Video normalization failed: ${error.javaClass.simpleName}")
            showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
            return
        }
        MediaTiming.record("video-normalize", videoStart)
        val coverStart = System.nanoTime()
        val videoFrameInfo = VideoFrameExtractor.extractVideoFrameInfo(compatiblePath)
        if (videoFrameInfo == null) {
            Log.e(TAG, "build video message, extract video frame failed.")
            showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
            return
        }
        val bitmap = videoFrameInfo.bitmap
        try {
            val bitmapWidth = bitmap.width
            val bitmapHeight = bitmap.height
            val snapshot = OutgoingJpegCache.write(File(context.filesDir, "atomicx_data/image"), "video-") {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 100, it)
            }
            if (snapshot == null) {
                Log.e(TAG, "build video message, save bitmap failed.")
                showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
                return
            }
            MediaTiming.record("video-cover", coverStart)
            val payload = SendMessagePayload.VideoSendMessagePayload(
                videoFilePath = compatiblePath,
                videoType = "mp4",
                duration = (videoFrameInfo.durationMs / 1000f).roundToInt(),
                snapshotPath = snapshot.absolutePath,
                snapshotWidth = bitmapWidth,
                snapshotHeight = bitmapHeight
            )
            val option = createSendMessageOption(context, payload)
            // Preparation stays on IO; serialize send-begin with SDK callbacks on Main.
            withContext(Dispatchers.Main.immediate) {
                submitMessage(payload, option, object : CompletionHandler {
                    override fun onSuccess() {
                        Log.i(TAG, "send video message success.")
                    }

                    override fun onFailure(code: Int, desc: String) {
                        showSendError(context, code, desc)
                    }
                })
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    fun pickFileAndSend(context: Context) {
        FilePicker.pickFiles(listener = object : FilePickerListener {
            override fun onPicked(result: List<Uri>) {
                viewModelScope.launch(Dispatchers.IO) {
                    result.forEach { uri ->
                        sendFileMessage(context, uri)
                        delay(100)
                    }
                }.also { sendQueue?.trackPreparation(it) }
            }

            override fun onCanceled() {
            }
        })
    }

    fun startAudioCall(context: Context) {
        startCall(context, AtomicCallEventPublisher.MEDIA_TYPE_AUDIO)
    }

    fun startVideoCall(context: Context) {
        startCall(context, AtomicCallEventPublisher.MEDIA_TYPE_VIDEO)
    }

    private fun startCall(context: Context, mediaType: String) {
        val targetUserId = c2cTargetUserId()
        if (targetUserId != null) {
            AtomicCallEventPublisher.publishStartCall(
                participantIds = listOf(targetUserId),
                mediaType = mediaType,
                chatGroupId = null
            )
            return
        }

        val groupId = groupTargetId() ?: return
        showGroupCallMemberPicker(context, groupId, mediaType)
    }

    private fun c2cTargetUserId(): String? = ConversationIDUtil.userIdOrNull(conversationID)

    private fun groupTargetId(): String? = ConversationIDUtil.groupIdOrNull(conversationID)

    private fun showGroupCallMemberPicker(context: Context, groupId: String, mediaType: String) {
        val groupMemberStore = GroupMemberStore.create(groupId)
        viewModelScope.launch {
            if (!fetchAllGroupMembers(groupMemberStore)) {
                showErrorOnMain(context, context.getString(R.string.chat_group_members_load))
                return@launch
            }
            val selfUserId = LoginStore.shared.loginState.loginUserInfo.value?.userID.orEmpty()
            val candidates = groupMemberStore.state.memberList.value
                .filter { it.userID.isNotEmpty() && it.userID != selfUserId }
            messageInputConfig.groupCallRecipients?.let { select ->
                val allowed = select(groupId, selfUserId)
                if (allowed.isNotEmpty() && candidates.map { it.userID }.toSet() == allowed.toSet()) {
                    AtomicCallEventPublisher.publishStartCall(participantIds = allowed, mediaType = mediaType, chatGroupId = groupId)
                }
                return@launch
            }
            if (candidates.isEmpty()) {
                showErrorOnMain(context, context.getString(R.string.chat_group_members_load))
                return@launch
            }
            GroupMemberPickerDialog(
                context = context,
                title = context.getString(
                    if (mediaType == AtomicCallEventPublisher.MEDIA_TYPE_VIDEO) {
                        R.string.message_input_video_call
                    } else {
                        R.string.message_input_audio_call
                    }
                ),
                candidates = candidates,
                maxSelection = CALL_MEMBER_LIMIT,
                onConfirm = { selected ->
                    val participantIds = selected.map(GroupMember::userID).filter { it.isNotEmpty() }
                    if (participantIds.isEmpty()) {
                        return@GroupMemberPickerDialog
                    }
                    AtomicCallEventPublisher.publishStartCall(
                        participantIds = participantIds,
                        mediaType = mediaType,
                        chatGroupId = groupId
                    )
                }
            ).show()
        }
    }

    private suspend fun fetchAllGroupMembers(groupMemberStore: GroupMemberStore): Boolean {
        if (!loadInitialGroupMembers(groupMemberStore)) return false
        while (groupMemberStore.state.hasMoreMembers.value) {
            if (!loadMoreGroupMembers(groupMemberStore)) return false
        }
        return true
    }

    private suspend fun loadInitialGroupMembers(groupMemberStore: GroupMemberStore): Boolean {
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            groupMemberStore.loadMembers(
                roleList = listOf(GroupMemberFilterRole.ALL),
                completion = object : CompletionHandler {
                    override fun onSuccess() {
                        continuation.resume(true)
                    }

                    override fun onFailure(code: Int, desc: String) {
                        continuation.resume(false)
                    }
                }
            )
        }
    }

    private suspend fun loadMoreGroupMembers(groupMemberStore: GroupMemberStore): Boolean {
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            groupMemberStore.loadMoreMembers(
                completion = object : CompletionHandler {
                    override fun onSuccess() {
                        continuation.resume(true)
                    }

                    override fun onFailure(code: Int, desc: String) {
                        continuation.resume(false)
                    }
                }
            )
        }
    }

    fun sendFileMessage(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolvedFile = attachmentFileResolver.resolveFileForSend(
                context = context,
                uri = uri,
                maxFileSizeBytes = FILE_MAX_SIZE.toLong()
            )
            val file = when (resolvedFile) {
                is MessageInputAttachmentFileResolver.ResolvedFile.Success -> resolvedFile
                MessageInputAttachmentFileResolver.ResolvedFile.FileTooLarge -> {
                    showFileTooLarge(context)
                    return@launch
                }
                MessageInputAttachmentFileResolver.ResolvedFile.Failure -> {
                    showErrorOnMain(context, context.getString(R.string.chat_media_unreadable))
                    return@launch
                }
            }
            val uploads = sendQueue?.uploads
            val fingerprint = uploads?.fingerprint(conversationID, file.filePath)
            val payload = SendMessagePayload.FileSendMessagePayload(
                filePath = file.filePath,
                fileName = file.fileName,
                fileSize = file.fileSize.toInt()
            )
            val option = createSendMessageOption(context, payload)
            withContext(Dispatchers.Main.immediate) {
                val handler = object : CompletionHandler {
                    override fun onSuccess() {}

                    override fun onFailure(code: Int, desc: String) {
                        showSendError(context, code, desc)
                    }
                }
                submitMessage(payload, option, if (fingerprint == null) handler else uploads.monitor(fingerprint, handler))
            }
        }.also { sendQueue?.trackPreparation(it) }
    }

    fun sendAudioMessage(filePath: String, duration: Int) {
        if (!MessageInputSendGuards.isReadableFilePath(filePath)) {
            ContextProvider.getApplicationContext()?.let { showErrorOnMain(it, it.getString(R.string.chat_audio_invalid)) }
            return
        }
        val payload = SendMessagePayload.AudioSendMessagePayload(
            audioFilePath = filePath,
            duration = duration
        )
        val option = createSendMessageOption(null, payload)
        submitMessage(payload, option, object : CompletionHandler {
            override fun onSuccess() {
                Log.i(TAG, "send audio message success.")
            }

            override fun onFailure(code: Int, desc: String) {
                ContextProvider.getApplicationContext()?.let { showSendError(it, code, desc) }
            }
        })
    }

    fun convertLocalAudioToText(context: Context, filePath: String, onCompleted: (String?) -> Unit) {
        if (!MessageInputSendGuards.isReadableFilePath(filePath)) {
            showConvertVoiceToTextFailed(context)
            runOnMain { onCompleted(null) }
            return
        }
        audioTranscriber.convert(
            filePath = filePath,
            onFailure = { code, desc ->
                Log.e(TAG, "convert local audio to text failed, code: $code, desc: $desc")
                showConvertVoiceToTextFailed(context)
            },
            onCompleted = { text -> runOnMain { onCompleted(text) } }
        )
    }

    // Non-message-bound translation used by the record-transcription editing
    // overlay. Always translates the immutable original transcription text so
    // switching languages never compounds translation loss. Callbacks land on
    // the main thread (AiMediaProcessManager guarantees this).
    fun translateRecordText(
        text: String,
        targetLanguage: String,
        onSuccess: (String) -> Unit,
        onFailure: () -> Unit
    ) {
        if (text.isBlank() || targetLanguage.isBlank()) {
            runOnMain { onFailure() }
            return
        }
        AiMediaProcessManager.translateSingleText(
            text = text,
            targetLanguage = targetLanguage,
            onSuccess = { translated -> onSuccess(translated) },
            onFailure = { _, _ -> onFailure() }
        )
    }

    fun startRecordTranslationSpeak(
        context: Context,
        text: String,
        onStart: () -> Unit,
        onComplete: () -> Unit,
        onError: () -> Unit
    ) {
        val sanitized = TtsTextSanitizer.sanitize(text)
        if (sanitized.isBlank()) {
            runOnMain { onError() }
            return
        }
        val voiceId = VoiceMessageConfig.getSelectedVoiceId(context)
        recordTranslationTtsHelper.speak(
            text = sanitized,
            voiceId = voiceId,
            onStart = { runOnMain { onStart() } },
            onComplete = { runOnMain { onComplete() } },
            onError = { runOnMain { onError() } }
        )
    }

    fun stopRecordTranslationSpeak() {
        recordTranslationTtsHelper.stop()
    }

    override fun onCleared() {
        super.onCleared()
        recordTranslationTtsHelper.stop()
    }

    fun setDraft(draft: String?) {
        conversationListStore.setConversationDraft(conversationID, draft?.takeIf { it.isNotEmpty() })
    }

    private fun showSendError(context: Context, code: Int, desc: String) {
        val hint = IMSendQueue.rejectionHint(conversationID, code) ?: ChatFeedback.sending(code, desc)
        showErrorOnMain(context, context.getString(hint))
    }

    private fun showSendFailed(context: Context) {
        showErrorOnMain(context, context.getString(R.string.message_input_send_failed))
    }

    private fun showMentionAllNotAllowed(context: Context) {
        showErrorOnMain(context, context.getString(R.string.message_input_mention_all_not_allowed))
    }

    private fun showFileTooLarge(context: Context) {
        showErrorOnMain(
            context,
            context.resources.getString(com.tencent.qcloud.tuicore.R.string.TUIKitErrorFileTooLarge)
        )
    }

    private fun showConvertVoiceToTextFailed(context: Context) {
        showErrorOnMain(context, context.getString(R.string.message_input_convert_to_text_failed))
    }

    private fun showErrorOnMain(context: Context, message: String) {
        runOnMain {
            AtomicToast.show(context, message, style = AtomicToast.Style.ERROR)
        }
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            Handler(Looper.getMainLooper()).post(action)
        }
    }

    private fun createSendMessageOption(
        context: Context?,
        payload: SendMessagePayload,
        atUserList: List<String>? = null,
        quotedMessage: MessageInfo? = null
    ): SendMessageOption {
        return SendMessageOption(
            atUserList = atUserList,
            quotedMessage = SearchMessageVisibility.quoteForSend(conversationID, quotedMessage),
            needReadReceipt = MessageInputReadReceiptPolicy.needReadReceipt(
                isReadReceiptEnabled = AppBuilderConfig.shouldRequestReadReceipt(conversationID),
                groupType = conversationInfo.value?.groupType
            ),
            offlinePushInfo = createOfflinePushInfo(context, payload)
        )
    }

    private var quoteSubmissionInFlight = false
    private val groupSourceSession = SearchMessageVisibility.currentSessionKey()
    internal fun isSourceSessionCurrent(): Boolean = !conversationID.startsWith("group_") ||
        (groupSourceSession != null && groupSourceSession == SearchMessageVisibility.currentSessionKey())
    private fun withAuthorizedQuote(context: Context?, quote: MessageInfo?, ready: (MessageInfo?) -> Unit): Boolean {
        if (!isSourceSessionCurrent()) {
            context?.let(::showSendFailed); return false
        }
        if (!conversationID.startsWith("group_") || quote == null) { ready(quote); return true }
        if (quoteSubmissionInFlight) return false
        val session = SearchMessageVisibility.currentSessionKey() ?: run { context?.let(::showSendFailed); return false }
        quoteSubmissionInFlight = true
        viewModelScope.launch {
            try {
                val checked = try {
                    SearchMessageVisibility.messagesForAction(conversationID, listOf(quote)).firstOrNull { it.msgID == quote.msgID }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { null }
                if (session != SearchMessageVisibility.currentSessionKey()) { context?.let(::showSendFailed); return@launch }
                val authorized = SearchMessageVisibility.quoteForSend(conversationID, checked)
                if (authorized == null) context?.let { AtomicToast.show(it, it.getString(R.string.group_deletion_quote_omitted)) }
                ready(authorized)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { context?.let(::showSendFailed) }
            finally { quoteSubmissionInFlight = false }
        }
        return false
    }

    private fun createOfflinePushInfo(context: Context?, payload: SendMessagePayload): OfflinePushInfo {
        val isGroup = ConversationIDUtil.isGroup(conversationID)
        val groupId = ConversationIDUtil.groupId(conversationID)

        val loginUserInfo = LoginStore.shared.loginState.loginUserInfo.value
        val selfUserId = loginUserInfo?.userID.orEmpty()
        val selfName = loginUserInfo?.nickname ?: selfUserId

        val senderNickName = if (isGroup) {
            currentConversationTitle?.takeIf { it.isNotBlank() } ?: groupId
        } else {
            selfName
        }

        val description = createOfflinePushDescription(context, payload)
        return MessageOfflinePushInfoFactory.create(
            title = senderNickName,
            description = description,
            isGroup = isGroup,
            senderId = if (isGroup) groupId else selfUserId,
            senderNickName = senderNickName,
            faceUrl = loginUserInfo?.avatarURL
        )
    }

    private fun createOfflinePushDescription(context: Context?, payload: SendMessagePayload): String {
        val actualContext = context ?: ContextProvider.getApplicationContext() ?: return ""
        val content = when (payload) {
            is SendMessagePayload.TextSendMessagePayload -> EmojiSpanHelper.replaceEmojiKeysWithNames(payload.text)
            is SendMessagePayload.ImageSendMessagePayload -> actualContext.getString(
                R.string.message_input_message_type_image
            )
            is SendMessagePayload.VideoSendMessagePayload -> actualContext.getString(
                R.string.message_input_message_type_video
            )
            is SendMessagePayload.FileSendMessagePayload -> actualContext.getString(
                R.string.message_input_message_type_file
            )
            is SendMessagePayload.AudioSendMessagePayload -> actualContext.getString(
                R.string.message_input_message_type_voice
            )
            is SendMessagePayload.FaceSendMessagePayload -> actualContext.getString(
                R.string.message_input_message_type_animate_emoji
            )
            is SendMessagePayload.CustomSendMessagePayload -> payload.description
            else -> ""
        } ?: ""
        return MessageOfflinePushInfoFactory.trimDescription(content)
    }

    companion object {
        private const val TAG = "MessageInputViewModel"
        private const val CALL_MEMBER_LIMIT = 9
        private const val DOCUMENTS_DIR = "documents"
        private const val CAPTURE_DIRECTORY_NAME = "message_input_capture"
        private const val CAPTURE_IMAGE_SUFFIX = ".jpg"
        private const val CAPTURE_VIDEO_SUFFIX = ".mp4"
        private const val TIME_FORMAT_PATTERN = "yyyyMMdd_HHmmss"
        private const val ALBUM_PICKER_MAX_SELECTION = 9
    }
}

class MessageInputViewModelFactory(
    private val messageInputStore: MessageInputStore,
    private val conversationID: String,
    private val messageInputConfig: MessageInputConfigProtocol = ChatMessageInputConfig(),
    private val conversationListStore: ConversationListStore = ConversationListStore.create()
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MessageInputViewModel::class.java)) {
            return MessageInputViewModel(
                messageInputStore = messageInputStore,
                conversationID = conversationID,
                messageInputConfig = messageInputConfig,
                conversationListStore = conversationListStore
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
