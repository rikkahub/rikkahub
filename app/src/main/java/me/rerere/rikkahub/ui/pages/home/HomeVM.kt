package me.rerere.rikkahub.ui.pages.home

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.pages.chat.ConversationListItem
import me.rerere.rikkahub.ui.pages.chat.conversationDateLabel
import me.rerere.rikkahub.ui.pages.chat.withConversationHeaders
import kotlin.uuid.Uuid

class HomeVM(
    private val context: Application,
    private val settingsStore: SettingsStore,
    conversationRepo: ConversationRepository,
    private val chatService: ChatService,
) : ViewModel() {
    // 全部会话，不按助手、不按文件夹拆分；按置顶和日期分组
    val conversations: Flow<PagingData<ConversationListItem>> = settingsStore.settingsFlow
        .map { it.displaySetting.conversationSortOrder }
        .distinctUntilChanged()
        .flatMapLatest { sortOrder ->
            conversationRepo.getAllConversationsPaging(sortOrder).map { pagingData ->
                pagingData.withConversationHeaders(sortOrder) { context.conversationDateLabel(it) }
            }
        }
        .cachedIn(viewModelScope)

    // 正在生成回复的会话
    val generatingIds: StateFlow<Set<Uuid>> = chatService.getConversationJobs()
        .map { it.keys }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun togglePinned(conversation: Conversation) {
        viewModelScope.launch { chatService.toggleConversationPinned(conversation.id) }
    }

    fun regenerateTitle(conversation: Conversation) {
        viewModelScope.launch { chatService.generateTitle(conversation.id, force = true) }
    }

    fun deleteConversation(conversation: Conversation) {
        viewModelScope.launch { chatService.deleteConversation(conversation.id) }
    }

    /**
     * 切到 [assistant] 再打开新会话：新会话的助手取自当前助手，必须等切换生效后再跳转。
     */
    fun startChatWith(assistant: Assistant, navigate: () -> Unit) {
        viewModelScope.launch {
            settingsStore.selectAssistant(assistant.id)
            navigate()
        }
    }
}
