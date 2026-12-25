package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.R
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.Decision
import app.rafiq.data.OfflineException
import app.rafiq.data.SyncRepository
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.SettingsRepository
import app.rafiq.ui.components.ApprovalDecisionCoordinator
import app.rafiq.ui.components.ApprovalOutcome
import app.rafiq.ui.components.DeviceAuthResult
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.toUiError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant

data class ApprovalsUiState(
    val isLoaded: Boolean = false,
    val pending: List<Approval> = emptyList(),
    val history: List<Approval> = emptyList(),
    val taskTitlesById: Map<String, String> = emptyMap(),
    val inFlightIds: Set<String> = emptySet(),
    val errorsById: Map<String, UiError> = emptyMap(),
    val confirmBeforeApprove: Boolean = true,
    val isRefreshing: Boolean = false,
    val refreshError: UiError? = null,
    val isOfflineRefresh: Boolean = false,
) {
    val isEmpty: Boolean
        get() = pending.isEmpty() && history.isEmpty()
}

private data class ApprovalsRefreshControls(
    val isRefreshing: Boolean = false,
    val refreshError: UiError? = null,
    val isOfflineRefresh: Boolean = false,
)

private data class ApprovalsStreamsBundle(
    val pending: List<Approval>,
    val history: List<Approval>,
    val taskTitlesById: Map<String, String>,
    val confirmBeforeApprove: Boolean,
)

class ApprovalsViewModel(
    approvalsRepository: ApprovalsRepository,
    tasksRepository: TasksRepository,
    settingsRepository: SettingsRepository,
    private val agentApi: AgentApi,
    private val syncRepository: SyncRepository,
    private val nowProvider: () -> Instant = { Instant.now() },
    clientDecisionIdGenerator: () -> String = { java.util.UUID.randomUUID().toString() },
) : ViewModel() {

    private val decisionCoordinator = ApprovalDecisionCoordinator(
        agentApi = agentApi,
        syncRepository = syncRepository,
        clientDecisionIdGenerator = clientDecisionIdGenerator,
    )
    private val controls = MutableStateFlow(ApprovalsRefreshControls())

    private val dataStreams = combine(
        approvalsRepository.observePending(),
        approvalsRepository.observeHistory(),
        tasksRepository.observeTasks().map { tasks -> tasks.associate { it.id to it.title } },
        settingsRepository.settings.map { it.confirmBeforeApprove },
    ) { pending, history, taskTitles, confirmBeforeApprove ->
        ApprovalsStreamsBundle(
            pending = pending,
            history = history,
            taskTitlesById = taskTitles,
            confirmBeforeApprove = confirmBeforeApprove,
        )
    }

    val uiState: StateFlow<ApprovalsUiState> = combine(
        dataStreams,
        decisionCoordinator.inFlightIds,
        decisionCoordinator.errorsById,
        controls,
    ) { bundle, inFlightIds, errorsById, ctrl ->
        ApprovalsUiState(
            isLoaded = true,
            pending = bundle.pending,
            history = bundle.history,
            taskTitlesById = bundle.taskTitlesById,
            inFlightIds = inFlightIds,
            errorsById = errorsById,
            confirmBeforeApprove = bundle.confirmBeforeApprove,
            isRefreshing = ctrl.isRefreshing,
            refreshError = ctrl.refreshError,
            isOfflineRefresh = ctrl.isOfflineRefresh,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ApprovalsUiState(isLoaded = false),
    )

    fun currentNow(): Instant = nowProvider()

    /** The user asked for a refresh, so being offline is reported instead of skipped quietly. */
    fun refresh() = refresh(failWhenOffline = true)

    private fun refresh(failWhenOffline: Boolean) {
        viewModelScope.launch {
            controls.value = controls.value.copy(
                isRefreshing = true,
                refreshError = null,
                isOfflineRefresh = false,
            )
            runCatching {
                syncRepository.refresh(failWhenOffline)
            }.onFailure { error ->
                controls.value = controls.value.copy(
                    refreshError = error.toUiError(R.string.error_refresh_approvals),
                    isOfflineRefresh = error is OfflineException,
                )
            }
            controls.value = controls.value.copy(isRefreshing = false)
        }
    }

    fun submitDecision(
        approval: Approval,
        decision: Decision,
        verifyDeviceLock: suspend () -> DeviceAuthResult,
        onOutcome: (ApprovalOutcome) -> Unit = {},
    ) {
        val confirmRequired = uiState.value.confirmBeforeApprove
        viewModelScope.launch {
            val outcome = decisionCoordinator.submitDecision(
                approval = approval,
                decision = decision,
                confirmBeforeApprove = confirmRequired,
                verifyDeviceLock = verifyDeviceLock,
            )
            if (outcome != null) {
                onOutcome(outcome)
            }
        }
    }

    companion object {
        fun factory(
            approvalsRepository: ApprovalsRepository,
            tasksRepository: TasksRepository,
            settingsRepository: SettingsRepository,
            agentApi: AgentApi,
            syncRepository: SyncRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ApprovalsViewModel(
                    approvalsRepository = approvalsRepository,
                    tasksRepository = tasksRepository,
                    settingsRepository = settingsRepository,
                    agentApi = agentApi,
                    syncRepository = syncRepository,
                ) as T
        }
    }
}
