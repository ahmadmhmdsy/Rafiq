package app.rafiq.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.TaskState
import app.rafiq.domain.isStoppedOrFailed
import app.rafiq.ui.components.LocalDeviceLockAuthenticator
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.findFragmentActivity
import app.rafiq.ui.components.isQueued
import app.rafiq.ui.components.performConfirmHaptic
import app.rafiq.ui.components.stopReasonText
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The reply field may need a few frames to appear after its page comes back. */
private const val REPLY_FOCUS_FRAMES = 30

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskDetailScreen(
    viewModel: TaskDetailViewModel,
    onBack: () -> Unit,
    onOpenDiff: (String) -> Unit,
    onOpenApprovals: () -> Unit,
    modifier: Modifier = Modifier,
    focusReplyRequest: Boolean = false,
    onFocusReplyHandled: () -> Unit = {},
    focusApprovalId: String? = null,
    onFocusApprovalHandled: () -> Unit = {},
    onOpenTask: (String) -> Unit = {},
    onOpenFile: (String, String) -> Unit = { _, _ -> },
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    val task = uiState.task
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val deviceLockAuthenticator = LocalDeviceLockAuthenticator.current

    var now by remember(viewModel) { mutableStateOf(viewModel.currentNow()) }
    LaunchedEffect(viewModel) {
        while (true) {
            delay(15_000L)
            now = viewModel.currentNow()
        }
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val replyFocusRequester = remember { FocusRequester() }
    var forceShowReplyField by remember(task?.id) { mutableStateOf(false) }
    var previousItemCount by remember { mutableStateOf(0) }

    LaunchedEffect(focusReplyRequest, task?.id) {
        if (focusReplyRequest && task != null) {
            forceShowReplyField = true
            for (frame in 1..REPLY_FOCUS_FRAMES) {
                withFrameNanos { }
                if (runCatching { replyFocusRequester.requestFocus() }.isSuccess) break
            }
            onFocusReplyHandled()
        }
    }

    val isAtBottom by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) {
                true
            } else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    val approvalIndex = if (focusApprovalId == null) {
        -1
    } else {
        uiState.timeline.indexOfFirst { it is TimelineItem.ApprovalCard && it.approvalId == focusApprovalId }
    }
    LaunchedEffect(focusApprovalId, approvalIndex) {
        if (approvalIndex >= 0) {
            viewModel.selectTab(TaskDetailTab.TIMELINE)
            listState.scrollToItem(approvalIndex)
            onFocusApprovalHandled()
        }
    }

    LaunchedEffect(uiState.timeline.size) {
        val count = uiState.timeline.size
        // Opened from an approval's alert: its card comes into view instead of the end.
        if (approvalIndex < 0 && count > 0 && (previousItemCount == 0 || (count > previousItemCount && isAtBottom))) {
            listState.animateScrollToItem(count - 1)
        }
        previousItemCount = count
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .testTag("task_detail_screen"),
        containerColor = tokens.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = task?.title ?: stringResource(R.string.tasks_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("task_detail_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.task_detail_back_cd),
                            tint = tokens.text,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = tokens.background,
                    titleContentColor = tokens.text,
                ),
            )
        },
        bottomBar = {
            if (task != null) {
                val continueMessage = stringResource(R.string.task_detail_continue_message, task.title)
                TaskDetailActionBar(
                    state = task.state,
                    stopReason = task.stopReasonText(),
                    // Without a branch the server never made the task's folder and refuses messages.
                    hasBranch = !task.branch.isNullOrBlank(),
                    canViewChanges = !task.branch.isNullOrBlank() && (!task.isQueued() || uiState.hasRun),
                    replyDraft = uiState.replyDraft,
                    isSendingReply = uiState.isSendingReply,
                    isRunningAction = uiState.isRunningAction,
                    actionError = uiState.actionError,
                    forceShowReplyField = forceShowReplyField,
                    replyFocusRequester = replyFocusRequester,
                    onCancelClick = viewModel::requestCancelConfirmation,
                    onViewChangesClick = { onOpenDiff(task.id) },
                    onReplyActionClick = {
                        scope.launch {
                            replyFocusRequester.requestFocus()
                        }
                    },
                    onMarkDoneClick = viewModel::markDone,
                    onContinueClick = { viewModel.continueTask(continueMessage) },
                    onReplyDraftChange = viewModel::updateReplyDraft,
                    onSendReply = viewModel::sendReply,
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (task == null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.task_detail_not_found),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.mutedText,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 600.dp),
                ) {
                    val parentTask = uiState.parentTask
                    if (parentTask != null) {
                        ParentBreadcrumbChip(
                            parentTask = parentTask,
                            onClick = { onOpenTask(parentTask.id) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }

                    TaskDetailHeader(
                        task = task,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )

                    TaskDetailSubTabBar(
                        selectedTab = uiState.selectedTab,
                        subAgentCount = uiState.subAgents.size,
                        fileCount = uiState.artifacts.size,
                        onSelectTab = viewModel::selectTab,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )

                    when (uiState.selectedTab) {
                        TaskDetailTab.TIMELINE -> {
                            if (uiState.timeline.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = stringResource(R.string.task_detail_timeline_empty),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = tokens.mutedText,
                                    )
                                }
                            } else {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .testTag("task_detail_timeline"),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    items(
                                        items = uiState.timeline,
                                        key = { it.key },
                                    ) { item ->
                                        TimelineItemRow(
                                            item = item,
                                            taskTitle = task.title,
                                            inFlightApprovalIds = uiState.inFlightApprovalIds,
                                            approvalErrorsById = uiState.approvalErrorsById,
                                            now = now,
                                            onApprovalDecision = { approval, decision ->
                                                val authTitle = context.getString(R.string.approval_auth_title)
                                                val authSubtitle = context.getString(
                                                    R.string.approval_auth_subtitle,
                                                    approval.title,
                                                )
                                                viewModel.submitApprovalDecision(
                                                    approval = approval,
                                                    decision = decision,
                                                    verifyDeviceLock = {
                                                        deviceLockAuthenticator.authenticate(
                                                            activity = activity,
                                                            title = authTitle,
                                                            subtitle = authSubtitle,
                                                        )
                                                    },
                                                )
                                            },
                                            onOpenApprovals = onOpenApprovals,
                                            onOpenFile = { path -> onOpenFile(task.id, path) },
                                        )
                                    }
                                }
                            }
                        }

                        TaskDetailTab.SUB_AGENTS -> {
                            SubAgentsListSection(
                                subAgents = uiState.subAgents,
                                artifacts = uiState.artifacts,
                                now = now,
                                onOpenTask = onOpenTask,
                                onOpenFile = { path -> onOpenFile(task.id, path) },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        TaskDetailTab.FILES -> {
                            TaskFilesSection(
                                allArtifacts = uiState.artifacts,
                                filteredArtifacts = uiState.filteredArtifacts,
                                selectedFilter = uiState.filesFilter,
                                isLoading = uiState.isLoadingArtifacts,
                                errorMessage = uiState.artifactsError,
                                now = now,
                                onSelectFilter = viewModel::selectFilesFilter,
                                onRetry = { viewModel.refreshArtifacts(force = true) },
                                onOpenFile = { path -> onOpenFile(task.id, path) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    if (uiState.showCancelConfirm) {
        // A queued task has no agent yet, so "stop the running agent" would be wrong.
        val isQueued = uiState.task?.isQueued() == true
        val isStopped = uiState.task?.state?.isStoppedOrFailed() == true
        AlertDialog(
            onDismissRequest = viewModel::dismissCancelConfirmation,
            containerColor = tokens.surface,
            titleContentColor = tokens.text,
            textContentColor = tokens.mutedText,
            title = {
                Text(text = stringResource(R.string.task_detail_cancel_dialog_title))
            },
            text = {
                Text(
                    text = stringResource(
                        when {
                            isQueued -> R.string.task_detail_cancel_dialog_body_queued
                            isStopped -> R.string.task_detail_cancel_dialog_body_stopped
                            else -> R.string.task_detail_cancel_dialog_body
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmCancelTask,
                    colors = ButtonDefaults.textButtonColors(contentColor = tokens.danger),
                    modifier = Modifier.testTag("task_detail_cancel_confirm"),
                ) {
                    Text(stringResource(R.string.task_detail_cancel_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissCancelConfirmation,
                    colors = ButtonDefaults.textButtonColors(contentColor = tokens.primary),
                ) {
                    Text(
                        stringResource(
                            when {
                                isQueued -> R.string.task_detail_cancel_dismiss_queued
                                isStopped -> R.string.task_detail_cancel_dismiss_stopped
                                else -> R.string.task_detail_cancel_dismiss
                            },
                        ),
                    )
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskDetailActionBar(
    state: TaskState,
    stopReason: String?,
    hasBranch: Boolean,
    canViewChanges: Boolean,
    replyDraft: String,
    isSendingReply: Boolean,
    isRunningAction: Boolean,
    actionError: UiError?,
    forceShowReplyField: Boolean,
    replyFocusRequester: FocusRequester,
    onCancelClick: () -> Unit,
    onViewChangesClick: () -> Unit,
    onReplyActionClick: () -> Unit,
    onMarkDoneClick: () -> Unit,
    onContinueClick: () -> Unit,
    onReplyDraftChange: (String) -> Unit,
    onSendReply: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val view = LocalView.current
    // The server refuses every message to a cancelled task.
    val showReplyField = state != TaskState.CANCELLED && (
        forceShowReplyField ||
            state == TaskState.NEEDS_YOU ||
            state == TaskState.DONE ||
            (state.isStoppedOrFailed() && hasBranch)
        )

    if (state == TaskState.CANCELLED && actionError == null && !canViewChanges) {
        return
    }

    Surface(
        color = tokens.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (actionError != null) {
                    Text(
                        text = actionError.text(),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.danger,
                    )
                }

                when (state) {
                    TaskState.WORKING -> {
                        if (canViewChanges) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ViewChangesButton(onClick = onViewChangesClick, enabled = !isRunningAction)
                                CancelTaskButton(onClick = onCancelClick, enabled = !isRunningAction)
                            }
                        } else {
                            CancelTaskButton(
                                onClick = onCancelClick,
                                enabled = !isRunningAction,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    TaskState.NEEDS_YOU -> {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ViewChangesButton(onClick = onViewChangesClick, enabled = !isRunningAction)
                            ReplyActionButton(onClick = onReplyActionClick, enabled = !isRunningAction)

                            Button(
                                onClick = {
                                    view.performConfirmHaptic()
                                    onMarkDoneClick()
                                },
                                enabled = !isRunningAction,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = tokens.primary,
                                    contentColor = tokens.onPrimary,
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("task_detail_mark_done_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.task_detail_action_mark_done))
                            }
                        }
                    }

                    TaskState.BLOCKED, TaskState.FAILED -> {
                        // While typing, a small screen has no room for the reason as well.
                        if (stopReason != null && !WindowInsets.isImeVisible) {
                            StopReasonBanner(
                                label = stringResource(
                                    if (state == TaskState.FAILED) {
                                        R.string.task_state_failed
                                    } else {
                                        R.string.task_detail_blocked_label
                                    },
                                ),
                                reason = stopReason,
                            )
                        }
                        if (!hasBranch) {
                            Text(
                                text = stringResource(R.string.task_detail_never_started),
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.mutedText,
                                modifier = Modifier.testTag("task_detail_never_started"),
                            )
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (hasBranch) {
                                Button(
                                    onClick = {
                                        view.performConfirmHaptic()
                                        onContinueClick()
                                    },
                                    enabled = !isRunningAction && !isSendingReply,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = tokens.primary,
                                        contentColor = tokens.onPrimary,
                                    ),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("task_detail_continue_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.task_detail_action_continue))
                                }
                                ReplyActionButton(onClick = onReplyActionClick, enabled = !isRunningAction)
                                ViewChangesButton(onClick = onViewChangesClick, enabled = !isRunningAction)
                            }
                            CancelTaskButton(onClick = onCancelClick, enabled = !isRunningAction)
                        }
                    }

                    TaskState.DONE, TaskState.CANCELLED -> {
                        if (canViewChanges) {
                            ViewChangesButton(onClick = onViewChangesClick, enabled = !isRunningAction)
                        }
                    }
                }

                if (showReplyField) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = replyDraft,
                            onValueChange = onReplyDraftChange,
                            placeholder = {
                                Text(stringResource(R.string.task_detail_reply_placeholder))
                            },
                            maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = tokens.text,
                                unfocusedTextColor = tokens.text,
                                focusedBorderColor = tokens.primary,
                                unfocusedBorderColor = tokens.borderStrong,
                                cursorColor = tokens.primary,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(replyFocusRequester)
                                .testTag("task_detail_reply_input"),
                        )

                        IconButton(
                            onClick = onSendReply,
                            enabled = replyDraft.isNotBlank() && !isSendingReply,
                            modifier = Modifier.testTag("task_detail_send_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.task_detail_send_cd),
                                tint = if (replyDraft.isNotBlank() && !isSendingReply) {
                                    tokens.primary
                                } else {
                                    tokens.mutedText
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewChangesButton(onClick: () -> Unit, enabled: Boolean) {
    val tokens = RafiqTheme.tokens
    ActionBarButton(
        icon = Icons.Outlined.Code,
        label = stringResource(R.string.task_detail_action_view_changes),
        contentColor = tokens.text,
        borderColor = tokens.borderStrong,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.testTag("task_detail_view_changes_button"),
    )
}

@Composable
private fun ReplyActionButton(onClick: () -> Unit, enabled: Boolean) {
    val tokens = RafiqTheme.tokens
    ActionBarButton(
        icon = Icons.AutoMirrored.Outlined.Reply,
        label = stringResource(R.string.task_detail_action_reply),
        contentColor = tokens.primary,
        borderColor = tokens.borderStrong,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.testTag("task_detail_reply_action_button"),
    )
}

@Composable
private fun CancelTaskButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    val tokens = RafiqTheme.tokens
    ActionBarButton(
        icon = Icons.Outlined.Close,
        label = stringResource(R.string.task_detail_action_cancel),
        contentColor = tokens.danger,
        borderColor = tokens.danger,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.testTag("task_detail_cancel_button"),
    )
}

@Composable
private fun ActionBarButton(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = contentColor),
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(label)
    }
}
