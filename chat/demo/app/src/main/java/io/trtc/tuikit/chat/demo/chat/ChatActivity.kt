package io.trtc.tuikit.chat.demo.chat

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunCommunicationFeedback
import io.trtc.tuikit.chat.demo.xingdun.network.communicationError
import io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel.IMSendQueue
import android.content.Context
import android.content.Intent
import android.util.Log
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import com.tencent.imsdk.v2.V2TIMAdvancedMsgListener
import com.tencent.imsdk.v2.V2TIMImageElem
import com.tencent.imsdk.v2.V2TIMGroupTipsElem
import com.tencent.imsdk.v2.V2TIMManager
import com.tencent.imsdk.v2.V2TIMMessage
import com.tencent.imsdk.v2.V2TIMValueCallback
import com.tencent.imsdk.v2.V2TIMVideoElem
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.updatePadding
import io.trtc.tuikit.chat.uikit.components.common.EventBus
import io.trtc.tuikit.chat.uikit.components.common.observeOn
import io.trtc.tuikit.chat.uikit.components.common.expandTouchTarget
import io.trtc.tuikit.chat.uikit.components.contactlist.ui.ContactFlowLauncher
import io.trtc.tuikit.atomicx.theme.ThemeStore
import io.trtc.tuikit.atomicx.theme.tokens.ColorTokens
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo
import io.trtc.tuikit.atomicxcore.api.contact.ContactStore
import io.trtc.tuikit.atomicxcore.api.contact.GetContactInfoCompletionHandler
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationInfo
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationListStore
import io.trtc.tuikit.atomicxcore.api.conversation.GetConversationInfoCompletionHandler
import io.trtc.tuikit.atomicxcore.api.group.GroupEvent
import io.trtc.tuikit.atomicxcore.api.group.GroupStore
import io.trtc.tuikit.atomicxcore.api.message.MessageInfo
import io.trtc.tuikit.atomicxcore.api.message.MessageStatus
import io.trtc.tuikit.atomicxcore.api.message.MessageType
import io.trtc.tuikit.atomicxcore.api.message.MessageInputStore
import io.trtc.tuikit.atomicxcore.api.message.SendMessageOption
import io.trtc.tuikit.atomicxcore.api.message.SendMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.AudioMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.CustomMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.ImageMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.FileMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.TextMessagePayload
import io.trtc.tuikit.atomicxcore.api.message.VideoMessagePayload
import io.trtc.tuikit.chat.demo.common.BaseActivity
import io.trtc.tuikit.chat.demo.common.Event
import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunCustomMessagePresentation
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunCustomMessageParser
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunC2CDeletionController
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunC2CDeletionActions
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunC2CDeletionRepository
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunGroupDeletionActions
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunGroupDeletionController
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunGroupDeletionRepository
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunGroupNoticeVisibility
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunMessageDeletionVisibility
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunContactDetailActivity
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunContactForwardPickerActivity
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunFeatureActivity
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunForegroundNotificationManager
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunFavoriteMessageRequest
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunFavoriteResultPending
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunChatPolicy
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunGroupMessageRecallAuthorization
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunGroupMemberPolicy
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunMessageFavoritePolicy
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunMessageFavoriteRepository
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunApiException
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunLocalMessageMarkRepository
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunPinnedMessagePolicy
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunPinnedMessageRepository
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunEmojiCompatibility
import io.trtc.tuikit.chat.demo.xingdun.features.XingDunPinnedMessagesActivity
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupRuntime
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupDetail
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMemberPage
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunGroupMember
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunPinnedMessage
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunPinnedMessagePage
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunReadReceiptFeatureSynchronizer
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunRuntimeFeaturePolicy
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunSessionManager
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunCredentialRecoveryCoordinator
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunIMConnection
import io.trtc.tuikit.chat.uikit.components.messageinput.config.ChatMessageInputConfig
import io.trtc.tuikit.chat.uikit.components.messageinput.data.MessageInputActionIDs
import io.trtc.tuikit.chat.uikit.components.messageinput.data.MessageInputMenuAction
import io.trtc.tuikit.chat.uikit.components.messagelist.config.ChatMessageListConfig
import io.trtc.tuikit.chat.uikit.components.messagelist.model.MessageActionIDs
import io.trtc.tuikit.chat.uikit.components.messagelist.model.MessageCustomAction
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.MessageMatcher
import io.trtc.tuikit.chat.uikit.components.messagelist.utils.MessageListMessageSummaryFormatter
import io.trtc.tuikit.chat.uikit.components.messagelist.utils.senderDisplayName
import io.trtc.tuikit.chat.uikit.pages.ChatPageView
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class ChatActivity : BaseActivity() {

    private var activityScope: CoroutineScope? = null
    private var c2cDeletionController: XingDunC2CDeletionController? = null
    private var c2cDeletionActions: XingDunC2CDeletionActions? = null
    private var groupDeletionActions: XingDunGroupDeletionActions? = null
    private var groupDeletionController: XingDunGroupDeletionController? = null
    private var groupPermissionJob: Job? = null
    private var groupConnectionJob: Job? = null
    private var groupPermissionRevision = 0L
    private var permissionNetworkCallbackRegistered = false
    private var permissionNetwork: Network? = null
    private val groupPermissionNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
            runOnUiThread {
                if (permissionNetworkCallbackRegistered && network != permissionNetwork) {
                    permissionNetwork = network
                    loadGroupRuntimePermissions(coalesce = true)
                }
            }
        }

        override fun onLost(network: Network) {
            runOnUiThread { if (network == permissionNetwork) permissionNetwork = null }
        }
    }
    private var trackingGroup = false
    private fun refreshGroupState(group: String?, selfChanged: Boolean = false) {
        runOnUiThread {
            if (trackingGroup && !isDestroyed && !isFinishing && "group_$group" == conversationID) {
                groupDeletionController?.invalidateMenu()
                XingDunGroupRuntime.invalidate()
                if (selfChanged) {
                    chatPageView.setComposerRestriction(getString(R.string.xingdun_group_sending_permission_loading))
                }
                loadGroupRuntimePermissions(coalesce = true, recheckSelf = selfChanged)
            }
        }
    }
    private fun refreshMemberRole(group: String?, members: List<com.tencent.imsdk.v2.V2TIMGroupMemberInfo>?) {
        if (members.orEmpty().any { it.userID == XingDunSessionManager.currentUiSession()?.timUserId }) {
            refreshGroupState(group)
        }
    }
    private val nativePermissions = object : com.tencent.imsdk.v2.V2TIMGroupListener() {
        override fun onAllGroupMembersMuted(group: String?, muted: Boolean) = refreshGroupState(group)
        override fun onGroupInfoChanged(group: String?, changes: List<com.tencent.imsdk.v2.V2TIMGroupChangeInfo>?) =
            refreshGroupState(group)
        override fun onMemberInfoChanged(group: String?, changes: List<com.tencent.imsdk.v2.V2TIMGroupMemberChangeInfo>?) {
            if (changes.orEmpty().any { it.userID == XingDunSessionManager.currentUiSession()?.timUserId }) {
                refreshGroupState(group, selfChanged = true)
            }
        }
        override fun onGrantAdministrator(group: String?, actor: com.tencent.imsdk.v2.V2TIMGroupMemberInfo?,
            members: List<com.tencent.imsdk.v2.V2TIMGroupMemberInfo>?) = refreshMemberRole(group, members)
        override fun onRevokeAdministrator(group: String?, actor: com.tencent.imsdk.v2.V2TIMGroupMemberInfo?,
            members: List<com.tencent.imsdk.v2.V2TIMGroupMemberInfo>?) = refreshMemberRole(group, members)
        override fun onMemberKicked(group: String?, actor: com.tencent.imsdk.v2.V2TIMGroupMemberInfo?,
            members: List<com.tencent.imsdk.v2.V2TIMGroupMemberInfo>?) = refreshMemberRole(group, members)
        override fun onQuitFromGroup(group: String?) = refreshGroupState(group)
    }
    private val groupPermissionListener = object : V2TIMAdvancedMsgListener() {
        override fun onRecvNewMessage(message: V2TIMMessage?) {
            message ?: return
            if (!::conversationID.isInitialized || "group_${message.groupID}" != conversationID) return
            val custom = message.customElem?.data?.toString(Charsets.UTF_8)
                ?.let { XingDunCustomMessageParser.parse(it, message.customElem?.description) }
            // Membership churn in a large group does not change other members' send rights.
            val tip = message.groupTipsElem
            val self = XingDunSessionManager.currentUiSession()?.timUserId
            val affectsRole = when (tip?.type) {
                V2TIMGroupTipsElem.V2TIM_GROUP_TIPS_TYPE_GROUP_INFO_CHANGE -> true
                V2TIMGroupTipsElem.V2TIM_GROUP_TIPS_TYPE_MEMBER_INFO_CHANGE ->
                    tip.memberChangeInfoList.orEmpty().any { it.userID == self }
                V2TIMGroupTipsElem.V2TIM_GROUP_TIPS_TYPE_PINNED_MESSAGE_ADDED,
                V2TIMGroupTipsElem.V2TIM_GROUP_TIPS_TYPE_PINNED_MESSAGE_DELETED, null -> false
                else -> tip.memberList.orEmpty().any { it.userID == self }
            }
            if (affectsRole || custom?.requiresGroupPermissionRefresh() == true) {
                refreshGroupState(message.groupID,
                    selfChanged = tip?.type == V2TIMGroupTipsElem.V2TIM_GROUP_TIPS_TYPE_MEMBER_INFO_CHANGE)
            }
        }
    }
    private val themeStore by lazy { ThemeStore.shared(this) }
    private val contactStore by lazy { ContactStore.shared }
    private val groupStore by lazy { GroupStore.shared }

    private lateinit var rootContainer: LinearLayout
    private lateinit var headerContainer: LinearLayout
    private lateinit var chatTitleIcon: ImageView
    private lateinit var tvChatTitle: TextView
    private lateinit var tvChatPresence: TextView
    private lateinit var btnBack: ImageView
    private lateinit var btnMore: ImageView
    private lateinit var headerDivider: View
    private lateinit var badgeContainer: FrameLayout
    private lateinit var tvUnreadBadge: TextView
    private lateinit var leftContainer: LinearLayout
    private lateinit var btnMultiSelectCancel: TextView
    private lateinit var chatPageView: ChatPageView
    private lateinit var connectionNotice: TextView
    private lateinit var pinnedMessageBar: LinearLayout
    private lateinit var pinnedMessageIcon: ImageView
    private lateinit var pinnedMessageSummary: TextView
    private lateinit var pinnedMessageCount: TextView
    private lateinit var pinnedMessageChevron: ImageView
    private lateinit var messageInputConfig: ChatMessageInputConfig

    private var isPeerTyping = false
    private var latestChatTitle: String = ""
    private var peerPresence = io.trtc.tuikit.chat.uikit.components.presence.UserPresence.UNKNOWN
    private var recoveryDialog: AlertDialog? = null
    private var reviewGeneration = 0L
    private var recallPolicyJob: Job? = null
    private var recallConfig: ChatMessageListConfig? = null
    private val activeOwnRecalls = mutableSetOf<String>()
    private lateinit var conversationID: String
    private var messageFavoriteEnabled = false
    private var messagePinEnabled = false
    private var canManagePinnedMessages = false
    private var groupMessageRecallAuthorization: XingDunGroupMessageRecallAuthorization? = null
    private val activeManagementRecallMessageIDs = mutableSetOf<String>()
    private var pinnedPage = XingDunPinnedMessagePage()
    private val activeFavoriteMessageIDs = mutableSetOf<String>()
    private val contactCardPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val selectedUserID = result.data
            ?.getStringExtra(XingDunContactForwardPickerActivity.EXTRA_RESULT_USER_ID)
            ?.trim()
            .orEmpty()
            .ifBlank {
                result.data
                    ?.getStringExtra(XingDunContactForwardPickerActivity.EXTRA_RESULT_CONVERSATION_ID)
                    .orEmpty()
                    .removePrefix(C2C_CONVERSATION_ID_PREFIX)
                    .trim()
            }
        if (selectedUserID.isNotEmpty()) {
            sendContactCard(
                selectedUserID,
                result.data?.getStringExtra(XingDunContactForwardPickerActivity.EXTRA_RESULT_DISPLAY_NAME),
                result.data?.getStringExtra(XingDunContactForwardPickerActivity.EXTRA_RESULT_AVATAR),
            )
        }
    }
    private val pinnedMessagesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val selection = XingDunPinnedMessagesActivity.readLocateSelection(result.data)
            ?: return@registerForActivityResult
        if (
            ::conversationID.isInitialized &&
            ::chatPageView.isInitialized &&
            selection.conversationID == conversationID
        ) {
            locatePinnedMessage(
                messageID = selection.messageID,
                messageSequence = selection.messageSequence,
                pinVersion = selection.pinVersion,
            )
        }
    }

    private val pinnedRepositoryListener: (String) -> Unit = { changedID ->
        if (::conversationID.isInitialized && changedID == conversationID) {
            runOnUiThread { loadPinnedMessages(force = true) }
        }
    }

    companion object {
        private const val EXTRA_CONVERSATION_ID = "conversationID"
        private const val EXTRA_LOCATE_MESSAGE = "locateMessage"
        private const val EXTRA_LOCATE_MESSAGE_ID = "locateMessageID"
        private const val EXTRA_LOCATE_MESSAGE_SEQUENCE = "locateMessageSequence"
        private const val EXTRA_LOCATE_PIN_VERSION = "locatePinnedMessageVersion"
        private const val C2C_CONVERSATION_ID_PREFIX = "c2c_"
        private const val GROUP_CONVERSATION_ID_PREFIX = "group_"
        private const val UNREAD_BADGE_DEBOUNCE_MS = 300L
        private const val FAVORITE_MEDIA_RESOLVE_TIMEOUT_MILLIS = 8_000L
        private const val FAVORITE_ACTION_ID = "xingdun.message.favorite"
        private const val PIN_ACTION_ID = "xingdun.message.pin"
        private const val MARK_ACTION_ID = "xingdun.message.mark"
        private const val REPORT_ACTION_ID = "xingdun.message.report"
        private const val MANAGEMENT_RECALL_ACTION_ID = "xingdun.message.managementRecall"
        private const val C2C_DELETE_ACTION_ID = "xingdun.message.c2cDelete"
        private const val GROUP_DELETE_ACTION_ID = "xingdun.message.groupDelete"
        private const val CONTACT_CARD_ACTION_ID = "xingdun.messageInput.contactCard"
        private const val REDPACKET_ACTION_ID = "xingdun.messageInput.redpacket"
        private const val MENTION_ACTION_ID = "xingdun.messageInput.mention"
        private const val CONTACT_CARD_TYPE = "contact_card"

        fun start(context: Context, conversationID: String) {
            start(context, conversationID, null)
        }

        fun start(context: Context, conversationID: String, locateMessage: MessageInfo?) {
            context.startActivity(conversationIntent(context, conversationID).apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (locateMessage != null) {
                    putExtra(EXTRA_LOCATE_MESSAGE, locateMessage)
                }
            })
        }

        internal fun conversationIntent(context: Context, conversationID: String): Intent =
            Intent(context, ChatActivity::class.java).putExtra(EXTRA_CONVERSATION_ID, conversationID)

        fun startForMessageID(
            context: Context,
            conversationID: String,
            messageID: String,
            messageSequence: Long? = null,
            pinVersion: Int = 0,
        ) {
            context.startActivity(Intent(context, ChatActivity::class.java).apply {
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_CONVERSATION_ID, conversationID)
                putExtra(EXTRA_LOCATE_MESSAGE_ID, messageID)
                messageSequence?.takeIf { it > 0L }?.let {
                    putExtra(EXTRA_LOCATE_MESSAGE_SEQUENCE, it)
                }
                putExtra(EXTRA_LOCATE_PIN_VERSION, pinVersion)
            })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) {
            return
        }
        setContentView(R.layout.demo_activity_chat)

        conversationID = intent?.getStringExtra(EXTRA_CONVERSATION_ID) ?: run {
            finish()
            return
        }
        @Suppress("DEPRECATION")
        val locateMessage = intent?.getParcelableExtra<MessageInfo>(EXTRA_LOCATE_MESSAGE)
        val locateMessageID = intent?.getStringExtra(EXTRA_LOCATE_MESSAGE_ID)
        val locateMessageSequence = intent?.getLongExtra(EXTRA_LOCATE_MESSAGE_SEQUENCE, 0L) ?: 0L
        val locatePinVersion = intent?.getIntExtra(EXTRA_LOCATE_PIN_VERSION, 0) ?: 0

        rootContainer = findViewById(R.id.demo_chatRootContainer)
        headerContainer = findViewById(R.id.demo_chatHeaderContainer)
        chatTitleIcon = findViewById(R.id.demo_chatTitleIcon)
        tvChatTitle = findViewById(R.id.demo_tvChatTitle)
        tvChatPresence = findViewById(R.id.demo_tvChatPresence)
        btnBack = findViewById(R.id.demo_btnBack)
        btnMore = findViewById(R.id.demo_btnMore)
        headerDivider = findViewById(R.id.demo_headerDivider)
        badgeContainer = findViewById(R.id.demo_badgeContainer)
        tvUnreadBadge = findViewById(R.id.demo_tvUnreadBadge)
        leftContainer = findViewById(R.id.demo_leftContainer)
        btnMultiSelectCancel = findViewById(R.id.demo_btnMultiSelectCancel)
        btnMultiSelectCancel.text = getString(R.string.demo_chat_header_cancel)
        updateChatTitle(ChatTitleResolver.resolve(conversationID = conversationID))
        val chatPageContainer = findViewById<FrameLayout>(R.id.demo_chatPageContainer)
        connectionNotice = findViewById(R.id.demo_chatConnectionNotice)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                observeChatConnection(XingDunCredentialRecoveryCoordinator.connection) { notice ->
                    if (notice != null) connectionNotice.setText(notice)
                    connectionNotice.visibility = if (notice == null) View.GONE else View.VISIBLE
                }
            }
        }
        pinnedMessageBar = findViewById(R.id.demo_pinnedMessageBar)
        pinnedMessageIcon = findViewById(R.id.demo_pinnedMessageIcon)
        pinnedMessageSummary = findViewById(R.id.demo_pinnedMessageSummary)
        pinnedMessageCount = findViewById(R.id.demo_pinnedMessageCount)
        pinnedMessageChevron = findViewById(R.id.demo_pinnedMessageChevron)
        messageFavoriteEnabled = XingDunSessionManager.currentUiSession()?.features?.messageFavorite == true
        messagePinEnabled = XingDunSessionManager.currentUiSession()?.features?.messagePin == true
        canManagePinnedMessages = conversationID.startsWith(C2C_CONVERSATION_ID_PREFIX)
        pinnedMessageBar.setOnClickListener {
            pinnedMessagesLauncher.launch(
                XingDunPinnedMessagesActivity.createSelectionIntent(this, conversationID),
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(top = systemBars.top)
            chatPageContainer.updatePadding(bottom = systemBars.bottom)
            insets
        }

        leftContainer.contentDescription = btnBack.contentDescription
        leftContainer.setOnClickListener { finish() }
        btnMore.setOnClickListener {
            handleChatSettingNavigation(
                userID = getUserID(conversationID),
                groupID = getGroupID(conversationID)
            )
        }
        btnMore.expandTouchTarget()

        val isC2CConversation = conversationID.startsWith(C2C_CONVERSATION_ID_PREFIX)
        val isGroupConversation = conversationID.startsWith(GROUP_CONVERSATION_ID_PREFIX)
        chatTitleIcon.visibility = if (isGroupConversation) View.VISIBLE else View.GONE
        val session = XingDunSessionManager.currentSession()
        val pilotPeers = session?.let {
            XingDunRuntimeFeaturePolicy.pilotPeers(io.trtc.tuikit.chat.app.BuildConfig.XINGDUN_GROUP_CALL_PILOT,
                it.companyCode, it.sdkAppId, it.timUserId, getGroupID(conversationID))
        }
        val featureAvailability = XingDunRuntimeFeaturePolicy.chatAvailability(
            features = XingDunSessionManager.currentUiSession()?.features,
            isDirectConversation = isC2CConversation,
            isGroupConversation = isGroupConversation,
        )
        val messageListConfig = ChatMessageListConfig(
            isSupportReaction = false,
            isSupportConvertToText = false,
            isSupportTranslate = false,
            isSupportListenFromHere = false,
            isGroupCallEnabled = featureAvailability.groupCall,
        )
        XingDunCustomMessagePresentation.configure(messageListConfig)
        if (isGroupConversation && locateMessage == null && locateMessageID.isNullOrBlank()) {
            messageListConfig.groupHistoryReady = XingDunGroupDeletionRepository
                .displayFilter(applicationContext).groupHistoryCheck(conversationID)
        }
        if (isC2CConversation && locateMessage == null && locateMessageID.isNullOrBlank()) {
            messageListConfig.isHiddenDirectHistory = XingDunGroupDeletionRepository
                .displayFilter(applicationContext).directHistoryCheck(conversationID)
        }
        if (isC2CConversation) messageListConfig.addMessageExclusion(MessageMatcher { message ->
            !io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility.hasDisplayProvider &&
                message.msgID in XingDunC2CDeletionRepository.deletedIDs(this, conversationID)
        })
        if (isGroupConversation) messageListConfig.addMessageExclusion(MessageMatcher { message ->
            !io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility.hasDisplayProvider &&
                !XingDunGroupDeletionRepository.canDisplay(conversationID, message)
        })
        messageListConfig.recallClockSeconds = XingDunGroupRuntime::serverSeconds
        recallConfig = messageListConfig
        configureBusinessMessageActions(messageListConfig)
        messageInputConfig = ChatMessageInputConfig(
            isShowAudioCall = featureAvailability.audioCall || (pilotPeers != null && session?.features?.audioCall == true),
            isShowVideoCall = featureAvailability.videoCall || (pilotPeers != null && session?.features?.videoCall == true),
            canMentionAll = !isGroupConversation,
        )
        if (pilotPeers != null) {
            messageInputConfig.groupCallRecipients = { group, self ->
                val live = XingDunSessionManager.currentSession()
                if (live == null || live.timUserId != self || live.timUserId != session?.timUserId) emptyList()
                else XingDunRuntimeFeaturePolicy.pilotPeers(io.trtc.tuikit.chat.app.BuildConfig.XINGDUN_GROUP_CALL_PILOT,
                    live.companyCode, live.sdkAppId, self, group).orEmpty()
            }
        }
        messageInputConfig.transformOutgoingText(XingDunEmojiCompatibility::transformOutgoingText)
        configureMessageInputActions(messageInputConfig, isC2CConversation, featureAvailability.redpacket)

        chatPageView = ChatPageView(this)
        chatPageContainer.addView(chatPageView)
        chatPageView.setup(
            conversationID = conversationID,
            messageListConfig = messageListConfig,
            messageInputConfig = messageInputConfig,
            locateMessage = locateMessage,
            onUserClick = { userID ->
                openContactDetailFromMessage(userID)
            },
            onMultiSelectStateChanged = { isMultiSelect ->
                updateHeaderForMultiSelect(isMultiSelect)
            },
            onTypingStatusChanged = { isTyping ->
                isPeerTyping = isTyping
                renderPresenceTitle()
            }
        )
        if (isGroupConversation) {
            chatPageView.setComposerRestriction(getString(R.string.xingdun_group_sending_permission_loading))
        }
        if (!locateMessageID.isNullOrBlank()) {
            locatePinnedMessage(
                messageID = locateMessageID,
                messageSequence = locateMessageSequence.takeIf { it > 0L },
                pinVersion = locatePinVersion,
            )
        }
        btnMultiSelectCancel.setOnClickListener {
            chatPageView.exitMultiSelectMode()
        }
        applyColors(themeStore.themeState.value.currentTheme.tokens.color)

        activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        if (isC2CConversation) {
            c2cDeletionActions = XingDunC2CDeletionActions(this, requireNotNull(activityScope), conversationID)
            c2cDeletionController = XingDunC2CDeletionController(
                this, conversationID, requireNotNull(activityScope), requireNotNull(chatPageView.messageStore()).state.messageList,
            )
        }
        if (isGroupConversation) {
            val retryStatus = TextView(this).apply {
                setText(R.string.xingdun_group_delete_check_retry)
                gravity = Gravity.CENTER
                val density = resources.displayMetrics.density
                setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
                setBackgroundColor(themeStore.themeState.value.currentTheme.tokens.color.bgColorInput)
                setTextColor(themeStore.themeState.value.currentTheme.tokens.color.textColorLink)
                visibility = View.GONE
                setOnClickListener { groupDeletionController?.retry() }
            }
            chatPageContainer.addView(retryStatus, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP,
            ))
            groupDeletionActions = XingDunGroupDeletionActions(this, requireNotNull(activityScope), conversationID)
            groupDeletionController = XingDunGroupDeletionController(
                this, conversationID, requireNotNull(activityScope), requireNotNull(chatPageView.messageStore()),
                requireNotNull(groupDeletionActions),
                refreshPins = { loadPinnedMessages() },
            ) { failed -> retryStatus.visibility = if (failed) View.VISIBLE else View.GONE }
        }
        V2TIMManager.getMessageManager().addAdvancedMsgListener(groupPermissionListener)

        if (messageFavoriteEnabled) {
            activityScope?.launch { runCatching { withContext(Dispatchers.IO) { XingDunMessageFavoriteRepository.loadRecent() } } }
        }

        if (messagePinEnabled) {
            XingDunPinnedMessageRepository.addListener(pinnedRepositoryListener)
            if (groupDeletionController == null) loadPinnedMessages()
        }

        activityScope?.launch {
            themeStore.themeState.collectLatest { state ->
                applyColors(state.currentTheme.tokens.color)
            }
        }

        activityScope?.let { scope ->
            EventBus.observeOn<Event.ContactDeleted>(scope) { event ->
                if ("c2c_${event.contactID}" == conversationID) {
                    finish()
                }
            }
            EventBus.observeOn<Event.GroupDeleted>(scope) { event ->
                if ("group_${event.groupID}" == conversationID) {
                    finish()
                }
            }
            scope.launch {
                groupStore.groupEventFlow.collectLatest { event ->
                    when (event) {
                        is GroupEvent.OnKickedFromGroup -> {
                            if ("group_${event.groupID}" == conversationID) {
                                finish()
                            }
                        }
                        is GroupEvent.OnGroupDismissed -> {
                            if ("group_${event.groupID}" == conversationID) {
                                finish()
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        val conversationListStore = ConversationListStore.create()
        conversationListStore.getConversationInfo(conversationID, object : GetConversationInfoCompletionHandler {
            override fun onSuccess(conversationInfo: ConversationInfo) {
                updateChatTitle(
                    ChatTitleResolver.resolve(
                        conversationTitle = conversationInfo.title,
                        conversationID = conversationID
                    )
                )
            }

            override fun onFailure(code: Int, desc: String) {}
        })

        val currentConversationFlow = conversationListStore.state.conversationList
            .map { list -> list.firstOrNull { it.conversationID == conversationID } }
            .stateIn(activityScope!!, SharingStarted.WhileSubscribed(5000), null)

        activityScope?.launch {
            currentConversationFlow.collect { info ->
                if (info != null) {
                    updateChatTitle(
                        ChatTitleResolver.resolve(
                            conversationTitle = info.title,
                            conversationID = conversationID
                        )
                    )
                }
            }
        }

        activityScope?.launch {
            observeTotalUnreadCount(conversationListStore)
        }
    }

    private fun configureBusinessMessageActions(config: ChatMessageListConfig) {
        val auth = XingDunSessionManager.currentAuthenticationGeneration()
        config.customizeActions {
            replace(MessageActionIDs.RECALL) { sdk ->
                sdk.copy(action = { message ->
                    if (auth != null && auth == XingDunSessionManager.currentAuthenticationGeneration() &&
                        message.isSentBySelf && message.status == MessageStatus.SEND_SUCCESS) {
                        when (XingDunChatPolicy.route(message.timestamp, XingDunGroupRuntime.serverSeconds(), config.recallWindowSeconds)) {
                            XingDunChatPolicy.Recall.SDK -> sdk.action(message)
                            XingDunChatPolicy.Recall.SERVER -> recallOwnMessage(message)
                            XingDunChatPolicy.Recall.EXPIRED ->
                                Toast.makeText(this@ChatActivity, io.trtc.tuikit.chat.uikit.R.string.chat_recall_expired, Toast.LENGTH_LONG).show()
                        }
                    } else showRecallFailure()
                })
            }
            if (editorContext.conversationID.startsWith("c2c_")) {
                replace(MessageActionIDs.DELETE) { it.copy(title = getString(R.string.xingdun_c2c_delete_for_me)) }
            }
            if (editorContext.conversationID.startsWith("group_")) {
                replace(MessageActionIDs.DELETE) { it.copy(title = getString(R.string.xingdun_group_delete_for_me)) }
            }
            val message = editorContext.message
            val messageID = message.msgID.takeIf(String::isNotBlank) ?: return@customizeActions
            if (XingDunCustomMessageParser.parse(message)?.isControl == true) return@customizeActions
            if (message.status in setOf(MessageStatus.REVOKED, MessageStatus.DELETED)) return@customizeActions

            if (c2cDeletionActions?.canOffer(message) == true) {
                val deleteAction = MessageCustomAction(
                    ID = C2C_DELETE_ACTION_ID,
                    title = getString(R.string.xingdun_c2c_delete_action),
                    iconResID = android.R.drawable.ic_menu_delete,
                    action = { c2cDeletionActions?.confirm(it) },
                    dangerous = true,
                )
                if (!insertBefore(MessageActionIDs.DELETE, deleteAction)) add(deleteAction)
            }
            if (groupDeletionActions?.canOffer(message) == true) {
                val deleteAction = MessageCustomAction(
                    ID = GROUP_DELETE_ACTION_ID,
                    title = getString(R.string.xingdun_group_delete_action),
                    iconResID = android.R.drawable.ic_menu_delete,
                    action = { groupDeletionActions?.confirm(it) },
                    dangerous = true,
                )
                if (!insertBefore(MessageActionIDs.DELETE, deleteAction)) add(deleteAction)
            }

            if (messageFavoriteEnabled) {
                val isFavorite = XingDunMessageFavoriteRepository.isFavorite(messageID)
                val favoriteAction = MessageCustomAction(
                    ID = FAVORITE_ACTION_ID,
                    title = getString(
                        if (isFavorite) R.string.xingdun_favorite_action_remove
                        else R.string.xingdun_favorite_action_add,
                    ),
                    iconResID = R.drawable.xingdun_ic_mine_favorite,
                    action = { handleFavoriteMessageAction(it) },
                )
                if (!insertBefore(MessageActionIDs.DELETE, favoriteAction)) add(favoriteAction)
            }

            if (messagePinEnabled && canManagePinnedMessages) {
                val isPinned = XingDunPinnedMessageRepository.isPinned(
                    this@ChatActivity,
                    conversationID,
                    messageID,
                )
                val pinAction = MessageCustomAction(
                    ID = PIN_ACTION_ID,
                    title = getString(if (isPinned) R.string.xingdun_pinned_action_unpin else R.string.xingdun_pinned_action_pin),
                    iconResID = R.drawable.xingdun_ic_pin,
                    action = { handlePinnedMessageAction(it) },
                )
                if (!insertBefore(MessageActionIDs.DELETE, pinAction)) add(pinAction)
            }

            val isMarked = XingDunLocalMessageMarkRepository.isMarked(conversationID, messageID)
            val markAction = MessageCustomAction(
                ID = MARK_ACTION_ID,
                title = getString(if (isMarked) R.string.xingdun_mark_action_remove else R.string.xingdun_mark_action_add),
                iconResID = R.drawable.xingdun_ic_message_mark,
                action = { handleLocalMarkAction(it) },
            )
            if (!insertBefore(MessageActionIDs.DELETE, markAction)) add(markAction)

            if (shouldOfferMessageReport(message)) {
                val reportAction = MessageCustomAction(
                    ID = REPORT_ACTION_ID,
                    title = getString(R.string.xingdun_report_message_action),
                    iconResID = R.drawable.xingdun_ic_mine_report,
                    action = { reportMessage(it) },
                )
                if (!insertBefore(MessageActionIDs.DELETE, reportAction)) add(reportAction)
            }

            if (!message.isSentBySelf &&
                conversationID.startsWith(GROUP_CONVERSATION_ID_PREFIX) &&
                groupMessageRecallAuthorization?.mayRequestRecall(message.from.userID) == true) {
                val recallAction = MessageCustomAction(
                    ID = MANAGEMENT_RECALL_ACTION_ID,
                    title = getString(R.string.xingdun_group_management_recall_action),
                    iconResID = R.drawable.xingdun_ic_message_recall,
                    action = { checkManagementRecall(it) },
                    dangerous = true,
                )
                if (!insertBefore(MessageActionIDs.DELETE, recallAction)) add(recallAction)
            }
        }
    }

    private fun refreshRecallWindow() {
        val config = recallConfig ?: return
        recallPolicyJob?.cancel()
        config.recallWindowSeconds = XingDunChatPolicy.SDK_WINDOW_SECONDS
        val session = XingDunSessionManager.currentSession() ?: return
        val auth = XingDunSessionManager.currentAuthenticationGeneration() ?: return
        recallPolicyJob = activityScope?.launch {
            val response = runCatching {
                XingDunSessionManager.apiClient().get<JsonObject>(
                    session, "user/chatPolicy", emptyMap(), JsonObject::class.java,
                )
            }.getOrNull()
            if (isActive && auth == XingDunSessionManager.currentAuthenticationGeneration()) {
                config.recallWindowSeconds = XingDunChatPolicy.recallWindow(response)
            }
        }
    }

    private fun showRecallFailure() {
        Toast.makeText(this, R.string.xingdun_own_recall_failed, Toast.LENGTH_LONG).show()
    }

    private fun recallOwnMessage(message: MessageInfo) {
        val scope = activityScope ?: return
        val session = XingDunSessionManager.currentSession() ?: return
        val auth = XingDunSessionManager.currentAuthenticationGeneration() ?: return
        val id = message.msgID
        if (id.isBlank() || message.from.userID != session.timUserId || message.to !=
            (getGroupID(conversationID) ?: getUserID(conversationID))) return showRecallFailure()
        if (!activeOwnRecalls.add(id)) return
        scope.launch {
            try {
                val response = runCatching {
                    XingDunSessionManager.apiClient().post<JsonObject>(
                        session, "message/ownRecall", XingDunChatPolicy.recallBody(conversationID, id), JsonObject::class.java,
                    )
                }
                if (isActive && auth == XingDunSessionManager.currentAuthenticationGeneration()) {
                    if (XingDunChatPolicy.recalled(response.getOrNull())) {
                        Toast.makeText(this@ChatActivity, R.string.xingdun_group_management_recall_success, Toast.LENGTH_SHORT).show()
                    } else {
                        val error = response.exceptionOrNull()
                        val text = if (error != null) communicationError(error, R.string.xingdun_own_recall_failed, write = true)
                            else getString(io.trtc.tuikit.chat.uikit.R.string.chat_operation_unknown)
                        Toast.makeText(this@ChatActivity, text, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                activeOwnRecalls.remove(id)
            }
        }
    }

    private fun checkManagementRecall(message: MessageInfo) {
        val actor = groupMessageRecallAuthorization ?: return
        val sender = message.from.userID
        if (!actor.mayRequestRecall(sender)) return
        val owner = XingDunSessionManager.currentUiSession() ?: return
        val revision = groupPermissionRevision
        val group = conversationID.removePrefix(GROUP_CONVERSATION_ID_PREFIX)
        activityScope?.launch {
            val allowed = try {
                val session = checkNotNull(XingDunSessionManager.currentSession())
                check(owner == XingDunSessionManager.currentUiSession())
                val page = XingDunSessionManager.apiClient().get<XingDunGroupMemberPage>(session, "team/members",
                    mapOf("team_id" to group, "member_user_id" to sender, "pageSize" to "1"),
                    XingDunGroupMemberPage::class.java)
                val target = page.list.singleOrNull()
                target != null && target.userId == sender &&
                    actor.copy(memberRolesByUserID = mapOf(sender to target.role)).canRecallOther(sender)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { false }
            if (revision != groupPermissionRevision || owner != XingDunSessionManager.currentUiSession() ||
                group != conversationID.removePrefix(GROUP_CONVERSATION_ID_PREFIX) || isDestroyed || isFinishing) return@launch
            if (allowed) confirmManagementRecall(message)
            else Toast.makeText(this@ChatActivity, R.string.xingdun_group_management_recall_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmManagementRecall(message: MessageInfo) {
        val messageID = message.msgID.takeIf(String::isNotBlank) ?: return
        if (messageID in activeManagementRecallMessageIDs) return
        AlertDialog.Builder(this)
            .setTitle(R.string.xingdun_group_management_recall_confirm_title)
            .setMessage(R.string.xingdun_group_management_recall_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.xingdun_group_management_recall_action) { _, _ ->
                performManagementRecall(messageID)
            }
            .show()
    }

    private fun performManagementRecall(messageID: String) {
        val groupID = conversationID.removePrefix(GROUP_CONVERSATION_ID_PREFIX).trim()
        val session = XingDunSessionManager.currentSession() ?: return
        val scope = activityScope ?: return
        if (groupID.isEmpty() || !activeManagementRecallMessageIDs.add(messageID)) return
        scope.launch {
            try {
                runCatching {
                    XingDunSessionManager.apiClient().postEmpty(
                        session,
                        "message/groupRecall",
                        mapOf("group_id" to groupID, "message_server_id" to messageID),
                    )
                }.onSuccess {
                    Toast.makeText(
                        this@ChatActivity,
                        R.string.xingdun_group_management_recall_success,
                        Toast.LENGTH_SHORT,
                    ).show()
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    Toast.makeText(
                        this@ChatActivity,
                        communicationError(error, R.string.xingdun_group_management_recall_failed, write = true),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } finally {
                activeManagementRecallMessageIDs.remove(messageID)
            }
        }
    }

    private fun handleLocalMarkAction(message: MessageInfo) {
        val messageID = message.msgID.takeIf(String::isNotBlank) ?: return
        val marked = XingDunLocalMessageMarkRepository.toggle(conversationID, messageID)
        chatPageView.refreshMessagePresentation(messageID)
        Toast.makeText(
            this,
            if (marked) R.string.xingdun_message_marked else R.string.xingdun_message_unmarked,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun shouldOfferMessageReport(message: MessageInfo): Boolean {
        if (message.isSentBySelf || message.messageType == MessageType.TEXT || message.messageType == MessageType.TIPS) return false
        if (message.status in setOf(MessageStatus.REVOKED, MessageStatus.DELETED)) return false
        return XingDunCustomMessageParser.parse(message)?.type != "redpacket"
    }

    private fun reportMessage(message: MessageInfo) {
        val messageID = message.msgID.takeIf(String::isNotBlank) ?: return
        val sender = message.senderDisplayName.trim().ifBlank { message.from.userID }
        XingDunFeatureActivity.startReport(
            context = this,
            targetType = "message",
            targetID = messageID,
            displayName = getString(R.string.xingdun_report_message_target, sender),
            displayID = messageID,
        )
    }

    private fun handleFavoriteMessageAction(message: MessageInfo) {
        val messageID = message.msgID.takeIf(String::isNotBlank) ?: return
        if (!activeFavoriteMessageIDs.add(messageID)) return
        val currentlyFavorite = XingDunMessageFavoriteRepository.isFavorite(messageID)
        val favoriteContext = XingDunMessageFavoriteRepository.currentContext()
        val scope = activityScope ?: run {
            activeFavoriteMessageIDs.remove(messageID)
            return
        }
        scope.launch {
            var phase = "request"
            val result = runCatching {
                if (currentlyFavorite) {
                    XingDunMessageFavoriteRepository.unfavorite(messageID)
                } else {
                    phase = "media"
                    val request = favoriteRequestWithResolvedMedia(message)
                    phase = "request"
                    XingDunMessageFavoriteRepository.favorite(request)
                }
            }
            activeFavoriteMessageIDs.remove(messageID)
            if (result.exceptionOrNull() is CancellationException) throw result.exceptionOrNull()!!
            if (favoriteContext != XingDunMessageFavoriteRepository.currentContext() || isFinishing || isDestroyed) return@launch
            result.exceptionOrNull()?.let { error ->
                val apiError = error as? XingDunApiException
                // Never log message IDs, content, media URLs, credentials, or exception messages.
                Log.w("XingDunFavorite", "phase=$phase failure=${error.javaClass.simpleName} " +
                    "http_status=${apiError?.httpStatus ?: 0} business_code=${apiError?.businessCode ?: 0}")
            }
            Toast.makeText(
                this@ChatActivity,
                result.fold(
                    onSuccess = {
                        if (currentlyFavorite) R.string.xingdun_favorite_removed
                        else R.string.xingdun_favorite_added
                    },
                    onFailure = {
                        if (it is XingDunFavoriteResultPending) R.string.xingdun_favorite_result_pending
                        else XingDunCommunicationFeedback.notice(it, R.string.xingdun_favorite_update_failed, write = true)
                    },
                ),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun favoriteRequest(message: MessageInfo): XingDunFavoriteMessageRequest {
        val summary = MessageListMessageSummaryFormatter().format(this, message, conversationID)
        val text = when (val payload = message.messagePayload) {
            is TextMessagePayload -> payload.text
            is CustomMessagePayload -> XingDunCustomMessageParser.parse(message)?.summary(this) ?: payload.description.orEmpty()
            else -> ""
        }
        val timestamp = message.timestamp?.let { if (it > 10_000_000_000L) it else it * 1_000L }
        return XingDunFavoriteMessageRequest(
            messageId = message.msgID,
            conversationId = conversationID,
            messageSequence = message.sequence,
            senderId = message.from.userID,
            messageType = XingDunMessageFavoritePolicy.serverMessageType(message.messageType.name),
            text = text.ifBlank { summary.takeIf { message.messageType.name == "CUSTOM" }.orEmpty() },
            attachment = favoriteAttachment(message),
            sentAt = timestamp,
        )
    }

    private suspend fun favoriteRequestWithResolvedMedia(message: MessageInfo): XingDunFavoriteMessageRequest {
        val request = favoriteRequest(message)
        val messageType = request.messageType
        if (messageType != "PICTURE" && messageType != "VIDEO") return request

        val payload = message.messagePayload
        var previewURL = when (payload) {
            is ImageMessagePayload -> payload.thumbImageURL?.takeIf(String::isNotBlank)
                ?: payload.largeImageURL?.takeIf(String::isNotBlank)
                ?: payload.originalImageURL?.takeIf(String::isNotBlank)
            is VideoMessagePayload -> payload.videoSnapshotURL?.takeIf(String::isNotBlank)
            else -> null
        }
        var playbackURL = (payload as? VideoMessagePayload)?.videoURL?.takeIf(String::isNotBlank)
        if (XingDunMessageFavoritePolicy.hasCompleteMedia(messageType, previewURL, playbackURL)) return request

        val rawMessage = withTimeoutOrNull(FAVORITE_MEDIA_RESOLVE_TIMEOUT_MILLIS) {
            findFavoriteMessage(message.msgID)
        }
        val attachment = when (messageType) {
            "PICTURE" -> {
                val images = rawMessage?.imageElem?.imageList.orEmpty()
                val originalURL = images.firstOrNull { it.type == V2TIMImageElem.V2TIM_IMAGE_TYPE_ORIGIN }
                    ?.url?.takeIf(String::isNotBlank)
                    ?: (payload as? ImageMessagePayload)?.originalImageURL?.takeIf(String::isNotBlank)
                val thumbnailURL = images.firstOrNull { it.type == V2TIMImageElem.V2TIM_IMAGE_TYPE_THUMB }
                    ?.url?.takeIf(String::isNotBlank)
                    ?: (payload as? ImageMessagePayload)?.thumbImageURL?.takeIf(String::isNotBlank)
                val largeURL = images.firstOrNull { it.type == V2TIMImageElem.V2TIM_IMAGE_TYPE_LARGE }
                    ?.url?.takeIf(String::isNotBlank)
                    ?: (payload as? ImageMessagePayload)?.largeImageURL?.takeIf(String::isNotBlank)
                previewURL = thumbnailURL ?: largeURL ?: originalURL
                playbackURL = originalURL ?: previewURL
                XingDunMessageFavoritePolicy.imageAttachment(playbackURL, previewURL, largeURL)
            }
            "VIDEO" -> {
                val video = rawMessage?.videoElem
                if (video != null) {
                    val (snapshot, playback) = coroutineScope {
                        val snapshotTask = async { awaitFavoriteVideoURL(video, snapshot = true) }
                        val playbackTask = async { awaitFavoriteVideoURL(video, snapshot = false) }
                        snapshotTask.await() to playbackTask.await()
                    }
                    previewURL = snapshot ?: previewURL
                    playbackURL = playback ?: playbackURL
                }
                XingDunMessageFavoritePolicy.videoAttachment(previewURL, playbackURL)
            }
            else -> request.attachment
        }
        // A missing cover or URL is not proof the favorite record cannot be saved.
        // Media can be recovered later; the POST response determines creation success.
        return request.copy(attachment = attachment)
    }

    private suspend fun findFavoriteMessage(messageID: String): V2TIMMessage? =
        suspendCancellableCoroutine { continuation ->
            V2TIMManager.getMessageManager().findMessages(
                listOf(messageID),
                object : V2TIMValueCallback<List<V2TIMMessage>> {
                    override fun onSuccess(messages: List<V2TIMMessage>?) {
                        if (continuation.isActive) continuation.resume(messages.orEmpty().firstOrNull {
                            it.msgID == messageID && it.status !in setOf(
                                V2TIMMessage.V2TIM_MSG_STATUS_HAS_DELETED, V2TIMMessage.V2TIM_MSG_STATUS_LOCAL_REVOKED,
                            )
                        })
                    }

                    override fun onError(code: Int, desc: String?) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                },
            )
        }

    private suspend fun awaitFavoriteVideoURL(video: V2TIMVideoElem, snapshot: Boolean): String? =
        withTimeoutOrNull(FAVORITE_MEDIA_RESOLVE_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : V2TIMValueCallback<String> {
                    override fun onSuccess(url: String?) {
                        if (continuation.isActive) continuation.resume(url?.takeIf(String::isNotBlank))
                    }

                    override fun onError(code: Int, desc: String?) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                if (snapshot) video.getSnapshotUrl(callback) else video.getVideoUrl(callback)
            }
        }

    private fun favoriteAttachment(message: MessageInfo): Any = when (val payload = message.messagePayload) {
        is ImageMessagePayload -> XingDunMessageFavoritePolicy.imageAttachment(
            payload.originalImageURL,
            payload.thumbImageURL,
            payload.largeImageURL,
        )
        is VideoMessagePayload -> XingDunMessageFavoritePolicy.videoAttachment(
            payload.videoSnapshotURL,
            payload.videoURL,
        )
        is AudioMessagePayload -> listOf(
            mapOf(
                "MsgType" to "TIMSoundElem",
                "MsgContent" to mapOf(
                    "Second" to payload.audioDuration,
                    "Url" to payload.audioURL.orEmpty(),
                    "Size" to payload.audioSize,
                ),
            ),
        )
        is FileMessagePayload -> listOf(mapOf(
            "MsgType" to "TIMFileElem", "MsgContent" to mapOf(
                "FileName" to payload.fileName.orEmpty(), "Url" to payload.fileURL.orEmpty(), "FileSize" to payload.fileSize,
            ),
        ))
        else -> emptyList<Map<String, Any>>()
    }

    private fun handlePinnedMessageAction(message: MessageInfo) {
        val messageID = message.msgID.takeIf(String::isNotBlank) ?: return
        val currentlyPinned = XingDunPinnedMessageRepository.isPinned(this, conversationID, messageID)
        val summary = MessageListMessageSummaryFormatter().format(this, message, conversationID)
        if (conversationID.startsWith(C2C_CONVERSATION_ID_PREFIX)) {
            val pinned = XingDunPinnedMessageRepository.toggleDirect(
                this,
                conversationID,
                messageID,
                message.sequence,
                message.from.userID,
                message.senderDisplayName,
                message.messageType.name,
                summary,
            )
            Toast.makeText(
                this,
                if (pinned) R.string.xingdun_pinned_pinned else R.string.xingdun_pinned_unpinned,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        if (!canManagePinnedMessages) return
        activityScope?.launch {
            val result = runCatching {
                if (currentlyPinned) {
                    XingDunPinnedMessageRepository.unpinGroup(conversationID, messageID)
                } else {
                    XingDunPinnedMessageRepository.pinGroup(
                        conversationID,
                        messageID,
                        conversationID.removePrefix(GROUP_CONVERSATION_ID_PREFIX),
                        message.sequence,
                    )
                }
            }
            Toast.makeText(
                this@ChatActivity,
                result.fold(
                    onSuccess = {
                        if (currentlyPinned) R.string.xingdun_pinned_unpinned else R.string.xingdun_pinned_pinned
                    },
                    onFailure = { XingDunCommunicationFeedback.notice(it, R.string.xingdun_pinned_update_failed, write = true) },
                ),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun loadPinnedMessages(force: Boolean = false) {
        if (!messagePinEnabled || activityScope == null) return
        activityScope?.launch {
            withContext(Dispatchers.IO) { XingDunPinnedMessageRepository.cached(conversationID) }?.let {
                pinnedPage = it
                renderPinnedMessageBar()
            }
            runCatching { withContext(Dispatchers.IO) { XingDunPinnedMessageRepository.load(this@ChatActivity, conversationID, force) } }
                .onSuccess {
                    pinnedPage = it
                    renderPinnedMessageBar()
                }
                .onFailure {
                    if (pinnedPage.items.isEmpty()) pinnedMessageBar.visibility = View.GONE
                }
        }
    }

    private fun locatePinnedMessage(messageID: String, messageSequence: Long?, pinVersion: Int) {
        if (!::chatPageView.isInitialized || messageID.isBlank()) return
        if (XingDunMessageDeletionVisibility.isDeleted(conversationID, messageID)) return
        chatPageView.post {
            chatPageView.locateMessageByID(
                messageID = messageID,
                messageSequence = messageSequence,
            ) { located ->
                if (located && pinVersion > 0) {
                    XingDunPinnedMessageRepository.markRead(
                        this,
                        XingDunPinnedMessage(
                            messageId = messageID,
                            conversationId = conversationID,
                            isPinned = true,
                            version = pinVersion,
                        ),
                    )
                } else if (!located) {
                    Toast.makeText(this, R.string.xingdun_pinned_locate_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun loadGroupRuntimePermissions(
        coalesce: Boolean = false,
        recheckSelf: Boolean = false,
        retries: Int = 2,
    ) {
        if (!conversationID.startsWith(GROUP_CONVERSATION_ID_PREFIX)) return
        if (::messageInputConfig.isInitialized) {
            messageInputConfig.canMentionAll = false
        }
        val queue = IMSendQueue.current
        queue?.invalidateGroup(conversationID)
        val started = System.nanoTime()
        canManagePinnedMessages = false
        groupMessageRecallAuthorization = null
        val revision = ++groupPermissionRevision
        val noticeScope = XingDunSessionManager.currentUiSession()?.scopeKey
        XingDunReadReceiptFeatureSynchronizer.updateGroupViewer(conversationID, noticeScope, null, null)
        if (::chatPageView.isInitialized) chatPageView.refreshReadReceiptPresentation()
        XingDunGroupNoticeVisibility.updateAccess(conversationID, noticeScope, null)
        groupPermissionJob?.cancel()
        groupPermissionJob = activityScope?.launch {
            if (coalesce) kotlinx.coroutines.delay(120)
            val groupID = conversationID.removePrefix(GROUP_CONVERSATION_ID_PREFIX)
            val result = runCatching {
                XingDunGroupRuntime.load(groupID)
            }
            if (revision != groupPermissionRevision || noticeScope != XingDunSessionManager.currentUiSession()?.scopeKey) return@launch
            result.onSuccess { detail ->
                val now = XingDunGroupRuntime.serverSeconds()
                val restriction = detail.sendRestrictionAt(now)
                if (!detail.muteAll && restriction == null && hasWindowFocus() && queue === IMSendQueue.current) {
                    queue?.confirmOrdinaryGroup(conversationID, started)
                }
                if (detail.groupId == groupID) {
                    XingDunReadReceiptFeatureSynchronizer.updateGroupViewer(conversationID, noticeScope, detail.currentUserRole, detail.groupReceiptVisibility)
                    if (::chatPageView.isInitialized) chatPageView.refreshReadReceiptPresentation()
                    XingDunGroupNoticeVisibility.updateAccess(conversationID, noticeScope, detail.currentUserRole, detail.groupNoticeVisibility)
                }
                messageInputConfig.canMentionAll = detail.canMentionAll
                groupMessageRecallAuthorization = null
                if (messagePinEnabled) {
                    canManagePinnedMessages = XingDunPinnedMessagePolicy.canManage(
                        detail.currentUserRole,
                        detail.currentUserIsAssignedCs,
                        detail.pinMessageMode,
                    )
                }
                chatPageView.setComposerRestriction(restriction?.let { getString(it) })
                groupMessageRecallAuthorization = XingDunGroupMessageRecallAuthorization.from(detail, emptyList())

                // A callback can precede the SDK cache update. Verify once without
                // polling the tenant. At expiry reload all rules, never unlock blindly.
                if (recheckSelf) {
                    kotlinx.coroutines.delay(1_200)
                    val until = runCatching { XingDunGroupRuntime.currentUserMuteUntil(groupID) }
                        .getOrElse { if (it is CancellationException) throw it else null }
                    if (until != detail.currentUserMuteUntil && trackingGroup &&
                        revision == groupPermissionRevision && noticeScope == XingDunSessionManager.currentUiSession()?.scopeKey) {
                        loadGroupRuntimePermissions()
                        return@launch
                    }
                }
                if (detail.currentUserMuteUntil > now) {
                    kotlinx.coroutines.delay(detail.muteRecheckDelay(XingDunGroupRuntime.serverSeconds()) ?: 1L)
                    if (trackingGroup && revision == groupPermissionRevision &&
                        noticeScope == XingDunSessionManager.currentUiSession()?.scopeKey) loadGroupRuntimePermissions()
                }
            }.onFailure {
                if (it is CancellationException) throw it
                groupMessageRecallAuthorization = null
                messageInputConfig.canMentionAll = false
                chatPageView.setComposerRestriction(
                    getString(R.string.xingdun_group_sending_permission_unavailable),
                )
                if (retries > 0) {
                    kotlinx.coroutines.delay(if (retries == 2) 1_500L else 4_000L)
                    if (trackingGroup && revision == groupPermissionRevision &&
                        noticeScope == XingDunSessionManager.currentUiSession()?.scopeKey) {
                        loadGroupRuntimePermissions(retries = retries - 1)
                    }
                }
            }
        }
    }

    private fun renderPinnedMessageBar() {
        val pins = XingDunPinnedMessageRepository.unreadPins(this, conversationID, pinnedPage.items)
        val latest = pins.firstOrNull()
        if (latest == null) {
            pinnedMessageBar.visibility = View.GONE
            return
        }
        pinnedMessageSummary.text = pinnedSummary(latest)
        pinnedMessageCount.text = getString(R.string.xingdun_pinned_banner_count, pins.size)
        pinnedMessageBar.visibility = View.VISIBLE
    }

    private fun pinnedSummary(pin: XingDunPinnedMessage): String {
        pin.message?.text?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
        return getString(
            when (XingDunPinnedMessagePolicy.summaryType(pin.message?.messageType)) {
                XingDunPinnedMessagePolicy.SummaryType.IMAGE -> R.string.xingdun_pinned_summary_image
                XingDunPinnedMessagePolicy.SummaryType.AUDIO -> R.string.xingdun_pinned_summary_audio
                XingDunPinnedMessagePolicy.SummaryType.VIDEO -> R.string.xingdun_pinned_summary_video
                XingDunPinnedMessagePolicy.SummaryType.FILE -> R.string.xingdun_pinned_summary_file
                XingDunPinnedMessagePolicy.SummaryType.CUSTOM -> R.string.xingdun_pinned_summary_custom
                XingDunPinnedMessagePolicy.SummaryType.MESSAGE -> R.string.xingdun_pinned_summary_message
            },
        )
    }

    @OptIn(FlowPreview::class)
    private suspend fun observeTotalUnreadCount(store: ConversationListStore) {
        store.state.totalUnreadCount
            .debounce(UNREAD_BADGE_DEBOUNCE_MS)
            .distinctUntilChanged()
            .collect { total ->
                if (total > 0L) {
                    badgeContainer.visibility = View.VISIBLE
                    tvUnreadBadge.text = if (total > 99L) "99+" else total.toString()
                } else {
                    badgeContainer.visibility = View.GONE
                }
            }
    }

    private fun configureMessageInputActions(
        config: ChatMessageInputConfig,
        isC2CConversation: Boolean,
        redpacketEnabled: Boolean,
    ) {
        config.customizeActions {
            val takePhoto = items.firstOrNull { it.ID == MessageInputActionIDs.TAKE_PHOTO }
            val recordVideo = items.firstOrNull { it.ID == MessageInputActionIDs.RECORD_VIDEO }

            replace(MessageInputActionIDs.ALBUM) { action ->
                action.copy(title = getString(R.string.xingdun_chat_more_photos))
            }
            if (takePhoto != null) {
                replace(MessageInputActionIDs.TAKE_PHOTO) { action ->
                    action.copy(
                        title = getString(R.string.xingdun_chat_more_capture),
                        onClick = {
                            showCaptureTypeChooser(
                                takePhoto = takePhoto.onClick,
                                recordVideo = recordVideo?.onClick,
                            )
                        },
                    )
                }
            }
            remove(MessageInputActionIDs.RECORD_VIDEO)

            if (isC2CConversation) {
                moveBefore(MessageInputActionIDs.AUDIO_CALL, MessageInputActionIDs.VIDEO_CALL)
            }
            if (redpacketEnabled) {
                add(
                    MessageInputMenuAction(
                        ID = REDPACKET_ACTION_ID,
                        title = getString(R.string.xingdun_chat_more_redpacket),
                        iconResID = R.drawable.xingdun_ic_gift_white,
                        iconTintColor = themeStore.themeState.value.currentTheme.tokens.color.textColorSecondary,
                        onClick = {
                            XingDunFeatureActivity.start(
                                this@ChatActivity,
                                XingDunFeatureActivity.MODE_REDPACKET_SEND,
                                conversationID,
                            )
                        },
                    )
                )
            }
            add(
                MessageInputMenuAction(
                    ID = CONTACT_CARD_ACTION_ID,
                    title = getString(R.string.xingdun_custom_contact),
                    iconResID = R.drawable.xingdun_ic_contact_card,
                    onClick = {
                        contactCardPicker.launch(
                            XingDunContactForwardPickerActivity.contactCardIntent(
                                this@ChatActivity,
                                conversationID,
                            )
                        )
                    },
                )
            )
            if (!isC2CConversation) {
                add(
                    MessageInputMenuAction(
                        ID = MENTION_ACTION_ID,
                        title = getString(R.string.xingdun_chat_more_mention),
                        iconResID = R.drawable.xingdun_ic_mention,
                        onClick = { chatPageView.showMentionMemberDialog() },
                    )
                )
            }
        }
    }

    private fun showCaptureTypeChooser(
        takePhoto: () -> Unit,
        recordVideo: (() -> Unit)?,
    ) {
        val entries = arrayOf(
            getString(R.string.xingdun_chat_capture_photo),
            getString(R.string.xingdun_chat_capture_video),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.xingdun_chat_more_capture)
            .setItems(entries) { _, index ->
                if (index == 0) takePhoto() else recordVideo?.invoke()
            }
            .setNegativeButton(R.string.xingdun_cancel, null)
            .show()
    }

    private fun sendContactCard(userID: String, selectedDisplayName: String? = null, selectedAvatar: String? = null) {
        val contact = contactStore.state.friendList.value.firstOrNull { it.userID == userID }
        val displayName = selectedDisplayName?.trim().orEmpty()
            .ifBlank { contact?.friendRemark?.trim().orEmpty() }
            .ifBlank { contact?.nickname?.trim().orEmpty() }
            .ifBlank { userID }
        if (contact == null && selectedDisplayName.isNullOrBlank()) {
            Toast.makeText(this, R.string.xingdun_contact_card_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val avatar = selectedAvatar?.trim().orEmpty()
            .ifBlank { contact?.avatarURL?.trim().orEmpty() }
        val payload = JsonObject().apply {
            addProperty("type", CONTACT_CARD_TYPE)
            add("data", JsonObject().apply {
                addProperty("accid", userID)
                addProperty("name", displayName)
                avatar.takeIf(String::isNotEmpty)?.let { addProperty("avatar", it) }
            })
        }.toString()
        IMSendQueue.sendChecked(conversationID,
            SendMessagePayload.CustomSendMessagePayload(payload, CONTACT_CARD_TYPE, ""),
            SendMessageOption(),
            object : CompletionHandler {
                override fun onSuccess() {
                    runOnUiThread {
                        Toast.makeText(this@ChatActivity, R.string.xingdun_contact_detail_recommended, Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onFailure(code: Int, desc: String) {
                    runOnUiThread {
                        Toast.makeText(this@ChatActivity, R.string.xingdun_contact_detail_recommend_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    private fun handleChatSettingNavigation(userID: String? = null, groupID: String? = null) {
        if (!userID.isNullOrEmpty()) {
            contactStore.getContactInfo(
                userIDList = listOf(userID),
                completion = object : GetContactInfoCompletionHandler {
                    override fun onSuccess(contactInfoList: List<ContactInfo>) {
                        val info = contactInfoList.firstOrNull() ?: return
                        if (info.isFriend == true) {
                            ChatSettingActivity.startC2C(this@ChatActivity, userID)
                        } else {
                            ContactFlowLauncher.showAddFriendForContact(
                                context = this@ChatActivity,
                                contactInfo = info
                            )
                        }
                    }

                    override fun onFailure(code: Int, desc: String) {
                    }
                }
            )
        } else if (!groupID.isNullOrEmpty()) {
            ChatSettingActivity.startGroup(this, groupID)
        }
    }

    private fun openContactDetailFromMessage(userID: String) {
        val groupID = getGroupID(conversationID)
        if (groupID != null) {
            val memberUserID = userID.trim().takeIf { it.isNotEmpty() } ?: return
            activityScope?.launch {
                val detail = try {
                    val session = XingDunSessionManager.currentSession() ?: error("Missing session")
                    XingDunSessionManager.apiClient().get<XingDunGroupDetail>(
                        session,
                        "team/detail",
                        mapOf("team_id" to groupID),
                        XingDunGroupDetail::class.java,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Toast.makeText(this@ChatActivity, R.string.xingdun_group_info_load_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val currentUserID = XingDunSessionManager.currentSession()?.timUserId.orEmpty()
                if (!XingDunGroupMemberPolicy.canViewCard(detail, XingDunGroupMember(userId = memberUserID), currentUserID)) {
                    Toast.makeText(this@ChatActivity, R.string.xingdun_group_member_card_restricted, Toast.LENGTH_LONG).show()
                    return@launch
                }
                XingDunContactDetailActivity.startFromGroup(this@ChatActivity, groupID, memberUserID, null, null)
            }
            return
        }
        val peerUserID = getUserID(conversationID) ?: return
        if (userID != peerUserID) return

        contactStore.getContactInfo(
            userIDList = listOf(peerUserID),
            completion = object : GetContactInfoCompletionHandler {
                override fun onSuccess(contactInfoList: List<ContactInfo>) {
                    runOnUiThread {
                        val contact = contactInfoList.firstOrNull()
                        if (contact?.isFriend == true) {
                            XingDunContactDetailActivity.start(this@ChatActivity, contact)
                        } else {
                            XingDunContactDetailActivity.start(
                                this@ChatActivity,
                                peerUserID,
                                contact?.nickname ?: latestChatTitle,
                                contact?.avatarURL,
                            )
                        }
                    }
                }

                override fun onFailure(code: Int, desc: String) {
                    runOnUiThread {
                        XingDunContactDetailActivity.start(
                            this@ChatActivity,
                            peerUserID,
                            latestChatTitle,
                            null,
                        )
                    }
                }
            },
        )
    }

    private fun getUserID(conversationID: String): String? {
        return if (conversationID.startsWith(C2C_CONVERSATION_ID_PREFIX)) {
            conversationID.removePrefix(C2C_CONVERSATION_ID_PREFIX)
        } else {
            null
        }
    }

    private fun getGroupID(conversationID: String): String? {
        return if (conversationID.startsWith(GROUP_CONVERSATION_ID_PREFIX)) {
            conversationID.removePrefix(GROUP_CONVERSATION_ID_PREFIX)
        } else {
            null
        }
    }

    private fun updateHeaderForMultiSelect(isMultiSelect: Boolean) {
        leftContainer.visibility = if (isMultiSelect) View.GONE else View.VISIBLE
        btnMultiSelectCancel.visibility = if (isMultiSelect) View.VISIBLE else View.GONE
        btnMore.visibility = if (isMultiSelect) View.INVISIBLE else View.VISIBLE
        if (isMultiSelect) {
            btnMultiSelectCancel.expandTouchTarget()
        }
    }

    private fun updateChatTitle(title: String) {
        latestChatTitle = title
        renderPresenceTitle()
    }

    private fun renderPresenceTitle() {
        if (!::tvChatTitle.isInitialized || !::tvChatPresence.isInitialized) return
        tvChatTitle.text = if (isPeerTyping) getString(R.string.demo_chat_typing_indicator) else latestChatTitle
        val label = when (peerPresence) {
            io.trtc.tuikit.chat.uikit.components.presence.UserPresence.ONLINE -> R.string.xingdun_presence_online
            io.trtc.tuikit.chat.uikit.components.presence.UserPresence.OFFLINE -> R.string.xingdun_presence_offline
            else -> null
        }
        val showPresence = label != null && !isPeerTyping && ::conversationID.isInitialized && getUserID(conversationID) != null
        tvChatPresence.visibility = if (showPresence) View.VISIBLE else View.GONE
        tvChatPresence.text = label?.let { getString(it) }.orEmpty()
    }

    override fun onBackPressed() {
        if (::chatPageView.isInitialized && chatPageView.isInMultiSelectMode()) {
            chatPageView.exitMultiSelectMode()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        refreshRecallWindow()
        val generation = ++reviewGeneration
        val queue = IMSendQueue.current
        if (::conversationID.isInitialized) {
            val chat = conversationID
            queue?.reviewUnconfirmed(chat) { body, dismissReminder ->
                if (generation != reviewGeneration || isFinishing || isDestroyed ||
                    queue !== IMSendQueue.current || chat != conversationID) return@reviewUnconfirmed
                recoveryDialog = AlertDialog.Builder(this)
                    .setTitle(R.string.xingdun_outbox_review)
                    .setMessage(getString(R.string.xingdun_outbox_explain, body))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.xingdun_outbox_dismiss) { _, _ -> dismissReminder() }
                    .show().also { it.findViewById<android.widget.TextView>(android.R.id.message)?.setTextIsSelectable(true) }
            }
        }
        if (::conversationID.isInitialized) getUserID(conversationID)?.let { peer ->
            IMSendQueue.current?.enterPeer(conversationID)
            io.trtc.tuikit.chat.uikit.components.presence.UserPresenceStore.observe(this, peer) {
                peerPresence = it
                renderPresenceTitle()
            }
            io.trtc.tuikit.chat.uikit.components.presence.UserPresenceStore.refresh()
        }
        c2cDeletionController?.start()
        groupDeletionController?.start()
        intent?.getStringExtra(EXTRA_CONVERSATION_ID)?.let(XingDunForegroundNotificationManager::enterConversation)
        if (::conversationID.isInitialized && ::chatPageView.isInitialized) {
            if (conversationID.startsWith(GROUP_CONVERSATION_ID_PREFIX)) {
                val manager = getSystemService(ConnectivityManager::class.java)
                trackingGroup = true
                V2TIMManager.getInstance().addGroupListener(nativePermissions)
                groupConnectionJob = activityScope?.launch {
                    XingDunCredentialRecoveryCoordinator.connection.drop(1).collectLatest { state ->
                        if (trackingGroup && state == XingDunIMConnection.ONLINE) {
                            refreshGroupState(conversationID.removePrefix(GROUP_CONVERSATION_ID_PREFIX))
                        }
                    }
                }
                permissionNetwork = manager.activeNetwork?.takeIf {
                    manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                }
                permissionNetworkCallbackRegistered = runCatching {
                    manager.registerNetworkCallback(
                        NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                        groupPermissionNetworkCallback,
                    )
                    true
                }.getOrDefault(false)
            }
            loadGroupRuntimePermissions()
        }
    }

    override fun onPause() {
        recallPolicyJob?.cancel()
        reviewGeneration++
        recoveryDialog?.dismiss()
        recoveryDialog = null
        if (::conversationID.isInitialized) IMSendQueue.current?.leavePeer(conversationID)
        if (trackingGroup) {
            trackingGroup = false
            V2TIMManager.getInstance().removeGroupListener(nativePermissions)
            groupConnectionJob?.cancel()
            groupConnectionJob = null
        }
        if (::conversationID.isInitialized && conversationID.startsWith(GROUP_CONVERSATION_ID_PREFIX)) {
            IMSendQueue.current?.invalidateGroup(conversationID)
            groupPermissionRevision++
            groupPermissionJob?.cancel()
            groupMessageRecallAuthorization = null
        }
        if (permissionNetworkCallbackRegistered) {
            permissionNetworkCallbackRegistered = false
            runCatching {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(groupPermissionNetworkCallback)
            }
            permissionNetwork = null
        }
        if (::chatPageView.isInitialized) chatPageView.stopTyping()
        io.trtc.tuikit.chat.uikit.components.presence.UserPresenceStore.release(this)
        c2cDeletionController?.stop()
        groupDeletionController?.stop()
        intent?.getStringExtra(EXTRA_CONVERSATION_ID)?.let(XingDunForegroundNotificationManager::leaveConversation)
        super.onPause()
    }

    private fun applyColors(colors: ColorTokens) {
        rootContainer.setBackgroundColor(colors.bgColorOperate)
        headerContainer.setBackgroundColor(colors.bgColorOperate)
        chatTitleIcon.imageTintList = ColorStateList.valueOf(0xFF23B39C.toInt())
        tvChatTitle.setTextColor(colors.textColorPrimary)
        tvChatPresence.setTextColor(colors.textColorSecondary)
        btnBack.imageTintList = ColorStateList.valueOf(colors.textColorSecondary)
        btnMore.imageTintList = ColorStateList.valueOf(colors.textColorSecondary)
        btnMultiSelectCancel.setTextColor(colors.textColorLink)
        headerDivider.setBackgroundColor(colors.strokeColorPrimary)

        val badgeBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colors.buttonColorOff)
        }
        badgeContainer.background = badgeBg
        tvUnreadBadge.setTextColor(colors.textColorButton)

        connectionNotice.setBackgroundColor(colors.bgColorInput)
        connectionNotice.setTextColor(colors.textColorPrimary)
        pinnedMessageBar.setBackgroundColor(colors.bgColorInput)
        pinnedMessageIcon.imageTintList = ColorStateList.valueOf(colors.textColorLink)
        pinnedMessageSummary.setTextColor(colors.textColorPrimary)
        pinnedMessageCount.setTextColor(colors.textColorLink)
        pinnedMessageChevron.imageTintList = ColorStateList.valueOf(colors.textColorSecondary)
    }

    override fun onDestroy() {
        c2cDeletionController?.stop()
        groupDeletionController?.stop()
        V2TIMManager.getMessageManager().removeAdvancedMsgListener(groupPermissionListener)
        if (messagePinEnabled) XingDunPinnedMessageRepository.removeListener(pinnedRepositoryListener)
        activityScope?.cancel()
        activityScope = null
        super.onDestroy()
    }

}
