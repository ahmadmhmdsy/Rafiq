package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.schedule.TaskScheduler
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderPreset
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.ChatMode
import app.rafiq.domain.ai.LlmClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ProviderTestStatus {
    data object Idle : ProviderTestStatus
    data object Testing : ProviderTestStatus
    data class Success(val reply: String) : ProviderTestStatus
    data class Failure(val code: String, val message: String) : ProviderTestStatus
}

data class AiProviderSettingsUiState(
    val preset: AiProviderPreset = AiProviderPreset.OPENAI,
    val baseUrl: String = AiProviderPreset.OPENAI.defaultBaseUrl,
    val model: String = AiProviderPreset.OPENAI.defaultModel,
    val apiKey: String = "",
    val defaultChatMode: ChatMode = ChatMode.COORDINATOR,
    val hasSavedConfig: Boolean = false,
    val isSaving: Boolean = false,
    val savedNotice: Boolean = false,
    val testStatus: ProviderTestStatus = ProviderTestStatus.Idle,
    val scheduledTasks: List<ScheduledTaskEntity> = emptyList(),
) {
    val canSave: Boolean
        get() {
            val hasEndpoint = baseUrl.isNotBlank() && model.isNotBlank()
            val hasKeyIfNeeded = !preset.requiresApiKey || apiKey.isNotBlank()
            return hasEndpoint && hasKeyIfNeeded && !isSaving
        }
}

class AiProviderSettingsViewModel(
    private val store: AiProviderStore,
    private val llmClient: LlmClient,
    private val taskScheduler: TaskScheduler,
) : ViewModel() {

    private val draftState = MutableStateFlow(AiProviderSettingsUiState())

    val uiState: StateFlow<AiProviderSettingsUiState> = combine(
        draftState,
        taskScheduler.observeAll(),
    ) { draft, scheduled ->
        draft.copy(scheduledTasks = scheduled)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AiProviderSettingsUiState(),
    )

    init {
        viewModelScope.launch {
            val existing = store.load()
            if (existing != null) {
                draftState.update {
                    it.copy(
                        preset = AiProviderPreset.fromId(existing.presetId),
                        baseUrl = existing.baseUrl,
                        model = existing.model,
                        apiKey = existing.apiKey,
                        defaultChatMode = existing.defaultChatMode,
                        hasSavedConfig = existing.isConfigured,
                    )
                }
            }
        }
    }

    fun selectPreset(preset: AiProviderPreset) {
        draftState.update { current ->
            val keepUrl = if (preset == AiProviderPreset.CUSTOM) current.baseUrl else preset.defaultBaseUrl
            val keepModel = if (preset == AiProviderPreset.CUSTOM) current.model else preset.defaultModel
            current.copy(
                preset = preset,
                baseUrl = keepUrl,
                model = keepModel,
                testStatus = ProviderTestStatus.Idle,
                savedNotice = false,
            )
        }
    }

    fun onBaseUrlChange(value: String) {
        draftState.update { it.copy(baseUrl = value, testStatus = ProviderTestStatus.Idle, savedNotice = false) }
    }

    fun onModelChange(value: String) {
        draftState.update { it.copy(model = value, testStatus = ProviderTestStatus.Idle, savedNotice = false) }
    }

    fun onApiKeyChange(value: String) {
        draftState.update { it.copy(apiKey = value, testStatus = ProviderTestStatus.Idle, savedNotice = false) }
    }

    fun selectDefaultChatMode(mode: ChatMode) {
        draftState.update { it.copy(defaultChatMode = mode, savedNotice = false) }
    }

    fun consumeSavedNotice() {
        draftState.update { it.copy(savedNotice = false) }
    }

    fun testConnection() {
        val current = draftState.value
        if (current.testStatus is ProviderTestStatus.Testing) return
        val config = current.toConfig()
        draftState.update { it.copy(testStatus = ProviderTestStatus.Testing) }
        viewModelScope.launch {
            val result = llmClient.testConnection(config)
            draftState.update { state ->
                state.copy(
                    testStatus = result.fold(
                        onSuccess = { ProviderTestStatus.Success(it) },
                        onFailure = { err ->
                            val code = (err as? AiException)?.code ?: "network_error"
                            ProviderTestStatus.Failure(code, err.message ?: "Connection failed")
                        },
                    ),
                )
            }
        }
    }

    fun save() {
        val current = draftState.value
        if (!current.canSave) return
        draftState.update { it.copy(isSaving = true, savedNotice = false) }
        viewModelScope.launch {
            val config = current.toConfig()
            store.save(config)
            draftState.update {
                it.copy(
                    isSaving = false,
                    hasSavedConfig = config.isConfigured,
                    savedNotice = true,
                )
            }
        }
    }

    fun removeKey() {
        viewModelScope.launch {
            store.clear()
            draftState.update {
                AiProviderSettingsUiState(
                    scheduledTasks = it.scheduledTasks,
                )
            }
        }
    }

    fun cancelScheduledTask(id: String) {
        viewModelScope.launch {
            taskScheduler.cancel(id)
        }
    }

    private fun AiProviderSettingsUiState.toConfig(): AiProviderConfig = AiProviderConfig(
        providerKind = preset.providerKind,
        presetId = preset.id,
        baseUrl = baseUrl.trim(),
        model = model.trim(),
        apiKey = apiKey.trim(),
        defaultChatMode = defaultChatMode,
    )

    companion object {
        fun factory(
            store: AiProviderStore,
            llmClient: LlmClient,
            taskScheduler: TaskScheduler,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AiProviderSettingsViewModel(
                    store = store,
                    llmClient = llmClient,
                    taskScheduler = taskScheduler,
                ) as T
        }
    }
}
