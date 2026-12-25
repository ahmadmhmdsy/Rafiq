package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.schedule.TaskScheduler
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiModelInfo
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

sealed interface ModelListStatus {
    data object Idle : ModelListStatus
    data object Loading : ModelListStatus
    data class Loaded(val models: List<AiModelInfo>) : ModelListStatus
    data class Failure(val code: String, val message: String) : ModelListStatus
}

data class AiProviderSettingsUiState(
    val preset: AiProviderPreset = AiProviderPreset.OPENAI,
    val baseUrl: String = AiProviderPreset.OPENAI.defaultBaseUrl,
    val model: String = "",
    val apiKey: String = "",
    val defaultChatMode: ChatMode = ChatMode.COORDINATOR,
    val hasSavedConfig: Boolean = false,
    val isSaving: Boolean = false,
    val savedNotice: Boolean = false,
    val testStatus: ProviderTestStatus = ProviderTestStatus.Idle,
    val modelList: ModelListStatus = ModelListStatus.Idle,
    val scheduledTasks: List<ScheduledTaskEntity> = emptyList(),
) {
    val canSave: Boolean
        get() {
            val hasEndpoint = baseUrl.isNotBlank() && model.isNotBlank()
            val hasKeyIfNeeded = !preset.requiresApiKey || apiKey.isNotBlank()
            return hasEndpoint && hasKeyIfNeeded && !isSaving
        }

    val canLoadModels: Boolean
        get() = baseUrl.isNotBlank() && (!preset.requiresApiKey || apiKey.isNotBlank())

    /** The provider sent its list, and the model in the field isn't on it. */
    val isModelUnknown: Boolean
        get() = model.isNotBlank() &&
            modelList is ModelListStatus.Loaded &&
            modelList.models.isNotEmpty() &&
            modelList.models.none { it.id == model.trim() }
}

class AiProviderSettingsViewModel(
    private val store: AiProviderStore,
    private val llmClient: LlmClient,
    private val taskScheduler: TaskScheduler,
) : ViewModel() {

    private val draftState = MutableStateFlow(AiProviderSettingsUiState())
    private var savedConfig: AiProviderConfig? = null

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
                savedConfig = existing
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
            val keepModel = when (preset) {
                current.preset, AiProviderPreset.CUSTOM -> current.model
                // A model belongs to its provider, so bring back only the one saved for this provider.
                else -> savedConfig?.takeIf { it.presetId == preset.id }?.model.orEmpty()
            }
            current.copy(
                preset = preset,
                baseUrl = keepUrl,
                model = keepModel,
                testStatus = ProviderTestStatus.Idle,
                modelList = ModelListStatus.Idle,
                savedNotice = false,
            )
        }
    }

    fun onBaseUrlChange(value: String) {
        draftState.update {
            it.copy(
                baseUrl = value,
                testStatus = ProviderTestStatus.Idle,
                modelList = ModelListStatus.Idle,
                savedNotice = false,
            )
        }
    }

    fun onModelChange(value: String) {
        draftState.update { it.copy(model = value, testStatus = ProviderTestStatus.Idle, savedNotice = false) }
    }

    fun onApiKeyChange(value: String) {
        draftState.update {
            it.copy(
                apiKey = value,
                testStatus = ProviderTestStatus.Idle,
                modelList = ModelListStatus.Idle,
                savedNotice = false,
            )
        }
    }

    fun selectDefaultChatMode(mode: ChatMode) {
        draftState.update { it.copy(defaultChatMode = mode, savedNotice = false) }
    }

    fun consumeSavedNotice() {
        draftState.update { it.copy(savedNotice = false) }
    }

    /** Only on the user's tap, because it sends the key in the field to the address in the field. */
    fun loadModels() {
        val current = draftState.value
        if (!current.canLoadModels || current.modelList is ModelListStatus.Loading) return
        val config = current.toConfig()
        draftState.update { it.copy(modelList = ModelListStatus.Loading) }
        viewModelScope.launch {
            val status = llmClient.listModels(config).fold(
                onSuccess = { ModelListStatus.Loaded(it) },
                onFailure = { err ->
                    ModelListStatus.Failure(
                        code = (err as? AiException)?.code ?: "network_error",
                        message = err.message ?: "Could not load models",
                    )
                },
            )
            draftState.update { state ->
                // The provider or the key can have changed while the list was on its way.
                val latest = state.toConfig()
                val stillWanted = latest.presetId == config.presetId &&
                    latest.baseUrl == config.baseUrl &&
                    latest.apiKey == config.apiKey
                if (stillWanted) state.copy(modelList = status) else state
            }
        }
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
            savedConfig = config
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
            savedConfig = null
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
