package app.rafiq.data.push

import android.content.Intent

/** For this commit only: everything as before, so that the new tests show what was wrong. */
internal const val OLD_BEHAVIOUR = true

/** Where a tapped alert leads. [Home] is also the answer to anything that doesn't look right. */
data class AlertTarget(
    val destination: String,
    val taskId: String? = null,
    val approvalId: String? = null,
) {
    companion object {
        val Home = AlertTarget(RafiqNotifier.DESTINATION_TASKS)

        // contracts.md: ids are prefixed ULIDs.
        private const val ULID = "[0-9A-HJKMNP-TV-Z]{26}"
        private val TASK_ID = Regex("tsk_$ULID")
        private val APPROVAL_ID = Regex("apr_$ULID")

        /**
         * Reads the tap. Any app can start the main screen, so ids are only accepted in the form
         * the server gives them; one id of another form makes the whole tap open Home. Null when
         * the app was opened in the usual way, or from Recents with the intent of an old tap.
         */
        fun from(intent: Intent?): AlertTarget? {
            val destination = intent?.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION) ?: return null
            if (OLD_BEHAVIOUR) return AlertTarget(destination)
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            val taskId = intent.getStringExtra(RafiqNotifier.EXTRA_TASK_ID)
            val approvalId = intent.getStringExtra(RafiqNotifier.EXTRA_APPROVAL_ID)
            if (taskId != null && !TASK_ID.matches(taskId)) return Home
            if (approvalId != null && !APPROVAL_ID.matches(approvalId)) return Home
            return AlertTarget(destination, taskId, approvalId)
        }
    }
}

/** The screen a tap ends on. */
sealed interface AlertPlace {
    data class Tab(val destination: String) : AlertPlace
    data class TaskPage(val taskId: String, val approvalId: String? = null) : AlertPlace
}

/**
 * Finds the task behind a tap. [awaitTask] says whether the phone has the task, waiting a moment
 * for the first sync when it doesn't; a task the phone never hears of opens the tab instead.
 */
suspend fun AlertTarget.findPlace(
    taskOfApproval: suspend (String) -> String?,
    awaitTask: suspend (String) -> Boolean,
): AlertPlace {
    val task = approvalId?.let { taskOfApproval(it) } ?: taskId
    return if (task != null && awaitTask(task)) {
        AlertPlace.TaskPage(task, approvalId)
    } else {
        AlertPlace.Tab(destination)
    }
}
