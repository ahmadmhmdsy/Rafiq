package app.rafiq.domain

import android.content.Context
import androidx.annotation.StringRes
import app.rafiq.R
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState

/** Why a stopped (blocked) or failed task ended, ready to be shown in the app's language. */
sealed interface TaskStopReason {
    /** One of the server's own fixed sentences, which the app has in both languages. */
    data class Known(@param:StringRes val textRes: Int, val detail: String? = null) : TaskStopReason

    /** Anything else (git output, the agent's own words): shown exactly as the server sent it. */
    data class Other(val text: String) : TaskStopReason
}

/** Stopped or failed: nothing happens on this task until its owner acts. */
fun TaskState.isStoppedOrFailed(): Boolean = this == TaskState.BLOCKED || this == TaskState.FAILED

/**
 * The server puts the reason in `needs_you_reason` for a blocked task and in `summary` for a
 * failed one (contracts.md section 2). A blocked task's `summary` is the report of an earlier
 * turn, so it is never offered as the reason. Null when the task is neither blocked nor failed.
 */
fun Task.stopReason(): TaskStopReason? = when (state) {
    TaskState.BLOCKED -> parseStopReason(needsYouReason)
    TaskState.FAILED -> parseStopReason(summary?.takeIf { it.isNotBlank() } ?: needsYouReason)
    else -> null
}

// These sentences are written by server/rafiq/agents/service.py and runner.py. If one changes
// there it only loses its translation here: it is then shown as the server sent it.
private const val SERVER_RESTARTED = "Server restarted while the agent was working."
private val AGENT_STOPPED = Regex("""The agent stopped unexpectedly \(exit code (.+)\)\.""")
private val COMMAND_NOT_FOUND = Regex("""Agent command not found: (.+)""")
private val AGENT_NOT_IN_CONFIG = Regex("""Agent '(.+)' is no longer in config\.yaml\.""")
private const val NO_EXIT_CODE = "None"

fun parseStopReason(raw: String?): TaskStopReason {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return TaskStopReason.Known(R.string.task_reason_unknown)
    if (text == SERVER_RESTARTED) return TaskStopReason.Known(R.string.task_reason_server_restarted)
    AGENT_STOPPED.matchEntire(text)?.let { match ->
        val code = match.groupValues[1]
        return if (code == NO_EXIT_CODE) {
            TaskStopReason.Known(R.string.task_reason_agent_stopped)
        } else {
            TaskStopReason.Known(R.string.task_reason_agent_stopped_code, code)
        }
    }
    COMMAND_NOT_FOUND.matchEntire(text)?.let {
        return TaskStopReason.Known(R.string.task_reason_command_not_found, it.groupValues[1])
    }
    AGENT_NOT_IN_CONFIG.matchEntire(text)?.let {
        return TaskStopReason.Known(R.string.task_reason_agent_not_in_config, it.groupValues[1])
    }
    return TaskStopReason.Other(text)
}

fun TaskStopReason.text(context: Context): String = when (this) {
    is TaskStopReason.Known ->
        if (detail == null) context.getString(textRes) else context.getString(textRes, detail)
    is TaskStopReason.Other -> text
}

private val WHITESPACE = Regex("""\s+""")

/** For the task card and the alert: git and agent errors can run over many lines. */
fun String.asReasonPreview(maxLength: Int = 160): String {
    val line = replace(WHITESPACE, " ").trim()
    return if (line.length <= maxLength) line else line.take(maxLength - 1).trimEnd() + "…"
}
