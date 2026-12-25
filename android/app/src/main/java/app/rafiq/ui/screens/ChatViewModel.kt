package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.R
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.Task
import app.rafiq.data.SyncRepository
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.ChatTimelineItem
import app.rafiq.data.repository.TasksRepository
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.toUiError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

sealed interface ChatDisplayItem {
    val key: String

    data class PersistedMessage(
        val timelineItem: ChatTimelineItem,
        val taskTitle: String?,
        val isSending: Boolean,
        val isFailed: Boolean,
    ) : ChatDisplayItem {
        override val key: String = "msg_${timelineItem.message.id}"
    }

    data class StreamingReply(
        val id: String,
        val text: String,
    ) : ChatDisplayItem {
        override val key: String = "stream_$id"
    }
}

private data class ChatControlState(
    val draft: String = "",
    val inFlightIds: Set<String> = emptySet(),
    val isLoadingHistory: Boolean = false,
    val hasMoreHistory: Boolean = true,
    val historyError: UiError? = null,
)

data class ChatUiState(
    val items: List<ChatDisplayItem> = emptyList(),
    val draft: String = "",
    val isLoadingHistory: Boolean = false,
    val hasMoreHistory: Boolean = true,
    val historyError: UiError? = null,
)

class ChatViewModel(
    private val chatRepository: ChatRepository,
    tasksRepository: TasksRepository,
    private val agentApi: AgentApi,
    private val syncRepository: SyncRepository,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val nowProvider: () -> Instant = { Instant.now() },
) : ViewModel() {

    private val controls = MutableStateFlow(ChatControlState())
    private val attemptedBeforeIds = mutableSetOf<String>()
    private var initialHistoryLoaded = false

    val uiState: StateFlow<ChatUiState> = combine(
        chatRepository.observeMessages(),
        chatRepository.streamingDeltas,
        tasksRepository.observeTasks(),
        controls,
    ) { persisted, deltas, tasks, ctrl ->
        val taskTitles = tasks.associate { it.id to it.title }
        val persistedIds = persisted.asSequence().map { it.message.id }.toSet()

        val messageItems: List<ChatDisplayItem> = persisted.map { timelineItem ->
            val msg = timelineItem.message
            val isSending = timelineItem.pending && msg.id in ctrl.inFlightIds
            val isFailed = timelineItem.pending && msg.id !in ctrl.inFlightIds
            ChatDisplayItem.PersistedMessage(
                timelineItem = timelineItem,
                taskTitle = msg.taskId?.let { tid -> taskTitles[tid] ?: tid },
                isSending = isSending,
                isFailed = isFailed,
            )
        }

        val streamingItems: List<ChatDisplayItem> = deltas.entries
            .asSequence()
            .filter { (id, text) -> id !in persistedIds && text.isNotEmpty() }
            .map { (id, text) -> ChatDisplayItem.StreamingReply(id = id, text = text) }
            .toList()

        ChatUiState(
            items = messageItems + streamingItems,
            draft = ctrl.draft,
            isLoadingHistory = ctrl.isLoadingHistory,
            hasMoreHistory = ctrl.hasMoreHistory,
            historyError = ctrl.historyError,
        )
    }
        .flowOn(computeDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = ChatUiState(),
        )

    init {
        loadInitialHistoryIfNeeded()
    }

    private fun loadInitialHistoryIfNeeded() {
        if (initialHistoryLoaded) return
        initialHistoryLoaded = true
        viewModelScope.launch {
            val existing = chatRepository.observeMessages().first()
            if (existing.isEmpty()) {
                controls.value = controls.value.copy(isLoadingHistory = true, historyError = null)
                runCatching {
                    val page = agentApi.chatHistory(before = null, limit = HISTORY_PAGE_SIZE)
                    chatRepository.upsertHistory(page)
                    page.size >= HISTORY_PAGE_SIZE
                }.onSuccess { hasMore ->
                    controls.value = controls.value.copy(
                        isLoadingHistory = false,
                        hasMoreHistory = hasMore,
                    )
                }.onFailure { err ->
                    controls.value = controls.value.copy(
                        isLoadingHistory = false,
                        historyError = err.toUiError(R.string.error_chat_history),
                    )
                }
            }
        }
    }

    fun loadOlderHistory() {
        val current = controls.value
        if (current.isLoadingHistory || !current.hasMoreHistory) return

        val oldestServerId = uiState.value.items
            .asSequence()
            .filterIsInstance<ChatDisplayItem.PersistedMessage>()
            .firstOrNull { !it.timelineItem.pending }
            ?.timelineItem
            ?.message
            ?.id
            ?: return

        if (oldestServerId in attemptedBeforeIds) return
        attemptedBeforeIds.add(oldestServerId)

        controls.value = current.copy(isLoadingHistory = true, historyError = null)
        viewModelScope.launch {
            runCatching {
                val older = agentApi.chatHistory(before = oldestServerId, limit = HISTORY_PAGE_SIZE)
                chatRepository.upsertHistory(older)
                older.size >= HISTORY_PAGE_SIZE
            }.onSuccess { hasMore ->
                controls.value = controls.value.copy(
                    isLoadingHistory = false,
                    hasMoreHistory = hasMore,
                )
            }.onFailure { err ->
                attemptedBeforeIds.remove(oldestServerId)
                controls.value = controls.value.copy(
                    isLoadingHistory = false,
                    historyError = err.toUiError(R.string.error_chat_older),
                )
            }
        }
    }

    fun updateDraft(text: String) {
        controls.value = controls.value.copy(draft = text)
    }

    fun sendMessage() {
        val text = controls.value.draft.trim()
        if (text.isEmpty()) return

        val clientMsgId = idGenerator()
        val pendingMessage = ChatMessage(
            id = clientMsgId,
            role = "user",
            text = text,
            createdAt = nowProvider().toString(),
        )

        controls.value = controls.value.copy(
            draft = "",
            inFlightIds = controls.value.inFlightIds + clientMsgId,
        )

        viewModelScope.launch {
            syncRepository.addPendingChatMessage(pendingMessage)
            dispatchChatSend(clientMsgId = clientMsgId, text = text)
        }
    }

    fun retryMessage(messageId: String) {
        val item = uiState.value.items
            .asSequence()
            .filterIsInstance<ChatDisplayItem.PersistedMessage>()
            .firstOrNull { it.timelineItem.message.id == messageId && it.isFailed }
            ?: return

        val text = item.timelineItem.message.text
        controls.value = controls.value.copy(
            inFlightIds = controls.value.inFlightIds + messageId,
        )
        viewModelScope.launch {
            dispatchChatSend(clientMsgId = messageId, text = text)
        }
    }

    private suspend fun dispatchChatSend(
        clientMsgId: String,
        text: String,
    ) {
        runCatching {
            val serverMessageId = agentApi.chat(text = text, clientMsgId = clientMsgId)
            syncRepository.markPendingChatAccepted(
                pendingId = clientMsgId,
                serverMessageId = serverMessageId,
            )
        }
        controls.value = controls.value.copy(
            inFlightIds = controls.value.inFlightIds - clientMsgId,
        )
    }

    companion object {
        const val HISTORY_PAGE_SIZE = 50

        fun factory(
            chatRepository: ChatRepository,
            tasksRepository: TasksRepository,
            agentApi: AgentApi,
            syncRepository: SyncRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ChatViewModel(
                    chatRepository = chatRepository,
                    tasksRepository = tasksRepository,
                    agentApi = agentApi,
                    syncRepository = syncRepository,
                ) as T
        }
    }
}
