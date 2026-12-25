package app.rafiq.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.domain.hiddenCharacterCount
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import java.time.Duration
import java.time.Instant

@Composable
fun ApprovalCard(
    approval: Approval,
    taskTitle: String?,
    isInFlight: Boolean,
    errorMessage: String?,
    now: Instant,
    onDeny: (Approval) -> Unit,
    onApprove: (Approval) -> Unit,
    modifier: Modifier = Modifier,
    onCardClick: (() -> Unit)? = null,
) {
    val tokens = RafiqTheme.tokens
    val haptics = rememberRafiqHaptics()
    val kindLabel = stringResource(approval.kind.labelRes())
    val isDangerKind = approval.kind.isDanger()
    val kindColor = if (isDangerKind) tokens.danger else tokens.primary

    val expiresInstant = remember(approval.expiresAt) { parseIsoInstantOrNull(approval.expiresAt) }
    val secondsRemaining = remember(expiresInstant, now) {
        expiresInstant?.let { Duration.between(now, it).seconds }
    }
    val isExpiredByClock = approval.state == ApprovalState.PENDING &&
        secondsRemaining != null &&
        secondsRemaining <= 0L

    val borderColor = when {
        approval.state == ApprovalState.PENDING && isDangerKind -> tokens.danger.copy(alpha = 0.7f)
        approval.state == ApprovalState.PENDING -> tokens.warning.copy(alpha = 0.55f)
        approval.state == ApprovalState.APPROVED -> tokens.primary.copy(alpha = 0.5f)
        else -> null
    }

    val talkBackHeader = stringResource(R.string.approval_talkback_header, kindLabel, approval.title)

    var cardModifier = modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
    if (onCardClick != null) {
        cardModifier = cardModifier.clickable(onClick = onCardClick)
    }

    val accentColor = when {
        approval.state == ApprovalState.PENDING && isDangerKind -> tokens.danger
        approval.state == ApprovalState.PENDING -> tokens.warning
        approval.state == ApprovalState.APPROVED -> tokens.primary
        approval.state == ApprovalState.EXPIRED || isExpiredByClock -> tokens.danger
        else -> tokens.borderStrong
    }
    val reducedMotion = LocalReducedMotion.current
    val hiddenCharacters = remember(approval) { approval.hiddenCharacterCount() }

    Surface(
        modifier = cardModifier.testTag("approval_card_${approval.id}"),
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = RafiqDimens.ElevationCard,
        border = borderColor?.let { BorderStroke(1.dp, it) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqTopSheen(tokens.sheen)
                .rafiqAccentStripe(accentColor)
                .let { base ->
                    if (reducedMotion) {
                        base
                    } else {
                        base.animateContentSize(animationSpec = RafiqMotionTokens.snappySpring())
                    }
                }
                .padding(RafiqDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Top: agent + task title, large action title, and kind chip (with TalkBack summary)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        contentDescription = talkBackHeader
                        heading()
                    },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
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
                            text = approval.agent,
                            style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                .testTag("approval_agent_${approval.id}"),
                        )
                    }
                    val displayTaskTitle = taskTitle?.takeIf { it.isNotBlank() } ?: approval.taskId
                    Box(modifier = Modifier.weight(1f)) {
                        BidiDirectionBlock(text = displayTaskTitle) {
                            Text(
                                text = displayTaskTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.mutedText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("approval_task_title_${approval.id}"),
                            )
                        }
                    }
                    if (onCardClick != null) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = tokens.mutedText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                BidiDirectionBlock(approval.title) {
                    Text(
                        text = approval.title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = tokens.text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("approval_title_${approval.id}"),
                    )
                }

                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = kindColor.copy(alpha = if (tokens.isDark) 0.16f else 0.11f),
                    modifier = Modifier.testTag("approval_kind_${approval.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = approval.kind.iconVector(),
                            contentDescription = null,
                            tint = kindColor,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = kindLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = kindColor,
                        )
                    }
                }
            }

            // Locations as LTR monospace lines with line numbers
            if (approval.locations.isNotEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = tokens.surfaceElevated,
                    border = BorderStroke(1.dp, tokens.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("approval_locations_${approval.id}"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        approval.locations.forEach { loc ->
                            val lineText = if (loc.line != null) {
                                "${loc.path}:${loc.line}"
                            } else {
                                loc.path
                            }
                            LtrMonoText(
                                text = lineText,
                                style = tokens.codeTextStyle.copy(color = tokens.text),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            // raw_input in a collapsed monospace block showing first 12 lines with "Show all"
            val rawInput = approval.rawInput?.takeIf { it.isNotBlank() }
            if (rawInput != null) {
                val lines = remember(rawInput) { rawInput.lines() }
                val needsExpand = remember(lines, rawInput) {
                    lines.size > RAW_INPUT_COLLAPSED_LINES || rawInput.length > RAW_INPUT_WRAP_CHAR_LIMIT
                }
                var expanded by rememberSaveable(approval.id) { mutableStateOf(false) }
                val displayedText = remember(rawInput, lines, expanded, needsExpand) {
                    if (!expanded && needsExpand) {
                        lines.take(RAW_INPUT_COLLAPSED_LINES).joinToString("\n")
                    } else {
                        rawInput
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = tokens.background,
                    border = BorderStroke(1.dp, tokens.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("approval_raw_input_${approval.id}"),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LtrBlock {
                            Text(
                                text = displayedText,
                                style = tokens.codeTextStyle.copy(color = tokens.text),
                                maxLines = if (expanded) Int.MAX_VALUE else RAW_INPUT_COLLAPSED_LINES,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                            )
                        }
                        if (needsExpand) {
                            TextButton(
                                onClick = { expanded = !expanded },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = tokens.primary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("approval_show_all_${approval.id}"),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (expanded) R.string.approval_show_less else R.string.approval_show_all,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }

            if (hiddenCharacters != null) {
                HiddenPartNote(
                    hiddenCharacters = hiddenCharacters,
                    modifier = Modifier.testTag("approval_hidden_note_${approval.id}"),
                )
            }

            // Countdown or final status
            when {
                approval.state == ApprovalState.EXPIRED || isExpiredByClock -> {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = tokens.surfaceElevated,
                        border = BorderStroke(1.dp, tokens.danger.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("approval_status_${approval.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.TimerOff,
                                contentDescription = null,
                                tint = tokens.danger,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.approval_expired_message),
                                style = MaterialTheme.typography.labelLarge,
                                color = tokens.danger,
                            )
                        }
                    }
                }

                approval.state == ApprovalState.PENDING -> {
                    var askAboutHiddenPart by rememberSaveable(approval.id) { mutableStateOf(false) }
                    if (askAboutHiddenPart && hiddenCharacters != null && !isInFlight) {
                        HiddenPartQuestion(
                            approvalId = approval.id,
                            hiddenCharacters = hiddenCharacters,
                            onApprove = {
                                askAboutHiddenPart = false
                                haptics.confirm()
                                onApprove(approval)
                            },
                            onGoBack = { askAboutHiddenPart = false },
                        )
                    }

                    if (secondsRemaining != null && secondsRemaining > 0L) {
                        val countdownText = if (secondsRemaining < 60L) {
                            stringResource(R.string.approval_expires_in_lt_min)
                        } else {
                            val minutes = (secondsRemaining / 60L).toInt().coerceAtLeast(1)
                            pluralStringResource(R.plurals.approval_expires_in_min, minutes, minutes)
                        }
                        val isUrgent = secondsRemaining <= RafiqMotionTokens.URGENT_APPROVAL_SECONDS
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("approval_countdown_${approval.id}"),
                        ) {
                            CountdownProgressRing(remainingSeconds = secondsRemaining)
                            Text(
                                text = countdownText,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isUrgent) tokens.danger else tokens.mutedText,
                            )
                        }
                    }

                    if (!errorMessage.isNullOrBlank()) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.danger,
                            modifier = Modifier.testTag("approval_error_${approval.id}"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                haptics.reject()
                                onDeny(approval)
                            },
                            enabled = !isInFlight,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isInFlight) tokens.border else tokens.danger,
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = tokens.danger,
                                disabledContentColor = tokens.mutedText,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("approval_deny_${approval.id}"),
                        ) {
                            if (isInFlight) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = tokens.mutedText,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                text = stringResource(R.string.approval_deny),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }

                        Button(
                            onClick = {
                                if (hiddenCharacters != null) {
                                    askAboutHiddenPart = true
                                } else {
                                    haptics.confirm()
                                    onApprove(approval)
                                }
                            },
                            enabled = !isInFlight,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tokens.primary,
                                contentColor = tokens.onPrimary,
                                disabledContainerColor = tokens.surfaceElevated,
                                disabledContentColor = tokens.mutedText,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("approval_approve_${approval.id}"),
                        ) {
                            if (isInFlight) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = tokens.mutedText,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                text = stringResource(R.string.approval_approve),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }

                else -> {
                    val isApproved = approval.state == ApprovalState.APPROVED
                    val statusColor = if (isApproved) tokens.primary else tokens.danger
                    val statusIcon = if (isApproved) Icons.Outlined.CheckCircle else Icons.Outlined.Close
                    val decidedRelative = approval.decidedAt?.let { relativeTimeLabel(it, now) }

                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = tokens.surfaceElevated,
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("approval_status_${approval.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = statusIcon,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(approval.state.labelRes()),
                                style = MaterialTheme.typography.labelLarge,
                                color = statusColor,
                            )
                            val decidedBy = approval.decidedBy?.takeIf { it.isNotBlank() }
                            if (decidedBy != null) {
                                Text(
                                    text = stringResource(R.string.approval_decided_by, decidedBy),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.mutedText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                            if (!decidedRelative.isNullOrBlank()) {
                                Text(
                                    text = decidedRelative,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.mutedText,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenPartNote(hiddenCharacters: Int, modifier: Modifier = Modifier) {
    val tokens = RafiqTheme.tokens
    Surface(
        shape = MaterialTheme.shapes.small,
        color = tokens.warningContainer,
        border = BorderStroke(1.dp, tokens.warning.copy(alpha = 0.5f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = tokens.warning,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.approval_hidden_part, hiddenCharacters),
                style = MaterialTheme.typography.labelLarge,
                color = tokens.warning,
            )
        }
    }
}

/** Asked after Approve when part of the input is hidden. Going back is the prominent choice. */
@Composable
private fun HiddenPartQuestion(
    approvalId: String,
    hiddenCharacters: Int,
    onApprove: () -> Unit,
    onGoBack: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    AlertDialog(
        onDismissRequest = onGoBack,
        containerColor = tokens.surface,
        titleContentColor = tokens.text,
        textContentColor = tokens.mutedText,
        title = { Text(text = stringResource(R.string.approval_hidden_question)) },
        text = { Text(text = stringResource(R.string.approval_hidden_part, hiddenCharacters)) },
        confirmButton = {
            Button(
                onClick = onGoBack,
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.primary,
                    contentColor = tokens.onPrimary,
                ),
                modifier = Modifier.testTag("approval_hidden_back_$approvalId"),
            ) {
                Text(text = stringResource(R.string.approval_hidden_back))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onApprove,
                colors = ButtonDefaults.textButtonColors(contentColor = tokens.danger),
                modifier = Modifier.testTag("approval_hidden_approve_$approvalId"),
            ) {
                Text(text = stringResource(R.string.approval_hidden_approve))
            }
        },
    )
}

private const val RAW_INPUT_COLLAPSED_LINES = 12
private const val RAW_INPUT_WRAP_CHAR_LIMIT = 520
