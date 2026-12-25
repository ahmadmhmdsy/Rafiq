package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.R
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.core.contracts.RepoInfo
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.OfflineException
import app.rafiq.data.SyncRepository
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.isActivelyRunning
import app.rafiq.ui.components.isQueued
import app.rafiq.ui.components.isWithinLastDays
import app.rafiq.ui.components.toUiError
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant

data class NewTaskSheetState(
    val isOpen: Boolean = false,
    val title: String = "",
    val prompt: String = "",
    val agents: List<AgentInfo> = emptyList(),
    val repos: List<RepoInfo> = emptyList(),
    val selectedAgentId: String? = null,
    val selectedRepoId: String? = null,
    val isLoadingOptions: Boolean = false,
    val optionsError: UiError? = null,
    val isSubmitting: Boolean = false,
    val submitError: UiError? = null,
    val titleTouched: Boolean = false,
    val promptTouched: Boolean = false,
) {
    val titleError: Boolean
        get() = titleTouched && title.isBlank()

    val promptError: Boolean
        get() = promptTouched && prompt.isBlank()

    val showStartHint: Boolean
        get() = !isSubmitting && (title.isBlank() || prompt.isBlank())

    val canSubmit: Boolean
        get() = title.isNotBlank() &&
            prompt.isNotBlank() &&
            !selectedAgentId.isNullOrBlank() &&
            !selectedRepoId.isNullOrBlank() &&
            !isSubmitting &&
            !isLoadingOptions
}

enum class TaskFilter {
    ALL,
    NEEDS_YOU,
    WORKING,
    DONE,
}

data class TaskTreeNode(
    val parent: Task,
    val children: List<Task> = emptyList(),
) {
    val needsYouChildCount: Int
        get() = children.count { it.state == TaskState.NEEDS_YOU }

    val activeChildCount: Int
        get() = children.count { it.isActivelyRunning() }

    val queuedChildCount: Int
        get() = children.count { it.isQueued() }
}

data class TasksUiState(
    val needsYouNodes: List<TaskTreeNode> = emptyList(),
    val workingNodes: List<TaskTreeNode> = emptyList(),
    val queuedNodes: List<TaskTreeNode> = emptyList(),
    val blockedOrFailedNodes: List<TaskTreeNode> = emptyList(),
    val doneRecentNodes: List<TaskTreeNode> = emptyList(),
    val doneOlderNodes: List<TaskTreeNode> = emptyList(),
    val cancelledNodes: List<TaskTreeNode> = emptyList(),
    val expandedParentIds: Set<String> = emptySet(),
    val pendingApprovalTaskIds: Set<String> = emptySet(),
    val totalTaskCount: Int = 0,
    val selectedFilter: TaskFilter = TaskFilter.ALL,
    val showOlderDone: Boolean = false,
    val cancelledExpanded: Boolean = false,
    val isRefreshing: Boolean = false,
    val errorMessage: UiError? = null,
    val isOfflineRefresh: Boolean = false,
    val newTaskSheet: NewTaskSheetState = NewTaskSheetState(),
) {
    val needsYou: List<Task> get() = needsYouNodes.map { it.parent }
    val working: List<Task> get() = workingNodes.map { it.parent }
    val queued: List<Task> get() = queuedNodes.map { it.parent }
    val blockedOrFailed: List<Task> get() = blockedOrFailedNodes.map { it.parent }
    val doneRecent: List<Task> get() = doneRecentNodes.map { it.parent }
    val doneOlder: List<Task> get() = doneOlderNodes.map { it.parent }
    val cancelled: List<Task> get() = cancelledNodes.map { it.parent }

    val isEmpty: Boolean
        get() = totalTaskCount == 0

    val isFilteredEmpty: Boolean
        get() = totalTaskCount > 0 &&
            needsYouNodes.isEmpty() &&
            workingNodes.isEmpty() &&
            queuedNodes.isEmpty() &&
            blockedOrFailedNodes.isEmpty() &&
            doneRecentNodes.isEmpty() &&
            doneOlderNodes.isEmpty() &&
            cancelledNodes.isEmpty()
}

private data class TasksUiControls(
    val selectedFilter: TaskFilter = TaskFilter.ALL,
    val showOlderDone: Boolean = false,
    val cancelledExpanded: Boolean = false,
    val expandedParentIds: Set<String> = emptySet(),
    val isRefreshing: Boolean = false,
    val errorMessage: UiError? = null,
    val isOfflineRefresh: Boolean = false,
)

class TasksViewModel(
    private val tasksRepository: TasksRepository,
    private val approvalsRepository: ApprovalsRepository,
    private val syncRepository: SyncRepository,
    private val agentApi: AgentApi,
    private val nowProvider: () -> Instant = { Instant.now() },
) : ViewModel() {

    private val controls = MutableStateFlow(TasksUiControls(isRefreshing = true))
    private val newTaskSheet = MutableStateFlow(NewTaskSheetState())

    val uiState: StateFlow<TasksUiState> = combine(
        tasksRepository.observeTasks(),
        approvalsRepository.observePending(),
        controls,
        newTaskSheet,
    ) { tasks, pendingApprovals, ctrl, sheet ->
        val now = nowProvider()
        val filter = ctrl.selectedFilter

        val nodes = groupTasksIntoTree(tasks)
        val needsYouNodes = when (filter) {
            TaskFilter.ALL -> nodes.filter { it.parent.state == TaskState.NEEDS_YOU }
            TaskFilter.NEEDS_YOU -> nodes.filter {
                it.parent.state == TaskState.NEEDS_YOU || it.needsYouChildCount > 0
            }
            else -> emptyList()
        }
        val workingNodes = when (filter) {
            TaskFilter.ALL -> nodes.filter { it.parent.isActivelyRunning() }
            TaskFilter.WORKING -> nodes.filter {
                it.parent.isActivelyRunning() ||
                    (!it.parent.isQueued() && it.activeChildCount > 0)
            }
            else -> emptyList()
        }
        val queuedNodes = when (filter) {
            TaskFilter.ALL -> nodes.filter { it.parent.isQueued() }
            TaskFilter.WORKING -> nodes.filter {
                it.parent.isQueued() ||
                    (!it.parent.isActivelyRunning() && it.queuedChildCount > 0)
            }
            else -> emptyList()
        }
        val blockedOrFailedNodes = if (filter == TaskFilter.ALL) {
            nodes.filter {
                it.parent.state == TaskState.BLOCKED || it.parent.state == TaskState.FAILED
            }
        } else {
            emptyList()
        }
        val allDoneNodes = if (filter == TaskFilter.ALL || filter == TaskFilter.DONE) {
            nodes.filter { it.parent.state == TaskState.DONE }
        } else {
            emptyList()
        }
        val (doneRecentNodes, doneOlderNodes) = allDoneNodes.partition {
            isWithinLastDays(it.parent.updatedAt, RECENT_DONE_DAYS, now)
        }
        val cancelledNodes = if (filter == TaskFilter.ALL) {
            nodes.filter { it.parent.state == TaskState.CANCELLED }
        } else {
            emptyList()
        }

        TasksUiState(
            needsYouNodes = needsYouNodes,
            workingNodes = workingNodes,
            queuedNodes = queuedNodes,
            blockedOrFailedNodes = blockedOrFailedNodes,
            doneRecentNodes = doneRecentNodes,
            doneOlderNodes = doneOlderNodes,
            cancelledNodes = cancelledNodes,
            expandedParentIds = ctrl.expandedParentIds,
            pendingApprovalTaskIds = pendingApprovals.map { it.taskId }.toSet(),
            totalTaskCount = tasks.size,
            selectedFilter = filter,
            showOlderDone = ctrl.showOlderDone,
            cancelledExpanded = ctrl.cancelledExpanded,
            isRefreshing = ctrl.isRefreshing,
            errorMessage = ctrl.errorMessage,
            isOfflineRefresh = ctrl.isOfflineRefresh,
            newTaskSheet = sheet,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = TasksUiState(isRefreshing = true),
    )

    init {
        refresh(failWhenOffline = false)
    }

    /** The user asked for a refresh, so being offline is reported instead of skipped quietly. */
    fun refresh() = refresh(failWhenOffline = true)

    private fun refresh(failWhenOffline: Boolean) {
        viewModelScope.launch {
            controls.value = controls.value.copy(
                isRefreshing = true,
                errorMessage = null,
                isOfflineRefresh = false,
            )
            runCatching {
                syncRepository.refresh(failWhenOffline)
            }.onFailure { error ->
                controls.value = controls.value.copy(
                    errorMessage = error.toUiError(R.string.tasks_refresh_error),
                    isOfflineRefresh = error is OfflineException,
                )
            }
            controls.value = controls.value.copy(isRefreshing = false)
        }
    }

    fun selectFilter(filter: TaskFilter) {
        controls.value = controls.value.copy(selectedFilter = filter)
    }

    fun toggleShowOlderDone() {
        controls.value = controls.value.copy(showOlderDone = !controls.value.showOlderDone)
    }

    fun toggleCancelledExpanded() {
        controls.value = controls.value.copy(cancelledExpanded = !controls.value.cancelledExpanded)
    }

    fun toggleParentExpanded(parentId: String) {
        val current = controls.value.expandedParentIds
        val next = if (parentId in current) current - parentId else current + parentId
        controls.value = controls.value.copy(expandedParentIds = next)
    }

    fun openNewTaskSheet() {
        val current = newTaskSheet.value
        newTaskSheet.value = current.copy(isOpen = true, submitError = null)
        if (current.agents.isEmpty() || current.repos.isEmpty() || current.optionsError != null) {
            loadNewTaskOptions()
        }
    }

    fun closeNewTaskSheet() {
        newTaskSheet.value = newTaskSheet.value.copy(isOpen = false, submitError = null)
    }

    fun loadNewTaskOptions() {
        viewModelScope.launch {
            newTaskSheet.value = newTaskSheet.value.copy(
                isLoadingOptions = true,
                optionsError = null,
            )
            runCatching {
                coroutineScope {
                    val agentsDeferred = async { agentApi.agents() }
                    val reposDeferred = async { agentApi.repos() }
                    agentsDeferred.await() to reposDeferred.await()
                }
            }.onSuccess { (agents, repos) ->
                val current = newTaskSheet.value
                val validAgent = current.selectedAgentId
                    ?.takeIf { id -> agents.any { it.id == id && it.available } }
                    ?: agents.firstOrNull { it.available }?.id
                val validRepo = current.selectedRepoId
                    ?.takeIf { id -> repos.any { it.id == id } }
                    ?: repos.firstOrNull()?.id
                newTaskSheet.value = current.copy(
                    agents = agents,
                    repos = repos,
                    selectedAgentId = validAgent,
                    selectedRepoId = validRepo,
                    isLoadingOptions = false,
                    optionsError = null,
                )
            }.onFailure { error ->
                newTaskSheet.value = newTaskSheet.value.copy(
                    isLoadingOptions = false,
                    optionsError = error.toUiError(R.string.new_task_load_error),
                )
            }
        }
    }

    fun updateNewTaskTitle(title: String) {
        newTaskSheet.value = newTaskSheet.value.copy(
            title = title,
            titleTouched = true,
            submitError = null,
        )
    }

    fun markNewTaskTitleTouched() {
        if (!newTaskSheet.value.titleTouched) {
            newTaskSheet.value = newTaskSheet.value.copy(titleTouched = true)
        }
    }

    fun updateNewTaskPrompt(prompt: String) {
        newTaskSheet.value = newTaskSheet.value.copy(
            prompt = prompt,
            promptTouched = true,
            submitError = null,
        )
    }

    fun markNewTaskPromptTouched() {
        if (!newTaskSheet.value.promptTouched) {
            newTaskSheet.value = newTaskSheet.value.copy(promptTouched = true)
        }
    }

    fun selectNewTaskAgent(agentId: String) {
        val agent = newTaskSheet.value.agents.firstOrNull { it.id == agentId } ?: return
        if (!agent.available) return
        newTaskSheet.value = newTaskSheet.value.copy(selectedAgentId = agentId, submitError = null)
    }

    fun selectNewTaskRepo(repoId: String) {
        newTaskSheet.value = newTaskSheet.value.copy(selectedRepoId = repoId, submitError = null)
    }

    fun submitNewTask() {
        val sheet = newTaskSheet.value
        val agent = sheet.selectedAgentId ?: return
        val repo = sheet.selectedRepoId ?: return
        if (!sheet.canSubmit) return

        viewModelScope.launch {
            newTaskSheet.value = newTaskSheet.value.copy(isSubmitting = true, submitError = null)
            runCatching {
                agentApi.startTask(
                    NewTaskRequest(
                        title = sheet.title.trim(),
                        prompt = sheet.prompt.trim(),
                        agent = agent,
                        repo = repo,
                    ),
                )
                syncRepository.refresh()
            }.onSuccess {
                newTaskSheet.value = NewTaskSheetState(
                    agents = newTaskSheet.value.agents,
                    repos = newTaskSheet.value.repos,
                    selectedAgentId = newTaskSheet.value.agents.firstOrNull { it.available }?.id,
                    selectedRepoId = newTaskSheet.value.repos.firstOrNull()?.id,
                )
            }.onFailure { error ->
                newTaskSheet.value = newTaskSheet.value.copy(
                    isSubmitting = false,
                    submitError = error.toUiError(R.string.error_start_task),
                )
            }
        }
    }

    companion object {
        private const val RECENT_DONE_DAYS = 7L

        fun groupTasksIntoTree(tasks: List<Task>): List<TaskTreeNode> {
            val taskIds = tasks.map { it.id }.toSet()
            val childrenByParent = mutableMapOf<String, MutableList<Task>>()
            val roots = mutableListOf<Task>()

            for (task in tasks) {
                val parentId = task.parentTaskId
                if (!parentId.isNullOrBlank() && parentId != task.id && parentId in taskIds) {
                    childrenByParent.getOrPut(parentId) { mutableListOf() }.add(task)
                } else {
                    roots.add(task)
                }
            }

            return roots.map { root ->
                val children = childrenByParent[root.id]
                    ?.sortedBy { it.createdAt }
                    .orEmpty()
                TaskTreeNode(parent = root, children = children)
            }
        }

        fun factory(
            tasksRepository: TasksRepository,
            approvalsRepository: ApprovalsRepository,
            syncRepository: SyncRepository,
            agentApi: AgentApi,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TasksViewModel(
                    tasksRepository = tasksRepository,
                    approvalsRepository = approvalsRepository,
                    syncRepository = syncRepository,
                    agentApi = agentApi,
                ) as T
        }
    }
}
