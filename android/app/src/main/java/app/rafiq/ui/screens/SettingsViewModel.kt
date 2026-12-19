package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushRegistration
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.Session
import app.rafiq.data.SyncRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.domain.ai.AiProviderStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val appSettings: AppSettings = AppSettings(),
    val session: Session? = null,
    val isForgetting: Boolean = false,
    val devices: List<Device> = emptyList(),
    val isLoadingDevices: Boolean = false,
    val devicesError: String? = null,
    val devicePendingRevoke: Device? = null,
    val isRevokingDevice: Boolean = false,
    val pushState: PushState = PushState.Off,
    val pushError: String? = null,
    val isUpdatingPush: Boolean = false,
    val costs: List<CostDay> = emptyList(),
    val isLoadingCosts: Boolean = false,
    val costsError: String? = null,
) {
    val totalCostUsd: Double
        get() = costs.sumOf { it.totalUsd }
}

private data class SettingsLocalState(
    val isForgetting: Boolean = false,
    val devices: List<Device> = emptyList(),
    val isLoadingDevices: Boolean = false,
    val devicesError: String? = null,
    val devicePendingRevoke: Device? = null,
    val isRevokingDevice: Boolean = false,
    val pushError: String? = null,
    val isUpdatingPush: Boolean = false,
    val costs: List<CostDay> = emptyList(),
    val isLoadingCosts: Boolean = false,
    val costsError: String? = null,
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val sessionMonitor: SessionMonitor,
    private val syncRepository: SyncRepository,
    private val agentApi: AgentApi? = null,
    private val pushController: PushController? = null,
    private val aiProviderStore: AiProviderStore? = null,
) : ViewModel() {

    private val localState = MutableStateFlow(SettingsLocalState())
    private val fallbackPushState = MutableStateFlow<PushState>(PushState.Off)
    private val pushStateFlow: StateFlow<PushState> = pushController?.state ?: fallbackPushState

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        sessionMonitor.session,
        pushStateFlow,
        localState,
    ) { settings, session, pushState, local ->
        SettingsUiState(
            appSettings = settings,
            session = session,
            isForgetting = local.isForgetting,
            devices = local.devices,
            isLoadingDevices = local.isLoadingDevices,
            devicesError = local.devicesError,
            devicePendingRevoke = local.devicePendingRevoke,
            isRevokingDevice = local.isRevokingDevice,
            pushState = pushState,
            pushError = local.pushError,
            isUpdatingPush = local.isUpdatingPush,
            costs = local.costs,
            isLoadingCosts = local.isLoadingCosts,
            costsError = local.costsError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(
            session = sessionMonitor.session.value,
            pushState = pushStateFlow.value,
        ),
    )

    init {
        viewModelScope.launch {
            sessionMonitor.session
                .map { session -> session?.let { it.serverId to it.deviceId } }
                .distinctUntilChanged()
                .collect { key ->
                    if (key == null) {
                        localState.update {
                            it.copy(
                                devices = emptyList(),
                                isLoadingDevices = false,
                                devicesError = null,
                                devicePendingRevoke = null,
                                costs = emptyList(),
                                isLoadingCosts = false,
                                costsError = null,
                            )
                        }
                    } else if (agentApi != null) {
                        refreshDevices()
                        refreshCosts()
                    }
                }
        }
    }

    fun selectThemePreset(preset: ThemePreset) {
        viewModelScope.launch {
            settingsRepository.setThemePreset(preset)
        }
    }

    fun onLanguageSelected(language: AppLanguage) {
        viewModelScope.launch {
            settingsRepository.syncLanguageFromSystem(language)
        }
    }

    fun setUseFakeServer(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setUseFakeServer(enabled)
        }
    }

    fun setConfirmBeforeApprove(confirm: Boolean) {
        viewModelScope.launch {
            settingsRepository.setConfirmBeforeApprove(confirm)
        }
    }

    fun setReducedMotion(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setReducedMotion(enabled)
        }
    }

    fun refreshDevices() {
        val api = agentApi ?: return
        if (sessionMonitor.session.value == null) return
        viewModelScope.launch {
            localState.update { it.copy(isLoadingDevices = true, devicesError = null) }
            try {
                val list = api.devices()
                localState.update {
                    it.copy(
                        devices = list,
                        isLoadingDevices = false,
                        devicesError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isLoadingDevices = false,
                        devicesError = e.message?.takeIf(String::isNotBlank) ?: "error",
                    )
                }
            }
        }
    }

    fun requestRevokeDevice(device: Device) {
        if (device.id == sessionMonitor.session.value?.deviceId) return
        localState.update { it.copy(devicePendingRevoke = device, devicesError = null) }
    }

    fun dismissRevokeDevice() {
        if (localState.value.isRevokingDevice) return
        localState.update { it.copy(devicePendingRevoke = null) }
    }

    fun confirmRevokeDevice() {
        val api = agentApi ?: return
        val target = localState.value.devicePendingRevoke ?: return
        if (target.id == sessionMonitor.session.value?.deviceId) {
            localState.update { it.copy(devicePendingRevoke = null) }
            return
        }
        viewModelScope.launch {
            localState.update { it.copy(isRevokingDevice = true, devicesError = null) }
            try {
                api.revokeDevice(target.id)
                localState.update { state ->
                    state.copy(
                        devices = state.devices.filterNot { it.id == target.id },
                        devicePendingRevoke = null,
                        isRevokingDevice = false,
                        devicesError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isRevokingDevice = false,
                        devicePendingRevoke = null,
                        devicesError = e.message?.takeIf(String::isNotBlank) ?: "error",
                    )
                }
            }
        }
    }

    fun selectPushMode(mode: PushMode) {
        viewModelScope.launch {
            localState.update { it.copy(isUpdatingPush = true, pushError = null) }
            try {
                settingsRepository.setPushMode(mode)
                pushController?.use(mode)
                if (sessionMonitor.session.value != null && agentApi != null) {
                    val activeEndpoint = (pushStateFlow.value as? PushState.Active)?.endpoint
                    agentApi.registerPush(
                        PushRegistration(
                            mode = mode,
                            endpoint = activeEndpoint,
                        ),
                    )
                }
                localState.update { it.copy(isUpdatingPush = false, pushError = null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isUpdatingPush = false,
                        pushError = e.message?.takeIf(String::isNotBlank) ?: "error",
                    )
                }
            }
        }
    }

    fun refreshCosts() {
        val api = agentApi ?: return
        if (sessionMonitor.session.value == null) return
        viewModelScope.launch {
            localState.update { it.copy(isLoadingCosts = true, costsError = null) }
            try {
                val days = api.costs(days = COSTS_DAYS_WINDOW)
                localState.update {
                    it.copy(
                        costs = days,
                        isLoadingCosts = false,
                        costsError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isLoadingCosts = false,
                        costsError = e.message?.takeIf(String::isNotBlank) ?: "error",
                    )
                }
            }
        }
    }

    fun forgetServer(onForgotten: () -> Unit) {
        if (localState.value.isForgetting) return
        viewModelScope.launch {
            localState.update { it.copy(isForgetting = true) }
            try {
                syncRepository.clearCacheForReset()
                sessionMonitor.clear()
                aiProviderStore?.clear()
                onForgotten()
            } finally {
                localState.update { it.copy(isForgetting = false) }
            }
        }
    }

    companion object {
        const val COSTS_DAYS_WINDOW = 7

        fun factory(
            settingsRepository: SettingsRepository,
            sessionMonitor: SessionMonitor,
            syncRepository: SyncRepository,
            agentApi: AgentApi? = null,
            pushController: PushController? = null,
            aiProviderStore: AiProviderStore? = null,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SettingsViewModel(
                        settingsRepository = settingsRepository,
                        sessionMonitor = sessionMonitor,
                        syncRepository = syncRepository,
                        agentApi = agentApi,
                        pushController = pushController,
                        aiProviderStore = aiProviderStore,
                    ) as T
            }
    }
}
