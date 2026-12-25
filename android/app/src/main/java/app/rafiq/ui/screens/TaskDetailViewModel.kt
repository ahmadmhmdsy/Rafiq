package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.R
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ArtifactKind
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskArtifact
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TaskEventsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.ui.components.ApprovalDecisionCoordinator
import app.rafiq.ui.components.ApprovalOutcome
import app.rafiq.ui.components.DeviceAuthResult
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.toUiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

enum class TaskDetailTab {
    TIMELINE,
    SUB_AGENTS,
    FILES,
}

enum class TaskFilesFilter {
    ALL,
    DOCS,
    CODE,
    IMAGES,
}

data class TaskDetailUiState(
    val task: Task? = null,
    val parentTask: Task? = null,
    val subAgents: List<Task> = emptyList(),
    val selectedTab: TaskDetailTab = TaskDetailTab.TIMELINE,
    val artifacts: List<TaskArtifact> = emptyList(),
    val filesFilter: TaskFilesFilter = TaskFilesFilter.ALL,
    val isLoadingArtifacts: Boolean = false,
    val artifactsError: UiError? = null,
    val timeline: List<TimelineItem> = emptyList(),
    val hasPendingApproval: Boolean = false,
    val inFlightApprovalIds: Set<String> = emptySet(),
    val approvalErrorsById: Map<String, UiError> = emptyMap(),
    val confirmBeforeApprove: Boolean = true,
    val replyDraft: String = "",
    val isSendingReply: Boolean = false,
    val isRunningAction: Boolean = false,
    val showCancelConfirm: Boolean = false,
    val actionError: UiError? = null,
) {
    /** True once an agent has worked on this task. False while it is queued for the first time. */
    val hasRun: Boolean
        get() = timeline.any { item ->
            when (item) {
                is TimelineItem.PendingReply -> false
                is TimelineItem.StatusMilestone -> item.state != null && item.state != TaskState.WORKING
                else -> true
            }
        }

    val filteredArtifacts: List<TaskArtifact>
        get() = when (filesFilter) {
            TaskFilesFilter.ALL -> artifacts
            TaskFilesFilter.DOCS -> artifacts.filter { it.kind == ArtifactKind.MARKDOWN }
            TaskFilesFilter.CODE -> artifacts.filter { it.kind == ArtifactKind.CODE }
            TaskFilesFilter.IMAGES -> artifacts.filter {
                it.kind == ArtifactKind.IMAGE || it.kind == ArtifactKind.BINARY
            }
        }
}

private data class PendingReplyEntry(
    val id: String,
    val text: String,
    val createdAt: String,
    val baseLatestSeq: Long,
)

private data class TaskDetailControls(
    val selectedTab: TaskDetailTab = TaskDetailTab.TIMELINE,
    val filesFilter: TaskFilesFilter = TaskFilesFilter.ALL,
    val replyDraft: String = "",
    val isSendingReply: Boolean = false,
    val isRunningAction: Boolean = false,
    val showCancelConfirm: Boolean = false,
    val actionError: UiError? = null,
)

private data class ArtifactsFetchState(
    val items: List<TaskArtifact> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: UiError? = null,
    val hasLoaded: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class TaskDetailViewModel(
    private val taskId: String,
    tasksRepository: TasksRepository,
    taskEventsRepository: TaskEventsRepository,
    approvalsRepository: ApprovalsRepository,
    private val agentApi: AgentApi,
    private val syncRepository: SyncRepository,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    settingsRepository: SettingsRepository? = null,
    private val nowProvider: () -> Instant = { Instant.now() },
) : ViewModel() {

    private val controls = MutableStateFlow(TaskDetailControls())
    private val pendingReplies = MutableStateFlow<List<PendingReplyEntry>>(emptyList())
    private val artifactsState = MutableStateFlow(ArtifactsFetchState())
    private val backfilledEvents = MutableStateFlow<List<Event>>(emptyList())
    private val decisionCoordinator = ApprovalDecisionCoordinator(
        agentApi = agentApi,
        syncRepository = syncRepository,
    )

    @Volatile
    private var latestTaskEventSeq: Long = 0L

    private val taskFlow = tasksRepository.observeTask(taskId)
    private val parentTaskFlow = taskFlow
        .map { it?.parentTaskId }
        .flatMapLatest { parentId ->
            if (parentId.isNullOrBlank()) flowOf(null) else tasksRepository.observeTask(parentId)
        }
    private val subAgentsFlow = tasksRepository.observeChildren(taskId)

    private val mappedTimeline = combine(
        taskEventsRepository.observeEvents(taskId),
        backfilledEvents,
        approvalsRepository.observeForTask(taskId),
        pendingReplies,
    ) { storedEvents, remoteEvents, taskApprovals, pending ->
        // Room keeps only the newest events globally; the server still has everything for this
        // task, so merge its /events answer with the local rows by seq.
        val events = if (remoteEvents.isEmpty()) {
            storedEvents
        } else {
            (storedEvents + remoteEvents).distinctBy { it.seq }.sortedBy { it.seq }
        }
        val maxSeq = events.maxOfOrNull { it.seq } ?: 0L
        latestTaskEventSeq = maxSeq

        val activePending = pending.filter { maxSeq <= it.baseLatestSeq }
        if (activePending.size != pending.size) {
            pendingReplies.value = activePending
        }

        val approvalsById = taskApprovals.associateBy { it.id }
        val pendingItems = activePending.map {
            TimelineItem.PendingReply(
                key = "pending_${it.id}",
                text = it.text,
                ts = it.createdAt,
            )
        }
        val items = TaskTimelineMapper.map(
            events = events,
            approvalsById = approvalsById,
            pendingReplies = pendingItems,
        )
        items to taskApprovals.any { it.state == ApprovalState.PENDING }
    }.flowOn(computeDispatcher)

    private val approvalMeta = combine(
        decisionCoordinator.inFlightIds,
        decisionCoordinator.errorsById,
        (settingsRepository?.settings ?: flowOf(AppSettings())).map { it.confirmBeforeApprove },
    ) { inFlight, errors, confirmBeforeApprove ->
        Triple(inFlight, errors, confirmBeforeApprove)
    }

    private val relationMeta = combine(
        taskFlow,
        parentTaskFlow,
        subAgentsFlow,
        artifactsState,
    ) { task, parent, subAgents, artifacts ->
        RelationBundle(task, parent, subAgents, artifacts)
    }

    val uiState: StateFlow<TaskDetailUiState> = combine(
        relationMeta,
        mappedTimeline,
        controls,
        approvalMeta,
    ) { rel, (timeline, hasPendingApproval), ctrl, (inFlightIds, approvalErrors, confirm) ->
        val timelineArtifacts = timeline.filterIsInstance<TimelineItem.ArtifactChip>().map { chip ->
            TaskArtifact(
                path = chip.path,
                title = chip.title,
                kind = chip.kind,
                mimeType = chip.mimeType,
                sizeBytes = chip.sizeBytes,
                createdAt = chip.ts,
                agent = chip.agent,
            )
        }
        val mergedArtifacts = (rel.artifacts.items + timelineArtifacts).distinctBy { it.path }
        val effectiveTab = if (ctrl.selectedTab == TaskDetailTab.SUB_AGENTS && rel.subAgents.isEmpty()) {
            TaskDetailTab.TIMELINE
        } else {
            ctrl.selectedTab
        }
        TaskDetailUiState(
            task = rel.task,
            parentTask = rel.parent,
            subAgents = rel.subAgents,
            selectedTab = effectiveTab,
            artifacts = mergedArtifacts,
            filesFilter = ctrl.filesFilter,
            isLoadingArtifacts = rel.artifacts.isLoading,
            artifactsError = rel.artifacts.errorMessage,
            timeline = timeline,
            hasPendingApproval = hasPendingApproval,
            inFlightApprovalIds = inFlightIds,
            approvalErrorsById = approvalErrors,
            confirmBeforeApprove = confirm,
            replyDraft = ctrl.replyDraft,
            isSendingReply = ctrl.isSendingReply,
            isRunningAction = ctrl.isRunningAction,
            showCancelConfirm = ctrl.showCancelConfirm,
            actionError = ctrl.actionError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = TaskDetailUiState(),
    )

    init {
        refreshArtifacts(force = false)
        viewModelScope.launch {
            try {
                val remote = agentApi.taskEvents(taskId, since = 0)
                if (remote.isNotEmpty()) {
                    backfilledEvents.value = remote
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                // Offline or an older server: the Room cache remains the source of truth.
            }
        }
    }

    fun currentNow(): Instant = nowProvider()

    fun selectTab(tab: TaskDetailTab) {
        controls.value = controls.value.copy(selectedTab = tab)
        if (tab == TaskDetailTab.FILES && !artifactsState.value.hasLoaded) {
            refreshArtifacts(force = false)
        }
    }

    fun selectFilesFilter(filter: TaskFilesFilter) {
        controls.value = controls.value.copy(filesFilter = filter)
    }

    fun refreshArtifacts(force: Boolean = true) {
        if (artifactsState.value.isLoading) return
        if (!force && artifactsState.value.hasLoaded) return
        artifactsState.value = artifactsState.value.copy(isLoading = true, errorMessage = null)
        viewModelScope.launch {
            runCatching {
                agentApi.taskArtifacts(taskId)
            }.onSuccess { list ->
                artifactsState.value = ArtifactsFetchState(
                    items = list,
                    isLoading = false,
                    errorMessage = null,
                    hasLoaded = true,
                )
            }.onFailure { error ->
                artifactsState.value = artifactsState.value.copy(
                    isLoading = false,
                    errorMessage = error.toUiError(R.string.task_files_error),
                    hasLoaded = false,
                )
            }
        }
    }

    fun submitApprovalDecision(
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

    fun updateReplyDraft(text: String) {
        controls.value = controls.value.copy(replyDraft = text, actionError = null)
    }

    fun sendReply() {
        val text = controls.value.replyDraft.trim()
        if (text.isEmpty() || controls.value.isSendingReply) return
        controls.value = controls.value.copy(replyDraft = "")
        sendMessage(text) {
            if (controls.value.replyDraft.isBlank()) {
                controls.value = controls.value.copy(replyDraft = text)
            }
        }
    }

    /** Puts a stopped or failed task back to work. A reply being typed stays in its field. */
    fun continueTask(message: String) {
        if (controls.value.isSendingReply || controls.value.isRunningAction) return
        sendMessage(message)
    }

    private fun sendMessage(text: String, onNotSent: () -> Unit = {}) {
        val pendingId = UUID.randomUUID().toString()
        val entry = PendingReplyEntry(
            id = pendingId,
            text = text,
            createdAt = Instant.now().toString(),
            baseLatestSeq = latestTaskEventSeq,
        )
        pendingReplies.value = pendingReplies.value + entry
        controls.value = controls.value.copy(
            isSendingReply = true,
            actionError = null,
        )

        viewModelScope.launch {
            runCatching {
                agentApi.sendToTask(taskId, text)
            }.onSuccess {
                // The message is with the server now, so a failed refresh must not invite the
                // user to send it again. The event stream brings the new state anyway.
                runCatching { syncRepository.refresh() }
            }.onFailure { error ->
                pendingReplies.value = pendingReplies.value.filterNot { it.id == pendingId }
                onNotSent()
                controls.value = controls.value.copy(
                    actionError = error.toUiError(R.string.error_send_reply),
                )
            }
            controls.value = controls.value.copy(isSendingReply = false)
        }
    }

    fun requestCancelConfirmation() {
        controls.value = controls.value.copy(showCancelConfirm = true, actionError = null)
    }

    fun dismissCancelConfirmation() {
        controls.value = controls.value.copy(showCancelConfirm = false)
    }

    fun confirmCancelTask() {
        if (controls.value.isRunningAction) return
        controls.value = controls.value.copy(
            showCancelConfirm = false,
            isRunningAction = true,
            actionError = null,
        )
        viewModelScope.launch {
            runCatching {
                agentApi.cancelTask(taskId)
                syncRepository.refresh()
            }.onFailure { error ->
                controls.value = controls.value.copy(
                    actionError = error.toUiError(R.string.error_cancel_task),
                )
            }
            controls.value = controls.value.copy(isRunningAction = false)
        }
    }

    fun markDone() {
        if (controls.value.isRunningAction) return
        controls.value = controls.value.copy(isRunningAction = true, actionError = null)
        viewModelScope.launch {
            runCatching {
                agentApi.markDone(taskId)
                syncRepository.refresh()
            }.onFailure { error ->
                controls.value = controls.value.copy(
                    actionError = error.toUiError(R.string.error_mark_done),
                )
            }
            controls.value = controls.value.copy(isRunningAction = false)
        }
    }

    private data class RelationBundle(
        val task: Task?,
        val parent: Task?,
        val subAgents: List<Task>,
        val artifacts: ArtifactsFetchState,
    )

    companion object {
        fun factory(
            taskId: String,
            tasksRepository: TasksRepository,
            taskEventsRepository: TaskEventsRepository,
            approvalsRepository: ApprovalsRepository,
            agentApi: AgentApi,
            syncRepository: SyncRepository,
            settingsRepository: SettingsRepository? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TaskDetailViewModel(
                    taskId = taskId,
                    tasksRepository = tasksRepository,
                    taskEventsRepository = taskEventsRepository,
                    approvalsRepository = approvalsRepository,
                    agentApi = agentApi,
                    syncRepository = syncRepository,
                    settingsRepository = settingsRepository,
                ) as T
        }
    }
}
