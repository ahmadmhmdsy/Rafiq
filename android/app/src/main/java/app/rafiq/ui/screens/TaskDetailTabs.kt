package app.rafiq.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.core.contracts.ArtifactKind
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskArtifact
import app.rafiq.core.contracts.TaskState
import app.rafiq.domain.TaskFileUtils
import app.rafiq.ui.components.BidiDirectionBlock
import app.rafiq.ui.components.BreathingStatusDot
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.displayLabelRes
import app.rafiq.ui.components.displayStateStyle
import app.rafiq.ui.components.isActivelyRunning
import app.rafiq.ui.components.isQueued
import app.rafiq.ui.components.parseIsoInstantOrNull
import app.rafiq.ui.components.rafiqAccentStripe
import app.rafiq.ui.components.rafiqShimmer
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.components.relativeTimeLabel
import app.rafiq.ui.components.stopReasonText
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme
import java.time.Duration
import java.time.Instant

@Composable
fun ParentBreadcrumbChip(
    parentTask: Task,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        shape = CircleShape,
        color = tokens.surfaceElevated,
        border = BorderStroke(1.dp, tokens.border),
        modifier = modifier
            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .testTag("task_detail_parent_breadcrumb"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = null,
                tint = tokens.primary,
                modifier = Modifier.size(RafiqDimens.IconSmall),
            )
            BidiDirectionBlock(parentTask.title) {
                Text(
                    text = stringResource(R.string.task_detail_parent_breadcrumb, parentTask.title),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun TaskDetailSubTabBar(
    selectedTab: TaskDetailTab,
    subAgentCount: Int,
    fileCount: Int,
    onSelectTab: (TaskDetailTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val tabs = buildList {
        add(TaskDetailTab.TIMELINE to stringResource(R.string.task_detail_tab_timeline))
        if (subAgentCount > 0) {
            add(TaskDetailTab.SUB_AGENTS to stringResource(R.string.task_detail_tab_sub_agents, subAgentCount))
        }
        val filesLabel = if (fileCount > 0) {
            stringResource(R.string.task_detail_tab_files, fileCount)
        } else {
            stringResource(R.string.task_detail_tab_files_plain)
        }
        add(TaskDetailTab.FILES to filesLabel)
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surfaceElevated,
        border = BorderStroke(1.dp, tokens.border),
        modifier = modifier
            .fillMaxWidth()
            .testTag("task_detail_sub_tabs"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEach { (tab, label) ->
                val isSelected = tab == selectedTab
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (isSelected) tokens.surface else Color.Transparent,
                    border = if (isSelected) BorderStroke(1.dp, tokens.primary.copy(alpha = 0.45f)) else null,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                        .clip(MaterialTheme.shapes.small)
                        .clickable { onSelectTab(tab) }
                        .testTag("task_detail_tab_${tab.name.lowercase()}"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isSelected) tokens.primary else tokens.mutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TimelineArtifactChipRow(
    item: TimelineItem.ArtifactChip,
    onOpenFile: (String) -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val (icon, tint) = artifactIconAndTint(item.kind)
    val displayTitle = item.title?.takeIf { it.isNotBlank() } ?: TaskFileUtils.fileName(item.path)

    Surface(
        shape = MaterialTheme.shapes.small,
        color = tokens.surfaceElevated,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
            .clip(MaterialTheme.shapes.small)
            .clickable { onOpenFile(item.path) }
            .testTag("timeline_artifact_${item.seq}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(RafiqDimens.FileBadgeSize)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(tint.copy(alpha = if (tokens.isDark) 0.16f else 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = stringResource(R.string.task_detail_artifact_chip_cd, displayTitle),
                    tint = tint,
                    modifier = Modifier.size(RafiqDimens.IconMedium),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LtrMonoText(
                    text = item.path,
                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.sizeBytes > 0L) {
                LtrMonoText(
                    text = TaskFileUtils.formatByteSize(item.sizeBytes),
                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = tokens.mutedText,
                modifier = Modifier.size(RafiqDimens.IconMedium),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubAgentsListSection(
    subAgents: List<Task>,
    artifacts: List<TaskArtifact>,
    now: Instant,
    onOpenTask: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    if (subAgents.isEmpty()) {
        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.task_detail_sub_agents_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.mutedText,
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .testTag("task_detail_sub_agents_list"),
        contentPadding = PaddingValues(horizontal = RafiqDimens.ScreenPaddingH, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(RafiqDimens.CardGap),
    ) {
        items(subAgents, key = { it.id }) { child ->
            val stateStyle = child.displayStateStyle(tokens)
            val stateLabel = stringResource(child.displayLabelRes())
            val isQueued = child.isQueued()
            val isRunning = child.isActivelyRunning()
            val queuedStateDescription = if (isQueued) {
                stringResource(R.string.tasks_queued_hint)
            } else {
                null
            }
            val elapsedText = if (isRunning) {
                val startedAt = remember(child.createdAt) { parseIsoInstantOrNull(child.createdAt) }
                if (startedAt != null) {
                    val totalSeconds = Duration.between(startedAt, now).seconds.coerceAtLeast(0L)
                    stringResource(
                        R.string.tasks_elapsed_minutes_seconds,
                        (totalSeconds / 60L).toInt(),
                        (totalSeconds % 60L).toInt(),
                    )
                } else {
                    null
                }
            } else {
                null
            }
            val childArtifacts = remember(artifacts, child.agentRole) {
                if (child.agentRole.isNullOrBlank()) emptyList()
                else artifacts.filter { it.agent == child.agentRole }
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = RafiqDimens.ElevationCard,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                    .clip(MaterialTheme.shapes.medium)
                    .clickable { onOpenTask(child.id) }
                    .then(
                        if (queuedStateDescription != null) {
                            Modifier.semantics { stateDescription = queuedStateDescription }
                        } else {
                            Modifier
                        },
                    )
                    .testTag("sub_agent_card_${child.id}"),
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                Surface(
                                    shape = MaterialTheme.shapes.extraSmall,
                                    color = tokens.primaryContainer,
                                ) {
                                    LtrMonoText(
                                        text = child.agentRole,
                                        style = tokens.codeTextStyle.copy(color = tokens.onPrimaryContainer),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Text(
                                text = stateLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = stateStyle.color,
                            )
                        }
                        if (elapsedText != null) {
                            LtrMonoText(
                                text = elapsedText,
                                style = tokens.codeTextStyle.copy(color = tokens.primary),
                                modifier = Modifier.testTag("sub_agent_elapsed_${child.id}"),
                            )
                        } else {
                            Text(
                                text = relativeTimeLabel(child.updatedAt, now),
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.mutedText,
                                modifier = Modifier.testTag("sub_agent_time_${child.id}"),
                            )
                        }
                    }

                    BidiDirectionBlock(child.title) {
                        Text(
                            text = child.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.text,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    val summaryText = child.stopReasonText() ?: child.needsYouReason ?: child.summary
                    if (!summaryText.isNullOrBlank()) {
                        BidiDirectionBlock(summaryText) {
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (child.state == TaskState.NEEDS_YOU) tokens.warning else tokens.mutedText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    if (childArtifacts.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            childArtifacts.forEach { artifact ->
                                val (icon, tint) = artifactIconAndTint(artifact.kind)
                                Surface(
                                    shape = CircleShape,
                                    color = tokens.surfaceElevated,
                                    border = BorderStroke(1.dp, tokens.border),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                        .clip(CircleShape)
                                        .clickable { onOpenFile(artifact.path) }
                                        .testTag("sub_agent_artifact_${child.id}_${TaskFileUtils.fileName(artifact.path)}"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            tint = tint,
                                            modifier = Modifier.size(RafiqDimens.IconSmall),
                                        )
                                        LtrMonoText(
                                            text = TaskFileUtils.fileName(artifact.path),
                                            style = tokens.codeTextStyle.copy(color = tokens.text),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TaskFilesSection(
    allArtifacts: List<TaskArtifact>,
    filteredArtifacts: List<TaskArtifact>,
    selectedFilter: TaskFilesFilter,
    isLoading: Boolean,
    errorMessage: UiError?,
    now: Instant,
    onSelectFilter: (TaskFilesFilter) -> Unit,
    onRetry: () -> Unit,
    onOpenFile: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("task_detail_files_section"),
    ) {
        val options = listOf(
            TaskFilesFilter.ALL to R.string.task_files_filter_all,
            TaskFilesFilter.DOCS to R.string.task_files_filter_docs,
            TaskFilesFilter.CODE to R.string.task_files_filter_code,
            TaskFilesFilter.IMAGES to R.string.task_files_filter_images,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 4.dp)
                .testTag("task_files_filter_row"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (filter, labelRes) ->
                val selected = filter == selectedFilter
                FilterChip(
                    selected = selected,
                    onClick = { onSelectFilter(filter) },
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
                        selected = selected,
                        borderColor = tokens.border,
                        selectedBorderColor = tokens.primary.copy(alpha = 0.5f),
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                        .testTag("task_files_filter_${filter.name.lowercase()}"),
                )
            }
        }

        if (isLoading && allArtifacts.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(3) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .rafiqShimmer(),
                    )
                }
            }
            return@Column
        }

        if (errorMessage != null && allArtifacts.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.task_files_error),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.danger,
                )
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.defaultMinSize(minHeight = RafiqDimens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.task_files_retry))
                }
            }
            return@Column
        }

        if (filteredArtifacts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (allArtifacts.isEmpty()) {
                        stringResource(R.string.task_files_empty)
                    } else {
                        stringResource(R.string.task_files_filter_empty)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.mutedText,
                    modifier = Modifier.testTag("task_files_empty"),
                )
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("task_files_list"),
            contentPadding = PaddingValues(horizontal = RafiqDimens.ScreenPaddingH, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(filteredArtifacts, key = { it.path }) { artifact ->
                val (icon, tint) = artifactIconAndTint(artifact.kind)
                val name = TaskFileUtils.fileName(artifact.path)
                val metaParts = buildList {
                    if (!artifact.agent.isNullOrBlank()) {
                        add(stringResource(R.string.task_files_by_agent, artifact.agent))
                    }
                    if (artifact.sizeBytes > 0L) {
                        add(TaskFileUtils.formatByteSize(artifact.sizeBytes))
                    }
                    if (!artifact.createdAt.isNullOrBlank()) {
                        add(relativeTimeLabel(artifact.createdAt, now))
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = RafiqDimens.ElevationCard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { onOpenFile(artifact.path) }
                        .testTag("task_file_row_$name"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(RafiqDimens.CardPaddingCompact),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(RafiqDimens.FileBadgeSize)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(tint.copy(alpha = if (tokens.isDark) 0.16f else 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(RafiqDimens.IconStandard),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                LtrMonoText(
                                    text = name,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontFamily = tokens.codeTextStyle.fontFamily,
                                        color = tokens.text,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Surface(
                                    shape = MaterialTheme.shapes.extraSmall,
                                    color = tint.copy(alpha = if (tokens.isDark) 0.14f else 0.10f),
                                ) {
                                    Text(
                                        text = artifact.kind.name.lowercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tint,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            LtrMonoText(
                                text = artifact.path,
                                style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (metaParts.isNotEmpty()) {
                                Text(
                                    text = metaParts.joinToString("  ·  "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.mutedText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = tokens.mutedText,
                            modifier = Modifier.size(RafiqDimens.IconMedium),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun artifactIconAndTint(kind: ArtifactKind): Pair<ImageVector, Color> {
    val tokens = RafiqTheme.tokens
    return when (kind) {
        ArtifactKind.MARKDOWN -> Icons.Outlined.Description to tokens.primary
        ArtifactKind.CODE -> Icons.Outlined.Code to tokens.syntaxKeyword
        ArtifactKind.IMAGE -> Icons.Outlined.Image to tokens.warning
        ArtifactKind.BINARY -> Icons.Outlined.InsertDriveFile to tokens.mutedText
    }
}
