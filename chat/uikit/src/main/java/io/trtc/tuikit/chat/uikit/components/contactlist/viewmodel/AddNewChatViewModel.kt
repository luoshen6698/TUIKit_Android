package io.trtc.tuikit.chat.uikit.components.contactlist.viewmodel
import io.trtc.tuikit.chat.uikit.components.config.ChatFeedback
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tencent.cloud.tuikit.engine.common.ContextProvider
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.chat.uikit.components.common.ConversationIDUtil
import io.trtc.tuikit.chat.uikit.components.common.displayName
import io.trtc.tuikit.chat.uikit.components.userpicker.model.UserPickerData
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.contact.ContactInfo
import io.trtc.tuikit.atomicxcore.api.contact.ContactStore
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationListStore
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationLoadOption
import io.trtc.tuikit.atomicxcore.api.group.CreateGroupCompletionHandler
import io.trtc.tuikit.atomicxcore.api.group.GroupCreateParams
import io.trtc.tuikit.atomicxcore.api.group.GroupStore
import io.trtc.tuikit.atomicxcore.api.group.GroupType
import io.trtc.tuikit.chat.uikit.components.config.BusinessAction
import io.trtc.tuikit.chat.uikit.components.config.GroupCreationPolicy
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionCompletion
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionRegistry
import io.trtc.tuikit.chat.uikit.components.config.BusinessActionResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

enum class ChatType {
    SINGLE,
    GROUP
}

enum class GroupFlowStep {
    CONTACT_SELECTION,
    GROUP_SETTINGS,
    GROUP_TYPE_SELECTION
}

data class GroupTypeOption(
    val displayNameResID: Int,
    val descriptionResID: Int,
    val type: GroupType
)

data class AddNewChatUiState(
    val chatType: ChatType = ChatType.SINGLE,
    val selectedContacts: List<ContactInfo> = emptyList(),
    val creationPolicy: GroupCreationPolicy? = null,
    val capacityFailed: Boolean = false,
    val isCreating: Boolean = false,
    val error: String? = null,
    val createdConversationId: String? = null,
    val groupFlowStep: GroupFlowStep = GroupFlowStep.CONTACT_SELECTION,
    val groupName: String = "",
    val groupID: String? = null,
    val groupAvatarUrl: String? = null
)

class AddNewChatViewModel(
    private val contactStore: ContactStore,
    private val groupStore: GroupStore,
    private val conversationListStore: ConversationListStore = ConversationListStore.create()
) : ViewModel() {

    companion object {
        const val GROUP_AVATAR_URL =
            "https://im.sdk.qcloud.com/download/tuikit-resource/group-avatar/group_avatar_%s.png"
        const val GROUP_AVATAR_COUNT = 24

        val WORK_TYPE_OPTION = GroupTypeOption(
            displayNameResID = R.string.contact_list_group_work_type,
            descriptionResID = R.string.contact_list_group_work_des,
            type = GroupType.WORK
        )
        val PUBLIC_TYPE_OPTION = GroupTypeOption(
            displayNameResID = R.string.contact_list_group_public_type,
            descriptionResID = R.string.contact_list_group_public_des,
            type = GroupType.PUBLIC_GROUP
        )
        val MEETING_TYPE_OPTION = GroupTypeOption(
            displayNameResID = R.string.contact_list_group_meeting_type,
            descriptionResID = R.string.contact_list_group_meeting_des,
            type = GroupType.MEETING
        )
        val COMMUNITY_TYPE_OPTION = GroupTypeOption(
            displayNameResID = R.string.contact_list_group_community_type,
            descriptionResID = R.string.contact_list_group_community_des,
            type = GroupType.COMMUNITY
        )

        fun getGroupTypeOptionList(): List<GroupTypeOption> {
            return listOf(
                WORK_TYPE_OPTION,
                PUBLIC_TYPE_OPTION,
                MEETING_TYPE_OPTION,
                COMMUNITY_TYPE_OPTION
            )
        }

        fun getGroupAvatarUrls(): List<String> {
            return (1..GROUP_AVATAR_COUNT).map { String.format(GROUP_AVATAR_URL, it) }
        }
    }

    private val contactState = contactStore.state

    private val groupCreateMessageSender = GroupCreateMessageSender()
    private var lastCreatedGroupID: String? = null
    private var acknowledgeCreation: (() -> Unit)? = null

    val contactDataSource: StateFlow<List<UserPickerData<ContactInfo>>> = contactState.friendList.map { list ->
        list.map {
            UserPickerData(
                key = it.userID,
                label = it.displayName,
                avatarUrl = it.avatarURL,
                extraData = it
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val recentContactDataSource: StateFlow<List<UserPickerData<ContactInfo>>> = combine(
        contactState.friendList,
        conversationListStore.state.conversationList
    ) { friends, conversations ->
        val friendsByID = friends.associateBy { it.userID }
        conversations.mapNotNull { conversation ->
            ConversationIDUtil.userIdOrNull(conversation.conversationID)?.let(friendsByID::get)
        }.distinctBy { it.userID }.map {
            UserPickerData(
                key = it.userID,
                label = it.displayName,
                avatarUrl = it.avatarURL,
                extraData = it
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _uiState = MutableStateFlow(AddNewChatUiState())
    val uiState: StateFlow<AddNewChatUiState> = _uiState.asStateFlow()

    private val _currentSelectedGroupType = MutableStateFlow(WORK_TYPE_OPTION)
    val currentSelectedGroupType: StateFlow<GroupTypeOption> = _currentSelectedGroupType.asStateFlow()

    init {
        loadFriends()
        conversationListStore.loadConversations(
            ConversationLoadOption(),
            object : CompletionHandler {
                override fun onSuccess() {}
                override fun onFailure(code: Int, desc: String) {}
            }
        )
    }

    fun setChatType(chatType: ChatType) {
        _uiState.value = AddNewChatUiState(chatType = chatType)
        if (chatType == ChatType.GROUP) loadCapacity()
    }

    fun loadCapacity() {
        if (_uiState.value.isCreating) return
        _uiState.value = _uiState.value.copy(capacityFailed = false, creationPolicy = null)
        val handled = BusinessActionRegistry.dispatch(BusinessAction.LoadGroupCapacity, object : BusinessActionCompletion {
            override fun onSuccess(result: BusinessActionResult) {
                val restored = result.identifier
                if (!restored.isNullOrBlank()) {
                    lastCreatedGroupID = restored
                    acknowledgeCreation = result.acknowledgeCreation
                    groupStore.loadJoinedGroups()
                    _uiState.value = _uiState.value.copy(
                        createdConversationId = ConversationIDUtil.fromGroup(restored), error = result.creationNotice)
                } else {
                    val policy = result.creationPolicy
                    _uiState.value = _uiState.value.copy(creationPolicy = policy, capacityFailed = policy == null)
                }
            }

            override fun onFailure(code: Int, description: String) {
                _uiState.value = _uiState.value.copy(capacityFailed = true)
            }
        })
        // Only the standalone UIKit sample uses the stock SDK without a tenant policy.
        if (!handled) _uiState.value = _uiState.value.copy(creationPolicy = GroupCreationPolicy(199))
    }

    fun setSelectedContacts(contacts: List<UserPickerData<ContactInfo>>) {
        _uiState.value = _uiState.value.copy(
            selectedContacts = contacts.distinctBy { it.key }.map { it.extraData },
            error = null
        )
    }

    fun removeSelectedContact(contact: ContactInfo) {
        val selectedContacts = _uiState.value.selectedContacts.toMutableList()
        selectedContacts.remove(contact)
        _uiState.value = _uiState.value.copy(selectedContacts = selectedContacts)
    }

    fun clearState() {
        _uiState.value = AddNewChatUiState()
    }

    fun getCreatedGroupID(): String? = lastCreatedGroupID

    fun consumeCreatedConversationId() {
        acknowledgeCreation?.invoke()
        acknowledgeCreation = null
        _uiState.value = _uiState.value.copy(createdConversationId = null)
    }

    fun startChat() {
        val currentState = _uiState.value
        val hasEnoughContacts = if (currentState.chatType == ChatType.SINGLE) {
            currentState.selectedContacts.isNotEmpty()
        } else {
            currentState.creationPolicy?.accepts(currentState.selectedContacts.size) == true
        }
        if (!hasEnoughContacts) {
            _uiState.value = currentState.copy(error = "")
            return
        }
        if (currentState.chatType == ChatType.SINGLE) {
            val contact = currentState.selectedContacts.first()
            _uiState.value = currentState.copy(
                createdConversationId = ConversationIDUtil.fromUser(contact.userID),
                isCreating = false
            )
        } else {
            val ensuredGroupName = if (currentState.groupName.isBlank()) {
                generateGroupName(currentState.selectedContacts)
            } else {
                currentState.groupName
            }
            _uiState.value = currentState.copy(
                groupFlowStep = GroupFlowStep.GROUP_SETTINGS,
                groupName = ensuredGroupName
            )
        }
    }

    fun generateGroupName(contacts: List<ContactInfo>): String {
        val appContext = ContextProvider.getApplicationContext()
        val separator = appContext
            ?.getString(R.string.contact_list_group_name_separator)
            .orEmpty()
            .ifBlank { ", " }
        val currentUserName = appContext
            ?.getString(R.string.contact_list_current_user_me)
            .orEmpty()
            .ifBlank { "Me" }
        return ContactListGroupNameFormatter.generate(
            names = listOf(currentUserName) + contacts.map { it.displayName },
            separator = separator,
            suffix = { remainingCount ->
                appContext
                    ?.getString(R.string.contact_list_group_name_suffix, remainingCount)
                    .orEmpty()
                    .ifBlank { " and $remainingCount others" }
            }
        )
    }

    fun showGroupTypeSelectionScreen() {
        _uiState.value = _uiState.value.copy(groupFlowStep = GroupFlowStep.GROUP_TYPE_SELECTION)
    }

    fun clearGroupSettingsScreen() {
        _uiState.value = _uiState.value.copy(groupFlowStep = GroupFlowStep.CONTACT_SELECTION)
    }

    fun clearGroupTypeSelectionScreen() {
        _uiState.value = _uiState.value.copy(groupFlowStep = GroupFlowStep.GROUP_SETTINGS)
    }

    fun updateSelectedGroupType(groupTypeOption: GroupTypeOption) {
        _currentSelectedGroupType.value = groupTypeOption
        _uiState.value = _uiState.value.copy(groupFlowStep = GroupFlowStep.GROUP_SETTINGS)
    }

    fun updateGroupName(name: String) {
        _uiState.value = _uiState.value.copy(groupName = name)
    }

    fun updateGroupID(id: String?) {
        _uiState.value = _uiState.value.copy(groupID = id)
    }

    fun updateGroupAvatarUrl(url: String?) {
        _uiState.value = _uiState.value.copy(groupAvatarUrl = url)
    }

    fun createGroupChatWithSettings(
        groupName: String,
        groupID: String? = null,
        groupAvatarUrl: String? = null,
        onSuccess: () -> Unit,
        onFailure: (code: Int, desc: String) -> Unit
    ) {
        val currentState = _uiState.value
        if (currentState.isCreating) {
            return
        }
        if (currentState.creationPolicy?.accepts(currentState.selectedContacts.size) != true) {
            _uiState.value = currentState.copy(error = "")
            return
        }

        val ensuredGroupName = groupName.ifBlank {
            generateGroupName(currentState.selectedContacts)
        }
        _uiState.value = currentState.copy(
            isCreating = true,
            error = null,
            createdConversationId = null,
            groupName = ensuredGroupName
        )

        fun complete(groupID: String, shouldSendClientCreateMessage: Boolean) {
            lastCreatedGroupID = groupID
            val conversationId = ConversationIDUtil.fromGroup(groupID)
            val createdGroupType = currentSelectedGroupType.value.type
            _uiState.value = _uiState.value.copy(
                isCreating = false,
                createdConversationId = conversationId,
                groupFlowStep = GroupFlowStep.CONTACT_SELECTION
            )
            groupStore.loadJoinedGroups()
            onSuccess()
            if (shouldSendClientCreateMessage) {
                groupCreateMessageSender.schedule(conversationId, createdGroupType)
            }
        }

        fun fail(code: Int, desc: String) {
            _uiState.value = _uiState.value.copy(
                isCreating = false,
                groupFlowStep = GroupFlowStep.GROUP_SETTINGS
            )
            onFailure(code, desc)
        }

        if (BusinessActionRegistry.dispatch(
                BusinessAction.CreateGroup(
                    groupName = ensuredGroupName,
                    requestedGroupID = groupID,
                    avatarURL = groupAvatarUrl,
                    memberUserIDs = currentState.selectedContacts.map { it.userID },
                    groupType = currentSelectedGroupType.value.type.name,
                    policy = currentState.creationPolicy
                ),
                object : BusinessActionCompletion {
                    override fun onSuccess(result: BusinessActionResult) {
                        val createdGroupID = result.identifier.orEmpty()
                        if (createdGroupID.isBlank()) {
                            fail(-1, ChatFeedback.sdkText(-1, R.string.chat_group_create_failed))
                        } else {
                            acknowledgeCreation = result.acknowledgeCreation
                            _uiState.value = _uiState.value.copy(error = result.creationNotice)
                            complete(createdGroupID, shouldSendClientCreateMessage = false)
                        }
                    }

                    override fun onFailure(code: Int, description: String) = fail(code, description)
                }
            )
        ) return

        if (currentState.creationPolicy.scope.isNotEmpty()) {
            fail(-1, ContextProvider.getApplicationContext()?.getString(R.string.contact_list_retry_capacity).orEmpty())
            return
        }
        groupStore.createGroup(
            params = GroupCreateParams(
                groupType = currentSelectedGroupType.value.type,
                groupName = ensuredGroupName,
                groupID = groupID,
                avatarURL = groupAvatarUrl,
                memberList = currentState.selectedContacts.map { it.userID }
            ),
            completion = object : CreateGroupCompletionHandler {
                override fun onSuccess(groupID: String) {
                    complete(groupID, shouldSendClientCreateMessage = true)
                }

                override fun onFailure(code: Int, desc: String) {
                    fail(code, ChatFeedback.sdkText(code, R.string.chat_group_create_failed))
                }
            }
        )
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    private fun loadFriends() {
        contactStore.loadFriends(object : CompletionHandler {
            override fun onSuccess() {}
            override fun onFailure(code: Int, desc: String) {
                _uiState.value = _uiState.value.copy(error = ChatFeedback.sdkText(code, R.string.chat_contacts_load, write = false))
            }
        })
    }
}

class AddNewChatViewModelFactory(
    private val contactStore: ContactStore = ContactStore.shared,
    private val groupStore: GroupStore = GroupStore.shared
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(AddNewChatViewModel::class.java)) {
            return AddNewChatViewModel(contactStore, groupStore) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
