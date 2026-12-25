package app.rafiq.data.push

import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.ApprovalDao
import app.rafiq.data.local.TaskDao
import app.rafiq.data.local.toDomain
import kotlinx.coroutines.flow.first

/**
 * Keeps the alerts in step with what is still open. Opening the app clears only what is decided or
 * no longer true; a task's alert goes when its page is opened, the brief's when Chat is opened.
 */
class AlertKeeper(
    private val notifier: RafiqNotifier,
    private val approvalDao: ApprovalDao,
    private val taskDao: TaskDao,
    private val log: RafiqLog = RafiqLog(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun onAppForeground() {
        if (OLD_BEHAVIOUR) return notifier.cancelAll()
        for (alert in notifier.activeAlerts()) {
            val settled = when (alert.kind) {
                AlertKind.APPROVAL -> alert.approvalId?.let { isSettled(it) } ?: true
                AlertKind.TASK -> alert.taskId?.let { hasMovedOn(it, alert.needsYou) } ?: true
                AlertKind.BRIEF, AlertKind.SCHEDULED -> false
                // The app itself now shows what these say, or it is already done.
                AlertKind.PASSING -> true
            }
            when {
                !settled -> Unit
                alert.kind == AlertKind.APPROVAL && alert.approvalId != null -> notifier.clearApproval(alert.approvalId)
                else -> notifier.clear(alert)
            }
        }
    }

    /** Shows the open approvals again without a sound: a tap or a swipe is not a decision. */
    suspend fun onAppBackground() {
        if (OLD_BEHAVIOUR) return
        val open = approvalDao.observePending().first().map { it.toDomain() }
            .filter { approval -> epochMsOrNull(approval.expiresAt)?.let { it > nowMs() } ?: true }
        val shown = notifier.activeAlerts().mapNotNull { it.approvalId }.toSet()
        val restored = open.filter { it.id !in shown }.count { notifier.restoreApproval(it) }
        if (open.isNotEmpty()) {
            log.info(TAG, "alerts_restored open=" + open.size + " restored=" + restored)
        }
    }

    private suspend fun isSettled(approvalId: String): Boolean {
        // Not on this phone yet: the alert came straight from the server, so it is still open.
        val approval = approvalDao.getById(approvalId) ?: return false
        return approval.state != ApprovalState.PENDING ||
            epochMsOrNull(approval.expiresAt)?.let { it <= nowMs() } ?: false
    }

    private suspend fun hasMovedOn(taskId: String, neededYou: Boolean): Boolean = when (taskDao.getById(taskId)?.state) {
        TaskState.WORKING, TaskState.CANCELLED -> true
        TaskState.DONE -> neededYou
        else -> false
    }

    private companion object {
        const val TAG = "AlertKeeper"
    }
}
