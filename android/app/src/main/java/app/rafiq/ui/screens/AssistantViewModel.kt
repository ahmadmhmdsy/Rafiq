package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.data.ai.AppToolRegistry
import app.rafiq.data.ai.AssistantHistory
import app.rafiq.data.local.AssistantMessageDao
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.AiToolCall
import app.rafiq.domain.ai.AiToolRisk
import app.rafiq.domain.ai.ChatMode
import app.rafiq.domain.ai.LlmClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.util.UUID

enum class AssistantApprovalStatus {
    LOADING,
    READY,

    /** The approval was different when the user pressed a button, so nothing was sent. */
    CHANGED,

    /** The server didn't answer when the user pressed a button, so nothing was sent. */
    NOT_CHECKED,

    NOT_LOADED,

    /** The server has no approval with the id that the assistant gave. */
    MISSING,
}

/** The real approval behind a card where the assistant proposes a decision. */
data class AssistantApproval(
    val status: AssistantApprovalStatus = AssistantApprovalStatus.LOADING,
    val approval: Approval? = null,
    val taskTitle: String? = null,
    val proposed: Decision? = null,
)

data class AssistantUiState(
    val messages: List<AssistantMessageEntity> = emptyList(),
    val providerConfig: AiProviderConfig? = null,
    val selectedMode: ChatMode = ChatMode.COORDINATOR,
    val draft: String = "",
    val isRunning: Boolean = false,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val confirmBeforeApprove: Boolean = true,
    val awaitingActionId: String? = null,
    val approvalCards: Map<String, AssistantApproval> = emptyMap(),
) {
    val isProviderConfigured: Boolean
        get() = providerConfig?.isConfigured == true
}

private data class AssistantControls(
    val selectedMode: ChatMode? = null,
    val draft: String = "",
    val isRunning: Boolean = false,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val awaitingActionId: String? = null,
    /** By message id. */
    val approvalCards: Map<String, AssistantApproval> = emptyMap(),
)

class AssistantViewModel(
    private val dao: AssistantMessageDao,
    private val providerStore: AiProviderStore,
    private val settingsRepository: SettingsRepository,
    private val llmClient: LlmClient,
    private val toolRegistry: AppToolRegistry,
    private val nowProvider: () -> Instant = { Instant.now() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {

    private val controls = MutableStateFlow(AssistantControls())
    private var activeRunJob: Job? = null

    /** After the app was closed in the middle of a tool, nothing else would ever finish that tool. */
    private val startup: Job = viewModelScope.launch {
        AssistantHistory.abandoned(dao.getAll()).forEach { dao.upsert(AssistantHistory.close(it)) }
    }

    init {
        viewModelScope.launch {
            startup.join()
            loadApprovalCards()
        }
    }

    val uiState: StateFlow<AssistantUiState> = combine(
        dao.observeAll(),
        providerStore.configFlow,
        settingsRepository.settings,
        controls,
    ) { messages, config, settings, ctrl ->
        val effectiveMode = if (config?.isConfigured == true) {
            ctrl.selectedMode ?: config.defaultChatMode
        } else {
            ChatMode.COORDINATOR
        }
        AssistantUiState(
            messages = messages,
            providerConfig = config,
            selectedMode = effectiveMode,
            draft = ctrl.draft,
            isRunning = ctrl.isRunning,
            errorCode = ctrl.errorCode,
            errorMessage = ctrl.errorMessage,
            confirmBeforeApprove = settings.confirmBeforeApprove,
            awaitingActionId = ctrl.awaitingActionId,
            approvalCards = ctrl.approvalCards,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AssistantUiState(),
    )

    fun selectMode(mode: ChatMode) {
        controls.update { it.copy(selectedMode = mode, errorCode = null, errorMessage = null) }
    }

    fun onDraftChange(value: String) {
        controls.update { it.copy(draft = value) }
    }

    fun sendStarterPrompt(prompt: String) {
        controls.update { it.copy(draft = prompt) }
        sendMessage()
    }

    fun clearThread() {
        launchRun {
            dao.clear()
            controls.update {
                it.copy(
                    isRunning = false,
                    errorCode = null,
                    errorMessage = null,
                    awaitingActionId = null,
                    approvalCards = emptyMap(),
                )
            }
        }
    }

    fun stopGeneration() {
        launchRun { closeOpenToolCalls() }
        controls.update { it.copy(isRunning = false) }
    }

    /**
     * Starts [block] once the run before it has really ended, so that a run that is being
     * cancelled can't write rows or state over the new one.
     */
    private fun launchRun(block: suspend () -> Unit) {
        val previous = activeRunJob
        previous?.cancel()
        activeRunJob = viewModelScope.launch {
            withContext(NonCancellable) { previous?.join() }
            startup.join()
            block()
        }
    }

    private suspend fun closeOpenToolCalls() {
        dao.getAll().filter(AssistantHistory::isOpen).forEach { dao.upsert(AssistantHistory.close(it)) }
    }

    fun dismissError() {
        controls.update { it.copy(errorCode = null, errorMessage = null) }
    }

    fun sendMessage() {
        val text = controls.value.draft.trim()
        if (text.isEmpty() || controls.value.isRunning) return
        val config = uiState.value.providerConfig
        if (config == null || !config.isConfigured) {
            controls.update {
                it.copy(errorCode = "not_configured", errorMessage = "Configure an AI provider in Settings first.")
            }
            return
        }

        controls.update { it.copy(draft = "", isRunning = true, errorCode = null, errorMessage = null) }
        launchRun {
            closeOpenToolCalls()
            dao.upsert(
                AssistantMessageEntity(
                    id = "u_${idGenerator()}",
                    role = AssistantMessageRole.USER,
                    text = text,
                    createdAtEpochMs = nowProvider().toEpochMilli(),
                ),
            )
            runAgentLoop(config)
        }
    }

    fun retryLastTurn() {
        val config = uiState.value.providerConfig ?: return
        if (!config.isConfigured || controls.value.isRunning) return
        controls.update { it.copy(isRunning = true, errorCode = null, errorMessage = null) }
        launchRun { continueWhenAllDecided(config) }
    }

    fun currentNow(): Instant = nowProvider()

    /** Tries again for the cards whose approval couldn't be loaded. */
    fun retryLoadingApprovals() {
        viewModelScope.launch { loadApprovalCards() }
    }

    private suspend fun loadApprovalCards() {
        val rows = dao.getAll().filter { row ->
            isApprovalCard(row) &&
                row.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION &&
                controls.value.approvalCards[row.id].let {
                    it == null || it.status == AssistantApprovalStatus.NOT_LOADED
                }
        }
        if (rows.isEmpty()) return
        rows.forEach { row ->
            setApprovalCard(
                row.id,
                AssistantApproval(proposed = toolRegistry.proposedDecisionOf(row.toolArgsJson)),
            )
        }
        val approvals = try {
            toolRegistry.approvals()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rows.forEach { row -> updateApprovalCard(row.id) { it.copy(status = AssistantApprovalStatus.NOT_LOADED) } }
            return
        }
        val found = rows.mapNotNull { row ->
            val id = toolRegistry.approvalIdOf(row.toolArgsJson)
            val approval = approvals.firstOrNull { it.id == id }
            updateApprovalCard(row.id) {
                it.copy(
                    status = if (approval == null) AssistantApprovalStatus.MISSING else AssistantApprovalStatus.READY,
                    approval = approval,
                )
            }
            approval?.let { row.id to it.taskId }
        }
        // The card works without the task's title, so it doesn't wait for it.
        found.forEach { (messageId, taskId) ->
            val title = try {
                toolRegistry.taskTitle(taskId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@forEach
            }
            updateApprovalCard(messageId) { it.copy(taskTitle = title) }
        }
    }

    private fun isApprovalCard(row: AssistantMessageEntity): Boolean =
        row.toolRisk == AiToolRisk.CONFIRM_APPROVAL.name

    private fun setApprovalCard(messageId: String, card: AssistantApproval) {
        controls.update { it.copy(approvalCards = it.approvalCards + (messageId to card)) }
    }

    private fun updateApprovalCard(messageId: String, change: (AssistantApproval) -> AssistantApproval) {
        controls.update { state ->
            val card = state.approvalCards[messageId] ?: return@update state
            state.copy(approvalCards = state.approvalCards + (messageId to change(card)))
        }
    }

    /** Sends the user's decision on [seen], the approval as their card showed it when they pressed. */
    fun decideApproval(messageId: String, seen: Approval, decision: Decision) {
        if (controls.value.isRunning) return
        val config = uiState.value.providerConfig ?: return
        controls.update { it.copy(isRunning = true, errorCode = null, errorMessage = null, awaitingActionId = null) }
        launchRun {
            val row = waitingCard(messageId) ?: return@launchRun
            if (toolRegistry.approvalIdOf(row.toolArgsJson) != seen.id || !isStillAsShown(row.id, seen)) {
                controls.update { it.copy(isRunning = false) }
                return@launchRun
            }
            dao.upsert(row.copy(toolStatus = AssistantToolStatus.RUNNING))
            try {
                val decided = toolRegistry.decideApproval(seen, decision)
                updateApprovalCard(row.id) { it.copy(status = AssistantApprovalStatus.READY, approval = decided) }
                dao.upsert(
                    row.copy(text = toolRegistry.outputOf(decided), toolStatus = AssistantToolStatus.CONFIRMED),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errPayload = """{"error":"${(e.message ?: "Action failed").replace("\"", "'")}"}"""
                dao.upsert(row.copy(text = errPayload, toolStatus = AssistantToolStatus.FAILED))
                // Someone else can have decided it a moment earlier, and then the card shows that.
                isStillAsShown(row.id, seen)
            }
            continueWhenAllDecided(config)
        }
    }

    /** Asks the server again. When the approval ended or changed, the card shows that instead. */
    private suspend fun isStillAsShown(messageId: String, seen: Approval): Boolean {
        val current = try {
            toolRegistry.approvals().firstOrNull { it.id == seen.id }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateApprovalCard(messageId) { it.copy(status = AssistantApprovalStatus.NOT_CHECKED) }
            return false
        }
        val status = when {
            current == null -> AssistantApprovalStatus.MISSING
            current.canBeDecided(nowProvider()) && current != seen -> AssistantApprovalStatus.CHANGED
            else -> AssistantApprovalStatus.READY
        }
        updateApprovalCard(messageId) { it.copy(status = status, approval = current) }
        return current == seen && seen.canBeDecided(nowProvider())
    }

    fun confirmToolAction(messageId: String) {
        if (controls.value.isRunning) return
        val config = uiState.value.providerConfig ?: return
        controls.update { it.copy(isRunning = true, errorCode = null, errorMessage = null, awaitingActionId = null) }
        launchRun {
            val row = waitingCard(messageId) ?: return@launchRun
            dao.upsert(row.copy(toolStatus = AssistantToolStatus.RUNNING))

            val call = AiToolCall(
                id = row.toolCallId ?: row.id,
                name = row.toolName.orEmpty(),
                argumentsJson = row.toolArgsJson ?: "{}",
            )
            try {
                val res = toolRegistry.execute(call)
                dao.upsert(row.copy(text = res, toolStatus = AssistantToolStatus.CONFIRMED))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errPayload = """{"error":"${(e.message ?: "Action failed").replace("\"", "'")}"}"""
                dao.upsert(row.copy(text = errPayload, toolStatus = AssistantToolStatus.FAILED))
            }
            continueWhenAllDecided(config)
        }
    }

    fun cancelToolAction(messageId: String) {
        if (controls.value.isRunning) return
        val config = uiState.value.providerConfig
        controls.update { it.copy(isRunning = true) }
        launchRun {
            val row = waitingCard(messageId) ?: return@launchRun
            dao.upsert(
                row.copy(
                    text = whyApprovalEnded(row) ?: """{"cancelled_by_user":true}""",
                    toolStatus = AssistantToolStatus.CANCELLED,
                ),
            )
            continueWhenAllDecided(config)
        }
    }

    /** What the model is told when the user closes a card that had nothing left to decide. */
    private fun whyApprovalEnded(row: AssistantMessageEntity): String? {
        val card = controls.value.approvalCards[row.id] ?: return null
        val approval = card.approval
        return when {
            card.status == AssistantApprovalStatus.MISSING ->
                """{"error":"There is no approval with this id. Nothing was sent."}"""

            approval == null || approval.canBeDecided(nowProvider()) -> null

            else -> {
                // The phone can see that the time is over before the server has marked it.
                val state = if (approval.state == ApprovalState.PENDING) ApprovalState.EXPIRED else approval.state
                """{"error":"This approval was already ${state.name.lowercase()}. Nothing was sent."}"""
            }
        }
    }

    /** The card if it still waits. Otherwise ends the run, because there is nothing left to do. */
    private suspend fun waitingCard(messageId: String): AssistantMessageEntity? {
        val row = dao.getById(messageId)
            ?.takeIf { it.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION && it.toolName != null }
        if (row == null) controls.update { it.copy(isRunning = false) }
        return row
    }

    /** The model gets its answer only when the user has decided every card it asked for. */
    private suspend fun continueWhenAllDecided(config: AiProviderConfig?) {
        if (config?.isConfigured != true || AssistantHistory.hasWaitingCards(dao.getAll())) {
            controls.update { it.copy(isRunning = false) }
        } else {
            runAgentLoop(config)
        }
    }

    private suspend fun runAgentLoop(config: AiProviderConfig) {
        controls.update { it.copy(isRunning = true, errorCode = null, errorMessage = null) }
        try {
            val systemPrompt = AppToolRegistry.systemPrompt(nowProvider().toString())
            repeat(AppToolRegistry.MAX_TOOL_TURNS) {
                val history = AssistantHistory.toMessages(dao.getAll())
                val response = llmClient.complete(
                    config = config,
                    systemPrompt = systemPrompt,
                    messages = history,
                    tools = toolRegistry.definitions,
                )

                val toolCalls = response.toolCalls
                if (toolCalls.isEmpty()) {
                    val replyText = response.text.orEmpty().trim()
                    if (replyText.isNotEmpty()) {
                        dao.upsert(
                            AssistantMessageEntity(
                                id = "a_${idGenerator()}",
                                role = AssistantMessageRole.ASSISTANT,
                                text = replyText,
                                createdAtEpochMs = nowProvider().toEpochMilli(),
                            ),
                        )
                    }
                    controls.update { it.copy(isRunning = false) }
                    return
                }

                // Persist the assistant message containing the requested tool calls.
                dao.upsert(
                    AssistantMessageEntity(
                        id = "a_${idGenerator()}",
                        role = AssistantMessageRole.ASSISTANT,
                        text = response.text,
                        toolArgsJson = RafiqJson.encodeToString(toolCalls),
                        createdAtEpochMs = nowProvider().toEpochMilli(),
                    ),
                )

                val readOnlyCalls = mutableListOf<AiToolCall>()
                val confirmCalls = mutableListOf<AiToolCall>()
                for (call in toolCalls) {
                    val risk = toolRegistry.riskOf(call.name)
                    if (risk == AiToolRisk.READ_ONLY && toolRegistry.exists(call.name)) {
                        readOnlyCalls.add(call)
                    } else {
                        confirmCalls.add(call)
                    }
                }

                for (call in readOnlyCalls) {
                    val rowId = "t_${idGenerator()}"
                    val runningEntity = AssistantMessageEntity(
                        id = rowId,
                        role = AssistantMessageRole.TOOL,
                        toolCallId = call.id,
                        toolName = call.name,
                        toolArgsJson = call.argumentsJson,
                        toolStatus = AssistantToolStatus.RUNNING,
                        toolRisk = AiToolRisk.READ_ONLY.name,
                        createdAtEpochMs = nowProvider().toEpochMilli(),
                    )
                    dao.upsert(runningEntity)
                    try {
                        val output = toolRegistry.execute(call)
                        dao.upsert(
                            runningEntity.copy(
                                text = output,
                                toolStatus = AssistantToolStatus.DONE,
                            ),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val errPayload = """{"error":"${(e.message ?: "Tool failed").replace("\"", "'")}"}"""
                        dao.upsert(
                            runningEntity.copy(
                                text = errPayload,
                                toolStatus = AssistantToolStatus.FAILED,
                            ),
                        )
                    }
                }

                if (confirmCalls.isNotEmpty()) {
                    for (call in confirmCalls) {
                        val risk = toolRegistry.riskOf(call.name)
                        dao.upsert(
                            AssistantMessageEntity(
                                id = "t_${idGenerator()}",
                                role = AssistantMessageRole.TOOL,
                                toolCallId = call.id,
                                toolName = call.name,
                                toolArgsJson = call.argumentsJson,
                                toolStatus = AssistantToolStatus.AWAITING_CONFIRMATION,
                                toolRisk = risk.name,
                                createdAtEpochMs = nowProvider().toEpochMilli(),
                            ),
                        )
                    }
                    controls.update { it.copy(isRunning = false) }
                    // Not part of this run, so that deciding another card doesn't cut it off.
                    viewModelScope.launch { loadApprovalCards() }
                    return
                }
            }

            controls.update {
                it.copy(
                    isRunning = false,
                    errorCode = "max_turns",
                    errorMessage = "Reached maximum tool steps for this turn.",
                )
            }
        } catch (e: CancellationException) {
            // Whoever cancelled this run has already set the state for what comes next.
            throw e
        } catch (e: AiException) {
            controls.update {
                it.copy(
                    isRunning = false,
                    errorCode = e.code,
                    errorMessage = e.message,
                )
            }
        } catch (e: Exception) {
            controls.update {
                it.copy(
                    isRunning = false,
                    errorCode = "unknown",
                    errorMessage = e.message ?: "Assistant error",
                )
            }
        }
    }

    companion object {
        fun summarizeArgs(argsJson: String?): List<Pair<String, String>> {
            if (argsJson.isNullOrBlank()) return emptyList()
            val obj = runCatching { RafiqJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
                ?: return emptyList()
            return obj.entries.map { (k, v) ->
                val display = when (v) {
                    is JsonPrimitive -> v.contentOrNull ?: v.toString()
                    is JsonArray, is JsonObject -> v.toString()
                }
                k to display
            }
        }

        fun factory(
            dao: AssistantMessageDao,
            providerStore: AiProviderStore,
            settingsRepository: SettingsRepository,
            llmClient: LlmClient,
            toolRegistry: AppToolRegistry,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AssistantViewModel(
                    dao = dao,
                    providerStore = providerStore,
                    settingsRepository = settingsRepository,
                    llmClient = llmClient,
                    toolRegistry = toolRegistry,
                ) as T
        }
    }
}
