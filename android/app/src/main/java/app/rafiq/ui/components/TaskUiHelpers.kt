package app.rafiq.ui.components

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.rafiq.R
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.domain.TaskStopReason
import app.rafiq.domain.stopReason
import app.rafiq.ui.theme.AppThemeTokens
import app.rafiq.ui.theme.TaskStateStyle
import app.rafiq.ui.theme.taskStateStyle

/**
 * The server queues a turn without a new contract state: a queued task is
 * state=working with summary exactly "Queued" (agents/service.py). Keep this
 * presentation-only derivation in one place; do not add a TaskState value.
 */
const val QUEUED_TASK_SUMMARY = "Queued"

fun Task.isQueued(): Boolean = state == TaskState.WORKING && summary == QUEUED_TASK_SUMMARY

fun Task.isActivelyRunning(): Boolean = state == TaskState.WORKING && !isQueued()

@StringRes
fun Task.displayLabelRes(): Int =
    if (isQueued()) R.string.task_state_queued else state.labelRes()

fun Task.displayStateStyle(tokens: AppThemeTokens): TaskStateStyle =
    if (isQueued()) TaskStateStyle(color = tokens.mutedText) else tokens.taskStateStyle(state)

/** The reason a stopped or failed task shows, in the app's language; null for other states. */
@Composable
fun Task.stopReasonText(): String? = when (val reason = stopReason()) {
    null -> null
    is TaskStopReason.Other -> reason.text
    is TaskStopReason.Known ->
        if (reason.detail == null) {
            stringResource(reason.textRes)
        } else {
            stringResource(reason.textRes, reason.detail)
        }
}

enum class NeedsYouKind {
    APPROVAL_WAITING,
    READY_TO_REVIEW,
}

fun Task.needsYouKind(hasPendingApproval: Boolean): NeedsYouKind {
    if (hasPendingApproval) return NeedsYouKind.APPROVAL_WAITING
    val reason = needsYouReason?.lowercase().orEmpty()
    return if (
        reason.contains("approv") ||
        reason.contains("موافق") ||
        reason.contains("permission") ||
        reason.contains("waiting for approval")
    ) {
        NeedsYouKind.APPROVAL_WAITING
    } else {
        NeedsYouKind.READY_TO_REVIEW
    }
}

@StringRes
fun Task.needsYouReasonLabelRes(hasPendingApproval: Boolean): Int =
    when (needsYouKind(hasPendingApproval)) {
        NeedsYouKind.APPROVAL_WAITING -> R.string.needs_you_approval_waiting
        NeedsYouKind.READY_TO_REVIEW -> R.string.needs_you_ready_to_review
    }

@StringRes
fun TaskState.labelRes(): Int = when (this) {
    TaskState.WORKING -> R.string.task_state_working
    TaskState.NEEDS_YOU -> R.string.task_state_needs_you
    TaskState.BLOCKED -> R.string.task_state_blocked
    TaskState.DONE -> R.string.task_state_done
    TaskState.FAILED -> R.string.task_state_failed
    TaskState.CANCELLED -> R.string.task_state_cancelled
}

@StringRes
fun ApprovalState.labelRes(): Int = when (this) {
    ApprovalState.PENDING -> R.string.task_detail_approval_pending
    ApprovalState.APPROVED -> R.string.task_detail_approval_approved
    ApprovalState.DENIED -> R.string.task_detail_approval_denied
    ApprovalState.EXPIRED -> R.string.task_detail_approval_expired
}

@StringRes
fun ApprovalKind.labelRes(): Int = when (this) {
    ApprovalKind.READ -> R.string.approval_kind_read
    ApprovalKind.EDIT -> R.string.approval_kind_edit
    ApprovalKind.DELETE -> R.string.approval_kind_delete
    ApprovalKind.MOVE -> R.string.approval_kind_move
    ApprovalKind.SEARCH -> R.string.approval_kind_search
    ApprovalKind.EXECUTE -> R.string.approval_kind_execute
    ApprovalKind.THINK -> R.string.approval_kind_think
    ApprovalKind.FETCH -> R.string.approval_kind_fetch
    ApprovalKind.OTHER -> R.string.approval_kind_other
}

fun ApprovalKind.isDanger(): Boolean =
    this == ApprovalKind.DELETE || this == ApprovalKind.EXECUTE

fun ApprovalKind.iconVector(): ImageVector = when (this) {
    ApprovalKind.READ -> Icons.Outlined.Visibility
    ApprovalKind.EDIT -> Icons.Outlined.Edit
    ApprovalKind.DELETE -> Icons.Outlined.DeleteOutline
    ApprovalKind.MOVE -> Icons.AutoMirrored.Outlined.DriveFileMove
    ApprovalKind.SEARCH -> Icons.Outlined.Search
    ApprovalKind.EXECUTE -> Icons.Outlined.Terminal
    ApprovalKind.THINK -> Icons.Outlined.Psychology
    ApprovalKind.FETCH -> Icons.Outlined.CloudDownload
    ApprovalKind.OTHER -> Icons.Outlined.Build
}

fun parseApprovalKindOrOther(raw: String?): ApprovalKind {
    if (raw.isNullOrBlank()) return ApprovalKind.OTHER
    return when (raw.trim().lowercase()) {
        "read" -> ApprovalKind.READ
        "edit", "write", "patch" -> ApprovalKind.EDIT
        "delete", "remove", "rm" -> ApprovalKind.DELETE
        "move", "rename", "mv" -> ApprovalKind.MOVE
        "search", "grep", "find", "glob" -> ApprovalKind.SEARCH
        "execute", "exec", "bash", "shell", "command", "run" -> ApprovalKind.EXECUTE
        "think", "thought", "reason" -> ApprovalKind.THINK
        "fetch", "web", "http", "curl" -> ApprovalKind.FETCH
        else -> ApprovalKind.OTHER
    }
}
