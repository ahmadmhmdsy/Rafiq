package app.rafiq.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.ai.AiToolRisk
import app.rafiq.ui.components.ApprovalCard
import app.rafiq.ui.components.parseIsoInstantOrNull
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant

private const val COUNTDOWN_TICK_MS = 15_000L

/** The same rule as the countdown on [ApprovalCard]. */
internal fun Approval.canBeDecided(now: Instant): Boolean {
    if (state != ApprovalState.PENDING) return false
    val expires = parseIsoInstantOrNull(expiresAt) ?: return true
    return Duration.between(now, expires).seconds > 0L
}

/**
 * The approval to draw for this row, or null when the plain card should be used: for every other
 * tool, and for a proposal that was closed while its approval was still open.
 */
@Composable
internal fun approvalToShow(row: AssistantMessageEntity, loaded: AssistantApproval?): AssistantApproval? {
    val decided = remember(row) {
        row.text
            ?.takeIf {
                row.toolRisk == AiToolRisk.CONFIRM_APPROVAL.name && row.toolStatus == AssistantToolStatus.CONFIRMED
            }
            ?.let { runCatching { RafiqJson.decodeFromString<Approval>(it) }.getOrNull() }
            ?.let { AssistantApproval(status = AssistantApprovalStatus.READY, approval = it) }
    }
    if (row.toolRisk != AiToolRisk.CONFIRM_APPROVAL.name) return null
    val isOpen = row.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION ||
        row.toolStatus == AssistantToolStatus.RUNNING
    if (isOpen) return loaded ?: AssistantApproval()
    return (loaded ?: decided)?.takeIf { it.approval != null && it.approval.state != ApprovalState.PENDING }
}

/** The assistant proposes a decision, and the user decides on the approval itself. */
@Composable
internal fun AssistantApprovalCard(
    row: AssistantMessageEntity,
    card: AssistantApproval,
    isBusy: Boolean,
    confirmBeforeApprove: Boolean,
    nowProvider: () -> Instant,
    onDecide: (Approval, Decision) -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val isWaiting = row.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION
    var now by remember { mutableStateOf(nowProvider()) }
    if (isWaiting) {
        LaunchedEffect(row.id) {
            while (true) {
                delay(COUNTDOWN_TICK_MS)
                now = nowProvider()
            }
        }
    }
    // A press can find that the time is over between two ticks.
    LaunchedEffect(card, isBusy) { now = nowProvider() }

    val approval = card.approval
    val canBeDecided = approval?.canBeDecided(now) == true
    val press: (Approval, Decision) -> Unit = { shown, decision ->
        now = nowProvider()
        if (shown.canBeDecided(now)) onDecide(shown, decision)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("assistant_confirm_card_${row.id}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isWaiting && canBeDecided && card.proposed != null) {
            Text(
                text = stringResource(
                    if (card.proposed == Decision.APPROVE) {
                        R.string.assistant_suggests_approve
                    } else {
                        R.string.assistant_suggests_deny
                    },
                ),
                style = MaterialTheme.typography.labelLarge,
                color = tokens.text,
                modifier = Modifier.testTag("assistant_suggestion_${row.id}"),
            )
        }

        if (approval != null) {
            ApprovalCard(
                approval = approval,
                taskTitle = card.taskTitle,
                isInFlight = isBusy || !isWaiting,
                errorMessage = when (card.status) {
                    AssistantApprovalStatus.CHANGED -> stringResource(R.string.assistant_approval_changed)
                    AssistantApprovalStatus.NOT_CHECKED -> stringResource(R.string.assistant_approval_not_checked)
                    else -> null
                },
                now = now,
                onDeny = { press(it, Decision.DENY) },
                onApprove = { press(it, Decision.APPROVE) },
            )
            if (isWaiting && canBeDecided && confirmBeforeApprove) {
                Text(
                    text = stringResource(R.string.assistant_approval_lock_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.mutedText,
                )
            }
        } else {
            ApprovalNotice(row.id, card.status)
        }

        if (isWaiting) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (card.status == AssistantApprovalStatus.NOT_LOADED) {
                    CardButton(
                        label = stringResource(R.string.task_files_retry),
                        tag = "assistant_approval_retry_${row.id}",
                        enabled = !isBusy,
                        onClick = onRetry,
                    )
                }
                if (!canBeDecided && card.status != AssistantApprovalStatus.LOADING) {
                    CardButton(
                        label = stringResource(R.string.assistant_approval_close),
                        tag = "assistant_approval_close_${row.id}",
                        enabled = !isBusy,
                        onClick = onClose,
                    )
                }
            }
        }
    }
}

@Composable
private fun ApprovalNotice(rowId: String, status: AssistantApprovalStatus) {
    val tokens = RafiqTheme.tokens
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        border = BorderStroke(1.dp, tokens.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("assistant_approval_notice_$rowId"),
    ) {
        Row(
            modifier = Modifier.padding(RafiqDimens.CardPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (status == AssistantApprovalStatus.LOADING) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = tokens.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = stringResource(
                    when (status) {
                        AssistantApprovalStatus.LOADING -> R.string.assistant_approval_loading
                        AssistantApprovalStatus.MISSING -> R.string.assistant_approval_missing
                        else -> R.string.assistant_approval_not_loaded
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.text,
            )
        }
    }
}

@Composable
private fun CardButton(label: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.dp, RafiqTheme.tokens.borderStrong),
        modifier = Modifier
            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
            .testTag(tag),
    ) {
        Text(text = label)
    }
}
