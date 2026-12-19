package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.core.contracts.Decision
import app.rafiq.data.ai.AppToolRegistry
import app.rafiq.data.local.AssistantMessageDao
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.AiRole
import app.rafiq.domain.ai.AiToolCall
import app.rafiq.domain.ai.AiToolRisk
import app.rafiq.domain.ai.ChatMode
import app.rafiq.domain.ai.LlmClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.util.UUID

data class AssistantUiState(
    val messages: List<AssistantMessageEntity> = emptyList(),
    val providerConfig: AiProviderConfig? = null,
    val selectedMode: ChatMode = ChatMode.COORDINATOR,
    val draft: String = "",
    val isRunning: Boolean = false,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val confirmBeforeApprove: Boolean = false,
    val awaitingActionId: String? = null,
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
        stopGeneration()
        viewModelScope.launch {
            dao.clear()
            controls.update { it.copy(errorCode = null, errorMessage = null, awaitingActionId = null) }
        }
    }

    fun stopGeneration() {
        activeRunJob?.cancel()
        activeRunJob = null
        controls.update { it.copy(isRunning = false) }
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

        controls.update { it.copy(draft = "", errorCode = null, errorMessage = null) }
        activeRunJob?.cancel()
        activeRunJob = viewModelScope.launch {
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
        controls.update { it.copy(errorCode = null, errorMessage = null) }
        activeRunJob?.cancel()
        activeRunJob = viewModelScope.launch {
            runAgentLoop(config)
        }
    }

    fun confirmToolAction(
        messageId: String,
        decisionOverride: Decision? = null,
    ) {
        if (controls.value.isRunning) return
        val config = uiState.value.providerConfig ?: return
        activeRunJob?.cancel()
        activeRunJob = viewModelScope.launch {
            val row = dao.getById(messageId) ?: return@launch
            if (row.toolStatus != AssistantToolStatus.AWAITING_CONFIRMATION) return@launch
            val toolName = row.toolName ?: return@launch
            val callId = row.toolCallId ?: row.id
            val argsJson = row.toolArgsJson ?: "{}"

            controls.update { it.copy(isRunning = true, errorCode = null, errorMessage = null, awaitingActionId = null) }
            dao.upsert(row.copy(toolStatus = AssistantToolStatus.RUNNING))

            val call = AiToolCall(id = callId, name = toolName, argumentsJson = argsJson)
            val resultJson = try {
                val res = toolRegistry.execute(call, decisionOverride = decisionOverride)
                dao.upsert(
                    row.copy(
                        text = res,
                        toolStatus = AssistantToolStatus.CONFIRMED,
                    ),
                )
                res
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errPayload = """{"error":"${(e.message ?: "Action failed").replace("\"", "'")}"}"""
                dao.upsert(
                    row.copy(
                        text = errPayload,
                        toolStatus = AssistantToolStatus.FAILED,
                    ),
                )
                errPayload
            }

            if (resultJson.isNotEmpty() && config.isConfigured) {
                runAgentLoop(config)
            } else {
                controls.update { it.copy(isRunning = false) }
            }
        }
    }

    fun cancelToolAction(messageId: String) {
        if (controls.value.isRunning) return
        val config = uiState.value.providerConfig
        viewModelScope.launch {
            val row = dao.getById(messageId) ?: return@launch
            if (row.toolStatus != AssistantToolStatus.AWAITING_CONFIRMATION) return@launch
            dao.upsert(
                row.copy(
                    text = """{"cancelled_by_user":true}""",
                    toolStatus = AssistantToolStatus.CANCELLED,
                ),
            )
            if (config != null && config.isConfigured) {
                activeRunJob?.cancel()
                activeRunJob = viewModelScope.launch {
                    runAgentLoop(config)
                }
            }
        }
    }

    private suspend fun runAgentLoop(config: AiProviderConfig) {
        controls.update { it.copy(isRunning = true, errorCode = null, errorMessage = null) }
        try {
            val systemPrompt = AppToolRegistry.systemPrompt(nowProvider().toString())
            repeat(AppToolRegistry.MAX_TOOL_TURNS) {
                val history = buildConversationMessages(dao.getAll())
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
                    controls.update { it.copy(isRunning = false) }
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
            controls.update { it.copy(isRunning = false) }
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

    private fun buildConversationMessages(rows: List<AssistantMessageEntity>): List<AiMessage> {
        val recent = if (rows.size > MAX_HISTORY_ROWS) rows.takeLast(MAX_HISTORY_ROWS) else rows
        return recent.mapNotNull { row ->
            when (row.role) {
                AssistantMessageRole.USER -> AiMessage(
                    role = AiRole.USER,
                    content = row.text.orEmpty(),
                )

                AssistantMessageRole.ASSISTANT -> {
                    val toolCalls = row.toolArgsJson?.let { raw ->
                        runCatching { RafiqJson.decodeFromString<List<AiToolCall>>(raw) }.getOrNull()
                    }.orEmpty()
                    if (row.text.isNullOrBlank() && toolCalls.isEmpty()) {
                        null
                    } else {
                        AiMessage(
                            role = AiRole.ASSISTANT,
                            content = row.text,
                            toolCalls = toolCalls,
                        )
                    }
                }

                AssistantMessageRole.TOOL -> {
                    // Only include completed/resolved tool turns when calling the LLM again.
                    val resolved = row.toolStatus in RESOLVED_TOOL_STATUSES
                    if (!resolved) {
                        null
                    } else {
                        AiMessage(
                            role = AiRole.TOOL,
                            content = row.text.orEmpty(),
                            toolCallId = row.toolCallId,
                            toolName = row.toolName,
                        )
                    }
                }

                else -> null
            }
        }
    }

    companion object {
        private const val MAX_HISTORY_ROWS = 40
        private val RESOLVED_TOOL_STATUSES = setOf(
            AssistantToolStatus.DONE,
            AssistantToolStatus.CONFIRMED,
            AssistantToolStatus.CANCELLED,
            AssistantToolStatus.FAILED,
        )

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
