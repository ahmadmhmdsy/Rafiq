package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.Session
import app.rafiq.data.RafiqLog
import app.rafiq.data.push.PushDelivery
import app.rafiq.data.push.PushDeliveryControl
import app.rafiq.data.SyncRepository
import app.rafiq.data.net.StayConnectedState
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.domain.ai.AiProviderStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
    val forgetRemoteError: String? = null,
    val devices: List<Device> = emptyList(),
    val isLoadingDevices: Boolean = false,
    val devicesError: String? = null,
    val devicePendingRevoke: Device? = null,
    val isRevokingDevice: Boolean = false,
    val pushState: PushState = PushState.Off,
    val pushDelivery: PushDelivery = PushDelivery(),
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
    val forgetRemoteError: String? = null,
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
    private val pushDelivery: PushDeliveryControl? = null,
    private val aiProviderStore: AiProviderStore? = null,
    private val cancelNotifications: () -> Unit = {},
    private val clearScheduledTasks: suspend () -> Unit = {},
    private val clearAssistantMessages: suspend () -> Unit = {},
    private val log: RafiqLog = RafiqLog(),
    val stayConnected: StateFlow<StayConnectedState> = MutableStateFlow(StayConnectedState()),
) : ViewModel() {

    private val localState = MutableStateFlow(SettingsLocalState())
    private val fallbackPushState = MutableStateFlow<PushState>(PushState.Off)
    private val pushStateFlow: StateFlow<PushState> = pushController?.state ?: fallbackPushState
    private val pushDeliveryFlow: StateFlow<PushDelivery> =
        pushDelivery?.delivery ?: MutableStateFlow(PushDelivery())
    private var costsLoadJob: Job? = null

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        sessionMonitor.session,
        pushStateFlow,
        pushDeliveryFlow,
        localState,
    ) { settings, session, pushState, delivery, local ->
        SettingsUiState(
            appSettings = settings,
            session = session,
            isForgetting = local.isForgetting,
            forgetRemoteError = local.forgetRemoteError,
            devices = local.devices,
            isLoadingDevices = local.isLoadingDevices,
            devicesError = local.devicesError,
            devicePendingRevoke = local.devicePendingRevoke,
            isRevokingDevice = local.isRevokingDevice,
            pushState = pushState,
            pushDelivery = delivery,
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
                                forgetRemoteError = null,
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

    fun setKeepConnectedInBackground(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setKeepConnectedInBackground(enabled)
        }
    }

    fun dismissBatteryHint() {
        viewModelScope.launch {
            settingsRepository.setBatteryHintShown(true)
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

    fun selectPushMode(mode: PushMode) = updatePush {
        // The controller owns server registration: NTFY registers only once the push service has
        // delivered an endpoint + Web Push keys, Telegram/None PUT their mode without one.
        settingsRepository.setPushMode(mode)
        pushController?.use(mode)
    }

    fun selectPushService(serviceId: String) = updatePush { pushDelivery?.useService(serviceId) }

    fun refreshPushDelivery() {
        viewModelScope.launch { pushDelivery?.refreshDelivery() }
    }

    private fun updatePush(update: suspend () -> Unit) {
        viewModelScope.launch {
            localState.update { it.copy(isUpdatingPush = true, pushError = null) }
            try {
                update()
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
        // Single-flight: ON_RESUME, the refresh button, and initial load can all ask
        // for the same window; one request is enough until it settles.
        if (costsLoadJob?.isActive == true) return
        costsLoadJob = viewModelScope.launch {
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
            } finally {
                localState.update { if (it.isLoadingCosts) it.copy(isLoadingCosts = false) else it }
            }
        }
    }

    /**
     * Forgets the server on this phone. The server-side revoke runs first so a failed
     * network call keeps the dialog open and lets the user retry or explicitly choose
     * local-only cleanup. 401/404 mean the device is already gone from the server.
     */
    fun forgetServer(onForgotten: () -> Unit) {
        if (localState.value.isForgetting) return
        val api = agentApi
        val session = sessionMonitor.session.value
        viewModelScope.launch {
            localState.update { it.copy(isForgetting = true, forgetRemoteError = null) }
            val remoteOutcome: String
            try {
                remoteOutcome = when {
                    session == null || session.deviceId.isBlank() -> "already_gone"
                    api == null -> throw IllegalStateException("No API available to revoke this device")
                    else -> revokeForForget(api, session.deviceId)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                val kind = forgetFailureKind(e)
                log.warn(TAG, "forget_server_remote_failed remote=unreachable error=" + kind)
                localState.update { it.copy(isForgetting = false, forgetRemoteError = kind) }
                return@launch
            }
            clearLocalForget {
                log.info(TAG, "forget_server_outcome remote=" + remoteOutcome + " local=cleared")
                onForgotten()
            }
        }
    }

    /**
     * Explicit user choice after the server could not be reached: clear local data and
     * notifications while leaving the server-side pairing untouched. Logged as a warning
     * because the phone may still be listed and its token may remain valid until revoked.
     */
    fun forgetServerLocally(onForgotten: () -> Unit) {
        if (localState.value.isForgetting) return
        viewModelScope.launch {
            localState.update { it.copy(isForgetting = true, forgetRemoteError = null) }
            clearLocalForget {
                log.warn(TAG, "forget_server_outcome remote=unreachable local=local_only")
                onForgotten()
            }
        }
    }

    fun clearForgetError() {
        localState.update { if (it.forgetRemoteError != null) it.copy(forgetRemoteError = null) else it }
    }

    private suspend fun revokeForForget(api: AgentApi, deviceId: String): String =
        try {
            api.revokeDevice(deviceId)
            "revoked"
        } catch (e: ApiException) {
            // 401/404: the server no longer accepts this token / device, so pairing is gone.
            if (e.httpStatus == 401 || e.httpStatus == 404) "already_gone" else throw e
        }

    private fun forgetFailureKind(e: Throwable): String =
        if (e is ApiException) e.code else "network"

    private suspend fun clearLocalForget(afterClear: () -> Unit) {
        try {
            // Each step is independent so one failure cannot leave a stale token or cache behind.
            val failures = mutableListOf<String>()
            // First, so nothing scheduled can start while the rest is being cleared.
            cleanupStep("schedules", failures) { clearScheduledTasks() }
            cleanupStep("push", failures) { pushController?.forgetServer() }
            cleanupStep("cache", failures) { syncRepository.clearCacheForReset() }
            cleanupStep("session", failures) { sessionMonitor.clear() }
            cleanupStep("ai", failures) { aiProviderStore?.clear() }
            cleanupStep("assistant", failures) { clearAssistantMessages() }
            // After the live connection has stopped, so no late alert or log line stays behind.
            cleanupStep("notifications", failures) { cancelNotifications() }
            cleanupStep("logs", failures) { log.deleteAll() }
            failures.forEach { log.warn(TAG, it) }
            localState.update { it.copy(isForgetting = false, forgetRemoteError = null) }
            afterClear()
        } finally {
            localState.update { it.copy(isForgetting = false) }
        }
    }

    /** Failures are collected and logged at the end, because one of the steps deletes the log. */
    private suspend fun cleanupStep(name: String, failures: MutableList<String>, block: suspend () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            failures.add("forget_cleanup_step_failed step=" + name + " error=" + e.javaClass.simpleName)
        }
    }

    companion object {
        const val COSTS_DAYS_WINDOW = 7

        private const val TAG = "SettingsViewModel"

        fun factory(
            settingsRepository: SettingsRepository,
            sessionMonitor: SessionMonitor,
            syncRepository: SyncRepository,
            agentApi: AgentApi? = null,
            pushController: PushController? = null,
            pushDelivery: PushDeliveryControl? = null,
            aiProviderStore: AiProviderStore? = null,
            cancelNotifications: () -> Unit = {},
            clearScheduledTasks: suspend () -> Unit = {},
            clearAssistantMessages: suspend () -> Unit = {},
            log: RafiqLog = RafiqLog(),
            stayConnected: StateFlow<StayConnectedState> = MutableStateFlow(StayConnectedState()),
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
                        pushDelivery = pushDelivery,
                        aiProviderStore = aiProviderStore,
                        cancelNotifications = cancelNotifications,
                        clearScheduledTasks = clearScheduledTasks,
                        clearAssistantMessages = clearAssistantMessages,
                        log = log,
                        stayConnected = stayConnected,
                    ) as T
            }
    }
}
