package app.rafiq.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.ui.components.BidiDirectionBlock
import app.rafiq.ui.components.BreathingStatusDot
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.RotatingChevron
import app.rafiq.ui.components.displayLabelRes
import app.rafiq.ui.components.displayStateStyle
import app.rafiq.ui.components.isActivelyRunning
import app.rafiq.ui.components.isQueued
import app.rafiq.ui.components.needsYouReasonLabelRes
import app.rafiq.ui.components.parseIsoInstantOrNull
import app.rafiq.ui.components.rafiqAccentStripe
import app.rafiq.ui.components.rafiqPressScale
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.components.relativeTimeLabel
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import app.rafiq.ui.theme.titleDecorationFor
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    viewModel: TasksViewModel,
    onTaskClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    selectedTaskId: String? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    val reducedMotion = LocalReducedMotion.current
    val listState = rememberLazyListState()

    val hasWorkingTasks = uiState.working.isNotEmpty()
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(hasWorkingTasks) {
        if (!hasWorkingTasks) return@LaunchedEffect
        now = Instant.now()
        while (true) {
            delay(RafiqMotionTokens.ELAPSED_TICK_MS)
            now = Instant.now()
        }
    }

    val fabExpanded by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 40
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("tasks_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = RafiqDimens.MaxContentWidth)
                .testTag("tasks_pull_refresh"),
        ) {
            val isEmptyScreen = uiState.isEmpty && !uiState.isRefreshing
            AnimatedContent(
                targetState = isEmptyScreen,
                transitionSpec = {
                    val enterMs = if (reducedMotion) 0 else RafiqMotionTokens.STANDARD_FADE_MS
                    val exitMs = if (reducedMotion) 0 else RafiqMotionTokens.EXIT_FADE_MS
                    fadeIn(tween(enterMs)) togetherWith fadeOut(tween(exitMs))
                },
                label = "tasks_empty_vs_list",
            ) { showEmpty ->
                if (showEmpty) {
                    EmptyTabPlaceholder(
                        icon = Icons.Outlined.Terminal,
                        title = stringResource(R.string.tasks_empty_title),
                        subtitle = stringResource(R.string.tasks_empty_subtitle),
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("tasks_list"),
                        contentPadding = PaddingValues(
                            start = RafiqDimens.ScreenPaddingH,
                            end = RafiqDimens.ScreenPaddingH,
                            top = 8.dp,
                            bottom = 88.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(RafiqDimens.CardGap),
                    ) {
                        if (
                            uiState.needsYou.isNotEmpty() ||
                            uiState.working.isNotEmpty() ||
                            uiState.queued.isNotEmpty()
                        ) {
                            item(key = "tasks_summary_strip") {
                                TasksSummaryStrip(
                                    needsYouCount = uiState.needsYou.size,
                                    workingCount = uiState.working.size,
                                    queuedCount = uiState.queued.size,
                                )
                            }
                        }

                        if (uiState.totalTaskCount > 0) {
                            item(key = "tasks_filter_bar") {
                                TaskFilterRow(
                                    selected = uiState.selectedFilter,
                                    onSelect = viewModel::selectFilter,
                                )
                            }
                        }

                        if (uiState.errorMessage != null) {
                            item(key = "error_banner") {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = tokens.dangerContainer,
                                    modifier = Modifier.rafiqTopSheen(tokens.sheen),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = RafiqDimens.CardPaddingCompact, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = if (uiState.isOfflineRefresh) {
                                            stringResource(R.string.refresh_offline)
                                        } else {
                                            uiState.errorMessage?.text().orEmpty()
                                        },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = tokens.danger,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = viewModel::refresh,
                                            modifier = Modifier.defaultMinSize(minHeight = RafiqDimens.MinTouchTarget),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.new_task_retry),
                                                color = tokens.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (uiState.isFilteredEmpty) {
                            item(key = "filtered_empty") {
                                Text(
                                    text = stringResource(R.string.tasks_filter_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.mutedText,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 32.dp)
                                        .testTag("tasks_filter_empty"),
                                )
                            }
                        }

                        if (uiState.needsYouNodes.isNotEmpty()) {
                            item(key = "header_needs_you") {
                                TaskSectionHeader(
                                    title = stringResource(R.string.tasks_section_needs_you),
                                    count = uiState.needsYouNodes.size,
                                    accentColor = tokens.warning,
                                    testTag = "tasks_section_needs_you",
                                )
                            }
                            items(uiState.needsYouNodes, key = { it.parent.id }) { node ->
                                TaskTreeGroup(
                                    node = node,
                                    isExpanded = node.parent.id in uiState.expandedParentIds,
                                    pendingApprovalTaskIds = uiState.pendingApprovalTaskIds,
                                    selectedTaskId = selectedTaskId,
                                    now = now,
                                    onTaskClick = onTaskClick,
                                    onToggleExpand = { viewModel.toggleParentExpanded(node.parent.id) },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }

                        if (uiState.workingNodes.isNotEmpty()) {
                            item(key = "header_working") {
                                TaskSectionHeader(
                                    title = stringResource(R.string.tasks_section_working),
                                    count = uiState.workingNodes.size,
                                    accentColor = tokens.primary,
                                    testTag = "tasks_section_working",
                                )
                            }
                            items(uiState.workingNodes, key = { it.parent.id }) { node ->
                                TaskTreeGroup(
                                    node = node,
                                    isExpanded = node.parent.id in uiState.expandedParentIds,
                                    pendingApprovalTaskIds = uiState.pendingApprovalTaskIds,
                                    selectedTaskId = selectedTaskId,
                                    now = now,
                                    onTaskClick = onTaskClick,
                                    onToggleExpand = { viewModel.toggleParentExpanded(node.parent.id) },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }

                        if (uiState.queuedNodes.isNotEmpty()) {
                            item(key = "header_queued") {
                                TaskSectionHeader(
                                    title = stringResource(R.string.tasks_section_queued),
                                    count = uiState.queuedNodes.size,
                                    accentColor = tokens.mutedText,
                                    testTag = "tasks_section_queued",
                                )
                            }
                            items(uiState.queuedNodes, key = { it.parent.id }) { node ->
                                TaskTreeGroup(
                                    node = node,
                                    isExpanded = node.parent.id in uiState.expandedParentIds,
                                    pendingApprovalTaskIds = uiState.pendingApprovalTaskIds,
                                    selectedTaskId = selectedTaskId,
                                    now = now,
                                    onTaskClick = onTaskClick,
                                    onToggleExpand = { viewModel.toggleParentExpanded(node.parent.id) },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }

                        if (uiState.blockedOrFailedNodes.isNotEmpty()) {
                            item(key = "header_blocked_failed") {
                                TaskSectionHeader(
                                    title = stringResource(R.string.tasks_section_blocked_failed),
                                    count = uiState.blockedOrFailedNodes.size,
                                    accentColor = tokens.danger,
                                    testTag = "tasks_section_blocked_failed",
                                )
                            }
                            items(uiState.blockedOrFailedNodes, key = { it.parent.id }) { node ->
                                TaskTreeGroup(
                                    node = node,
                                    isExpanded = node.parent.id in uiState.expandedParentIds,
                                    pendingApprovalTaskIds = uiState.pendingApprovalTaskIds,
                                    selectedTaskId = selectedTaskId,
                                    now = now,
                                    onTaskClick = onTaskClick,
                                    onToggleExpand = { viewModel.toggleParentExpanded(node.parent.id) },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }

                        if (uiState.doneRecentNodes.isNotEmpty() || uiState.doneOlderNodes.isNotEmpty()) {
                            item(key = "header_done") {
                                TaskSectionHeader(
                                    title = stringResource(R.string.tasks_section_done),
                                    count = uiState.doneRecentNodes.size + uiState.doneOlderNodes.size,
                                    accentColor = tokens.mutedText,
                                    testTag = "tasks_section_done",
                                )
                            }
                            items(uiState.doneRecentNodes, key = { it.parent.id }) { node ->
                                TaskTreeGroup(
                                    node = node,
                                    isExpanded = node.parent.id in uiState.expandedParentIds,
                                    pendingApprovalTaskIds = uiState.pendingApprovalTaskIds,
                                    selectedTaskId = selectedTaskId,
                                    now = now,
                                    onTaskClick = onTaskClick,
                                    onToggleExpand = { viewModel.toggleParentExpanded(node.parent.id) },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                            if (uiState.showOlderDone) {
                                items(uiState.doneOlderNodes, key = { it.parent.id }) { node ->
                                    TaskTreeGroup(
                                        node = node,
                                        isExpanded = node.parent.id in uiState.expandedParentIds,
                                        pendingApprovalTaskIds = uiState.pendingApprovalTaskIds,
                                        selectedTaskId = selectedTaskId,
                                        now = now,
                                        onTaskClick = onTaskClick,
                                        onToggleExpand = { viewModel.toggleParentExpanded(node.parent.id) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                            if (uiState.doneOlderNodes.isNotEmpty()) {
                                item(key = "done_show_older") {
                                    OutlinedButton(
                                        onClick = viewModel::toggleShowOlderDone,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                            .testTag("tasks_show_older_button"),
                                        border = BorderStroke(1.dp, tokens.borderStrong),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = tokens.primary,
                                        ),
                                    ) {
                                        Text(
                                            text = if (uiState.showOlderDone) {
                                                stringResource(R.string.tasks_hide_older)
                                            } else {
                                                stringResource(
                                                    R.string.tasks_show_older,
                                                    uiState.doneOlderNodes.size,
                                                )
                                            },
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }
                            }
                        }

                        if (uiState.cancelledNodes.isNotEmpty()) {
                            item(key = "header_cancelled") {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = tokens.surfaceElevated,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable(onClick = viewModel::toggleCancelledExpanded)
                                        .testTag("tasks_section_cancelled"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = RafiqDimens.CardPadding, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.tasks_section_cancelled_count,
                                                uiState.cancelledNodes.size,
                                            ),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = tokens.mutedText,
                                        )
                                        RotatingChevron(
                                            expanded = uiState.cancelledExpanded,
                                            tint = tokens.mutedText,
                                            modifier = Modifier.size(RafiqDimens.IconStandard),
                                        )
                                    }
                                }
                            }
                            if (uiState.cancelledExpanded) {
                                items(uiState.cancelledNodes, key = { it.parent.id }) { node ->
                                    TaskTreeGroup(
                                        node = node,
                                        isExpanded = node.parent.id in uiState.expandedParentIds,
                                        pendingApprovalTaskIds = uiState.pendingApprovalTaskIds,
                                        selectedTaskId = selectedTaskId,
                                        now = now,
                                        onTaskClick = onTaskClick,
                                        onToggleExpand = { viewModel.toggleParentExpanded(node.parent.id) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val fabInteraction = remember { MutableInteractionSource() }
        ExtendedFloatingActionButton(
            onClick = viewModel::openNewTaskSheet,
            expanded = fabExpanded,
            interactionSource = fabInteraction,
            containerColor = tokens.primary,
            contentColor = tokens.onPrimary,
            icon = {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = if (!fabExpanded) stringResource(R.string.tasks_new_task_fab) else null,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.tasks_new_task_fab),
                    style = MaterialTheme.typography.labelLarge,
                )
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(RafiqDimens.ScreenPaddingH)
                .rafiqPressScale(fabInteraction)
                .testTag("new_task_fab"),
        )
    }

    if (uiState.newTaskSheet.isOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = viewModel::closeNewTaskSheet,
            sheetState = sheetState,
            containerColor = tokens.surface,
            contentColor = tokens.text,
            modifier = Modifier.testTag("new_task_sheet"),
        ) {
            NewTaskSheetContent(
                state = uiState.newTaskSheet,
                onTitleChange = viewModel::updateNewTaskTitle,
                onTitleTouched = viewModel::markNewTaskTitleTouched,
                onPromptChange = viewModel::updateNewTaskPrompt,
                onPromptTouched = viewModel::markNewTaskPromptTouched,
                onSelectAgent = viewModel::selectNewTaskAgent,
                onSelectRepo = viewModel::selectNewTaskRepo,
                onRetryOptions = viewModel::loadNewTaskOptions,
                onSubmit = viewModel::submitNewTask,
                onDismiss = viewModel::closeNewTaskSheet,
            )
        }
    }
}

@Composable
private fun TasksSummaryStrip(
    needsYouCount: Int,
    workingCount: Int,
    queuedCount: Int,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tasks_summary_strip"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (needsYouCount > 0) {
            Surface(
                shape = CircleShape,
                color = tokens.warningContainer,
                border = BorderStroke(1.dp, tokens.warning.copy(alpha = 0.35f)),
                modifier = Modifier.testTag("tasks_summary_needs_you_chip"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BreathingStatusDot(
                        color = tokens.warning,
                        size = RafiqDimens.StatusDotSmall,
                        active = false,
                    )
                    Text(
                        text = pluralStringResource(R.plurals.tasks_summary_needs_you, needsYouCount, needsYouCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.onWarningContainer,
                    )
                }
            }
        }
        if (workingCount > 0) {
            Surface(
                shape = CircleShape,
                color = tokens.primaryContainer,
                border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.35f)),
                modifier = Modifier.testTag("tasks_summary_working_chip"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BreathingStatusDot(
                        color = tokens.primary,
                        size = RafiqDimens.StatusDotSmall,
                        active = true,
                    )
                    Text(
                        text = pluralStringResource(R.plurals.tasks_summary_working, workingCount, workingCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.onPrimaryContainer,
                    )
                }
            }
        }
        if (queuedCount > 0) {
            Surface(
                shape = CircleShape,
                color = tokens.surfaceElevated,
                border = BorderStroke(1.dp, tokens.border),
                modifier = Modifier.testTag("tasks_summary_queued_chip"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        tint = tokens.mutedText,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.tasks_summary_queued, queuedCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.mutedText,
                    )
                }
            }
        }
    }
}

@Composable
private fun TaskFilterRow(
    selected: TaskFilter,
    onSelect: (TaskFilter) -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val options = listOf(
        TaskFilter.ALL to R.string.tasks_filter_all,
        TaskFilter.NEEDS_YOU to R.string.tasks_filter_needs_you,
        TaskFilter.WORKING to R.string.tasks_filter_working,
        TaskFilter.DONE to R.string.tasks_filter_done,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("tasks_filter_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (filter, labelRes) ->
            val isSelected = filter == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(filter) },
                label = {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = tokens.primaryContainer,
                    selectedLabelColor = tokens.onPrimaryContainer,
                    containerColor = tokens.surface,
                    labelColor = tokens.mutedText,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = tokens.border,
                    selectedBorderColor = tokens.primary.copy(alpha = 0.5f),
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                    .testTag("tasks_filter_${filter.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun TaskSectionHeader(
    title: String,
    count: Int,
    accentColor: Color,
    testTag: String,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp, start = 4.dp, end = 4.dp)
            .semantics { heading() }
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(RafiqDimens.StatusDotMedium)
                .clip(CircleShape)
                .background(accentColor),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = tokens.text,
        )
        Text(
            text = count.toString(),
            style = tokens.codeTextStyle.copy(color = tokens.mutedText),
        )
    }
}

@Composable
private fun TaskRowCard(
    task: Task,
    hasPendingApproval: Boolean,
    isSelected: Boolean,
    now: Instant,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val stateStyle = task.displayStateStyle(tokens)
    val stateLabel = stringResource(task.displayLabelRes())
    val updatedRelative = relativeTimeLabel(task.updatedAt, now)
    val interactionSource = remember { MutableInteractionSource() }
    val isQueued = task.isQueued()
    val isRunning = task.isActivelyRunning()
    val queuedStateDescription = if (isQueued) stringResource(R.string.tasks_queued_hint) else null

    val elapsedText = if (isRunning) {
        val startedAt = remember(task.createdAt) { parseIsoInstantOrNull(task.createdAt) }
        if (startedAt != null) {
            val totalSeconds = Duration.between(startedAt, now).seconds.coerceAtLeast(0L)
            val minutes = (totalSeconds / 60L).toInt()
            val seconds = (totalSeconds % 60L).toInt()
            stringResource(R.string.tasks_elapsed_minutes_seconds, minutes, seconds)
        } else {
            null
        }
    } else {
        null
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
            .rafiqPressScale(interactionSource)
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {}
            .testTag("task_card_${task.id}"),
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) tokens.surfaceElevated else tokens.surface,
        tonalElevation = if (isSelected) RafiqDimens.ElevationBar else RafiqDimens.ElevationCard,
        border = if (isSelected) BorderStroke(1.dp, tokens.primary.copy(alpha = 0.6f)) else null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqTopSheen(tokens.sheen)
                .rafiqAccentStripe(stateStyle.color)
                .padding(RafiqDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = stateStyle.color.copy(alpha = if (tokens.isDark) 0.16f else 0.11f),
                    modifier = if (queuedStateDescription != null) {
                        Modifier.semantics { stateDescription = queuedStateDescription }
                    } else {
                        Modifier
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (isQueued) {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = stateStyle.color,
                                modifier = Modifier
                                    .size(12.dp)
                                    .testTag("task_state_queued_icon_${task.id}"),
                            )
                        } else {
                            BreathingStatusDot(
                                color = stateStyle.color,
                                modifier = Modifier.testTag("task_state_pulse_${task.id}"),
                                size = RafiqDimens.StatusDotSmall,
                                active = isRunning,
                            )
                        }
                        Text(
                            text = stateLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = stateStyle.color,
                        )
                    }
                }

                if (elapsedText != null) {
                    LtrMonoText(
                        text = elapsedText,
                        style = tokens.codeTextStyle.copy(color = tokens.primary),
                        modifier = Modifier.testTag("task_time_${task.id}"),
                    )
                } else {
                    Text(
                        text = updatedRelative,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.mutedText,
                        modifier = Modifier.testTag("task_time_${task.id}"),
                    )
                }
            }

            BidiDirectionBlock(task.title) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDecoration = tokens.titleDecorationFor(task.state),
                    ),
                    color = if (task.state == TaskState.CANCELLED) tokens.mutedText else tokens.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = tokens.surfaceElevated,
                ) {
                    LtrMonoText(
                        text = task.agent,
                        style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                if (!task.repo.isNullOrBlank()) {
                    LtrMonoText(
                        text = task.repo,
                        style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (task.state == TaskState.NEEDS_YOU) {
                val reasonLabel = stringResource(task.needsYouReasonLabelRes(hasPendingApproval))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = tokens.warningContainer,
                ) {
                    Text(
                        text = reasonLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.onWarningContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("task_needs_you_reason_${task.id}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun TaskTreeGroup(
    node: TaskTreeNode,
    isExpanded: Boolean,
    pendingApprovalTaskIds: Set<String>,
    selectedTaskId: String?,
    now: Instant,
    onTaskClick: (String) -> Unit,
    onToggleExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val reducedMotion = LocalReducedMotion.current
    val parent = node.parent

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TaskRowCard(
            task = parent,
            hasPendingApproval = parent.id in pendingApprovalTaskIds,
            isSelected = parent.id == selectedTaskId,
            now = now,
            onClick = { onTaskClick(parent.id) },
        )

        if (node.children.isNotEmpty()) {
            val countLabel = pluralStringResource(
                R.plurals.tasks_sub_agents_count,
                node.children.size,
                node.children.size,
            )
            val showChildUrgency = !isExpanded && node.needsYouChildCount > 0 && parent.state != TaskState.NEEDS_YOU
            val toggleCd = if (isExpanded) {
                stringResource(R.string.tasks_sub_agents_collapse_cd, parent.title)
            } else {
                stringResource(R.string.tasks_sub_agents_expand_cd, parent.title)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = tokens.surfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        if (showChildUrgency) tokens.warning.copy(alpha = 0.6f) else tokens.border,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                        .clip(CircleShape)
                        .clickable(onClick = onToggleExpand)
                        .testTag("task_sub_agents_toggle_${parent.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AccountTree,
                            contentDescription = null,
                            tint = if (showChildUrgency) tokens.warning else tokens.primary,
                            modifier = Modifier.size(RafiqDimens.IconSmall),
                        )
                        Text(
                            text = countLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.text,
                        )
                        if (showChildUrgency) {
                            Surface(
                                shape = CircleShape,
                                color = tokens.warningContainer,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                        .testTag("task_sub_agents_attention_${parent.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    BreathingStatusDot(
                                        color = tokens.warning,
                                        size = RafiqDimens.StatusDotSmall,
                                        active = false,
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.tasks_sub_agents_needs_you,
                                            node.needsYouChildCount,
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.onWarningContainer,
                                    )
                                }
                            }
                        }
                        RotatingChevron(
                            expanded = isExpanded,
                            tint = tokens.mutedText,
                            contentDescription = toggleCd,
                            modifier = Modifier.size(RafiqDimens.IconMedium),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = if (reducedMotion) fadeIn(tween(0)) else expandVertically(RafiqMotionTokens.snappySpring()) + fadeIn(tween(160)),
                exit = if (reducedMotion) fadeOut(tween(0)) else shrinkVertically(tween(160)) + fadeOut(tween(120)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            val railOffsetPx = 10.dp.toPx()
                            val railX = if (layoutDirection == LayoutDirection.Rtl) {
                                size.width - railOffsetPx
                            } else {
                                railOffsetPx
                            }
                            drawLine(
                                color = tokens.borderStrong.copy(alpha = 0.7f),
                                start = Offset(x = railX, y = 0f),
                                end = Offset(x = railX, y = size.height - 20.dp.toPx()),
                                strokeWidth = RafiqDimens.TreeRailWidth.toPx(),
                            )
                        }
                        .padding(start = RafiqDimens.TreeIndentStart),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    node.children.forEach { child ->
                        SubAgentTreeRow(
                            child = child,
                            isSelected = child.id == selectedTaskId,
                            now = now,
                            onClick = { onTaskClick(child.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubAgentTreeRow(
    child: Task,
    isSelected: Boolean,
    now: Instant,
    onClick: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val stateStyle = child.displayStateStyle(tokens)
    val stateLabel = stringResource(child.displayLabelRes())
    val updatedRelative = relativeTimeLabel(child.updatedAt, now)
    val isQueued = child.isQueued()
    val isRunning = child.isActivelyRunning()
    val queuedStateDescription = if (isQueued) stringResource(R.string.tasks_queued_hint) else null

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                if (queuedStateDescription != null) stateDescription = queuedStateDescription
            }
            .testTag("task_child_card_${child.id}"),
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) tokens.surfaceElevated else tokens.surface,
        border = BorderStroke(
            1.dp,
            if (isSelected) tokens.primary.copy(alpha = 0.6f) else tokens.border,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqAccentStripe(stateStyle.color)
                .padding(horizontal = RafiqDimens.CardPaddingCompact, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isQueued) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = stateStyle.color,
                            modifier = Modifier
                                .size(12.dp)
                                .testTag("task_state_queued_icon_${child.id}"),
                        )
                    } else {
                        BreathingStatusDot(
                            color = stateStyle.color,
                            modifier = Modifier.testTag("task_state_pulse_${child.id}"),
                            size = RafiqDimens.StatusDotSmall,
                            active = isRunning,
                        )
                    }
                    if (!child.agentRole.isNullOrBlank()) {
                        LtrMonoText(
                            text = child.agentRole,
                            style = tokens.codeTextStyle.copy(color = tokens.primary),
                        )
                    }
                    Text(
                        text = stateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = stateStyle.color,
                    )
                }
                Text(
                    text = updatedRelative,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.mutedText,
                )
            }
            BidiDirectionBlock(child.title) {
                Text(
                    text = child.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
