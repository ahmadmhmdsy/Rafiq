package app.rafiq.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.PlaylistAddCheck
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.ui.components.ApprovalCard
import app.rafiq.ui.components.BidiDirectionBlock
import app.rafiq.ui.components.BreathingStatusDot
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.MarkdownText
import app.rafiq.ui.components.RotatingChevron
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.displayLabelRes
import app.rafiq.ui.components.displayStateStyle
import app.rafiq.ui.components.iconVector
import app.rafiq.ui.components.isActivelyRunning
import app.rafiq.ui.components.isQueued
import app.rafiq.ui.components.labelRes
import app.rafiq.ui.components.rafiqAccentStripe
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme
import app.rafiq.ui.theme.titleDecorationFor
import java.time.Instant

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskDetailHeader(
    task: Task,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val stateStyle = task.displayStateStyle(tokens)
    val stateLabel = stringResource(task.displayLabelRes())
    val isQueued = task.isQueued()
    val isRunning = task.isActivelyRunning()
    val queuedStateDescription = if (isQueued) stringResource(R.string.tasks_queued_hint) else null

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("task_detail_header"),
        color = tokens.surface,
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqTopSheen(tokens.sheen)
                .rafiqAccentStripe(stateStyle.color)
                .padding(RafiqDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BidiDirectionBlock(task.title) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDecoration = tokens.titleDecorationFor(task.state),
                    ),
                    color = if (task.state == TaskState.CANCELLED) tokens.mutedText else tokens.text,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // State chip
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

                // Agent chip
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = tokens.surfaceElevated,
                ) {
                    LtrMonoText(
                        text = task.agent,
                        style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                // Cost chip
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = tokens.surfaceElevated,
                ) {
                    LtrMonoText(
                        text = stringResource(R.string.task_cost_format, task.costUsd),
                        style = tokens.codeTextStyle.copy(color = tokens.text),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            val repoBranch = listOfNotNull(task.repo, task.branch).joinToString("  •  ")
            if (repoBranch.isNotBlank()) {
                LtrMonoText(
                    text = repoBranch,
                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun TimelineItemRow(
    item: TimelineItem,
    taskTitle: String?,
    inFlightApprovalIds: Set<String>,
    approvalErrorsById: Map<String, UiError>,
    now: Instant,
    onApprovalDecision: (Approval, Decision) -> Unit,
    onOpenApprovals: () -> Unit,
    onOpenFile: (String) -> Unit = {},
) {
    val tokens = RafiqTheme.tokens
    val showRail = item !is TimelineItem.StatusMilestone &&
        item !is TimelineItem.PendingReply &&
        !(item is TimelineItem.OutputMessage && item.role.equals("user", ignoreCase = true))
    val nodeColor = when (item) {
        is TimelineItem.ReportCard -> tokens.primary
        is TimelineItem.ApprovalCard -> tokens.warning
        is TimelineItem.ToolCallRow -> when (item.status) {
            ToolCallStatus.FAILED -> tokens.danger
            ToolCallStatus.RUNNING -> tokens.primary
            ToolCallStatus.PENDING -> tokens.warning
            ToolCallStatus.DONE -> tokens.borderStrong
        }
        else -> tokens.borderStrong
    }

    Box(
        modifier = if (showRail) {
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    val railX = if (layoutDirection == LayoutDirection.Rtl) {
                        size.width - (RafiqDimens.TimelineRailGutter.toPx() * 0.45f)
                    } else {
                        RafiqDimens.TimelineRailGutter.toPx() * 0.45f
                    }
                    drawLine(
                        color = tokens.border.copy(alpha = 0.7f),
                        start = Offset(x = railX, y = 0f),
                        end = Offset(x = railX, y = size.height),
                        strokeWidth = RafiqDimens.TimelineRailWidth.toPx(),
                    )
                    drawCircle(
                        color = nodeColor,
                        radius = (RafiqDimens.TimelineNodeSize.toPx() * 0.34f),
                        center = Offset(x = railX, y = 18.dp.toPx()),
                    )
                }
                .padding(start = RafiqDimens.TimelineRailGutter)
        } else {
            Modifier.fillMaxWidth()
        },
    ) {
        when (item) {
            is TimelineItem.OutputMessage -> OutputBubble(item)
            is TimelineItem.ThinkingBlock -> ThinkingCard(item)
            is TimelineItem.PlanChecklist -> PlanCard(item)
            is TimelineItem.ToolCallRow -> ToolCallItemRow(item)
            is TimelineItem.ApprovalCard -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("timeline_approval_${item.approvalId}"),
                ) {
                    ApprovalCard(
                        approval = item.approval,
                        taskTitle = taskTitle,
                        isInFlight = item.approval.id in inFlightApprovalIds,
                        errorMessage = approvalErrorsById[item.approval.id]?.text(),
                        now = now,
                        onDeny = { approval -> onApprovalDecision(approval, Decision.DENY) },
                        onApprove = { approval -> onApprovalDecision(approval, Decision.APPROVE) },
                        onCardClick = onOpenApprovals,
                    )
                }
            }
            is TimelineItem.ReportCard -> ReportHighlightCard(item)
            is TimelineItem.ArtifactChip -> TimelineArtifactChipRow(item = item, onOpenFile = onOpenFile)
            is TimelineItem.StatusMilestone -> MilestoneRow(item)
            is TimelineItem.PendingReply -> PendingReplyBubble(item)
        }
    }
}

@Composable
private fun OutputBubble(item: TimelineItem.OutputMessage) {
    val tokens = RafiqTheme.tokens
    val isUser = item.role.equals("user", ignoreCase = true)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (isUser) 0.88f else 0.96f)
                .testTag("timeline_output_${item.seq}"),
            shape = MaterialTheme.shapes.medium,
            color = if (isUser) tokens.primaryContainer else tokens.surface,
            tonalElevation = if (isUser) 0.dp else 1.dp,
        ) {
            BidiDirectionBlock(item.markdown) {
                MarkdownText(
                    markdown = item.markdown,
                    textColor = if (isUser) tokens.onPrimaryContainer else tokens.text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun PendingReplyBubble(item: TimelineItem.PendingReply) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .testTag("timeline_pending_reply"),
            shape = MaterialTheme.shapes.medium,
            color = tokens.surfaceElevated,
            border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.4f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BidiDirectionBlock(item.text) {
                    MarkdownText(
                        markdown = item.text,
                        textColor = tokens.text,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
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
                        text = stringResource(R.string.task_detail_pending_reply),
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.mutedText,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThinkingCard(item: TimelineItem.ThinkingBlock) {
    val tokens = RafiqTheme.tokens
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable { expanded = !expanded }
            .testTag("timeline_thinking_${item.seq}"),
        shape = MaterialTheme.shapes.small,
        color = tokens.surfaceElevated,
        border = BorderStroke(1.dp, tokens.border),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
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
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = null,
                        tint = tokens.mutedText,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.task_detail_thinking),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.mutedText,
                    )
                }
                RotatingChevron(
                    expanded = expanded,
                    tint = tokens.mutedText,
                    modifier = Modifier.size(RafiqDimens.IconMedium),
                )
            }

            AnimatedVisibility(visible = expanded) {
                BidiDirectionBlock(item.text) {
                    MarkdownText(
                        markdown = item.text,
                        textColor = tokens.mutedText,
                        baseStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlanCard(item: TimelineItem.PlanChecklist) {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("timeline_plan_${item.seq}"),
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        border = BorderStroke(1.dp, tokens.border),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.PlaylistAddCheck,
                    contentDescription = null,
                    tint = tokens.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.task_detail_plan_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.text,
                )
            }

            item.steps.forEach { step ->
                BidiDirectionBlock(step.title) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (step.status) {
                            PlanStepStatus.COMPLETED -> Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = tokens.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            PlanStepStatus.IN_PROGRESS -> CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = tokens.primary,
                            )
                            PlanStepStatus.CANCELLED -> Icon(
                                imageVector = Icons.Outlined.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = tokens.mutedText,
                                modifier = Modifier.size(16.dp),
                            )
                            PlanStepStatus.PENDING -> Icon(
                                imageVector = Icons.Outlined.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = tokens.mutedText,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = step.title,
                            style = MaterialTheme.typography.bodySmall.copy(
                                textDecoration = if (step.status == PlanStepStatus.CANCELLED) {
                                    TextDecoration.LineThrough
                                } else {
                                    null
                                },
                            ),
                            color = if (step.status == PlanStepStatus.CANCELLED) {
                                tokens.mutedText
                            } else {
                                tokens.text
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCallItemRow(item: TimelineItem.ToolCallRow) {
    val tokens = RafiqTheme.tokens
    val (statusLabelRes, statusColor) = when (item.status) {
        ToolCallStatus.RUNNING -> R.string.task_detail_tool_running to tokens.primary
        ToolCallStatus.DONE -> R.string.task_detail_tool_done to tokens.mutedText
        ToolCallStatus.FAILED -> R.string.task_detail_tool_failed to tokens.danger
        ToolCallStatus.PENDING -> R.string.task_detail_tool_pending to tokens.warning
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("timeline_tool_${item.seq}"),
        shape = MaterialTheme.shapes.small,
        color = tokens.surfaceElevated,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = item.kind.iconVector(),
                contentDescription = null,
                tint = statusColor,
                modifier = Modifier.size(16.dp),
            )
            LtrMonoText(
                text = item.title,
                style = tokens.codeTextStyle.copy(color = tokens.text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(statusLabelRes),
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
            )
        }
    }
}


@Composable
private fun ReportHighlightCard(item: TimelineItem.ReportCard) {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("timeline_report_${item.seq}"),
        shape = MaterialTheme.shapes.medium,
        color = tokens.surfaceElevated,
        border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqTopSheen(tokens.sheen)
                .rafiqAccentStripe(tokens.primary)
                .padding(RafiqDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = tokens.primaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Description,
                            contentDescription = null,
                            tint = tokens.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.task_detail_report_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.primary,
                        )
                    }
                }
                if (!item.title.isNullOrBlank()) {
                    BidiDirectionBlock(item.title) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.text,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }

            BidiDirectionBlock(item.markdown) {
                MarkdownText(
                    markdown = item.markdown,
                    textColor = tokens.text,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun MilestoneRow(item: TimelineItem.StatusMilestone) {
    val tokens = RafiqTheme.tokens
    val text = if (item.isCreated) {
        stringResource(R.string.task_detail_event_started)
    } else {
        val stateLabel = item.state?.let { stringResource(it.labelRes()) } ?: ""
        stringResource(R.string.task_detail_event_state_updated, stateLabel)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = tokens.surfaceElevated,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = tokens.mutedText,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

/** Why the task stopped or failed. A long reason scrolls, so the buttons below stay in reach. */
@Composable
fun StopReasonBanner(
    label: String,
    reason: String,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("task_detail_blocked_reason"),
        shape = MaterialTheme.shapes.medium,
        color = tokens.dangerContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqAccentStripe(tokens.danger)
                .padding(RafiqDimens.CardPaddingCompact),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = tokens.danger,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(max = 120.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.danger,
                )
                BidiDirectionBlock(reason) {
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.text,
                    )
                }
            }
        }
    }
}
