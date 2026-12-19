package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.data.fake.FakeScenario
import app.rafiq.data.fake.FakeScenarioRunner
import app.rafiq.data.fake.ScenarioRunnerState
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class FakeScenariosUiState(
    val useFakeServer: Boolean = true,
    val runnerState: ScenarioRunnerState = ScenarioRunnerState(),
    val taskCount: Int = 0,
    val approvalCount: Int = 0,
    val eventCount: Int = 0,
)

class FakeScenariosViewModel(
    private val settingsRepository: SettingsRepository,
    private val scenarioRunner: FakeScenarioRunner,
    database: RafiqDatabase,
) : ViewModel() {

    val uiState: StateFlow<FakeScenariosUiState> = combine(
        settingsRepository.settings,
        scenarioRunner.state,
        database.taskDao().observeCount(),
        database.approvalDao().observeCount(),
        database.eventDao().observeCount(),
    ) { settings, runnerState, tasks, approvals, events ->
        FakeScenariosUiState(
            useFakeServer = settings.useFakeServer,
            runnerState = runnerState,
            taskCount = tasks,
            approvalCount = approvals,
            eventCount = events,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = FakeScenariosUiState(),
    )

    fun setUseFakeServer(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setUseFakeServer(enabled)
        }
    }

    fun runScenario(scenario: FakeScenario) {
        if (!uiState.value.useFakeServer) return
        scenarioRunner.runAsync(scenario)
    }

    companion object {
        fun factory(
            settingsRepository: SettingsRepository,
            scenarioRunner: FakeScenarioRunner,
            database: RafiqDatabase,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                FakeScenariosViewModel(settingsRepository, scenarioRunner, database) as T
        }
    }
}
