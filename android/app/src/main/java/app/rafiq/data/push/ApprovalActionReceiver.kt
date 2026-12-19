package app.rafiq.data.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rafiq.RafiqApplication
import app.rafiq.core.contracts.Decision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Handles the Approve / Deny actions on an approval notification (works from the lock screen). */
class ApprovalActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_APPROVAL_DECISION) return
        val approvalId = intent.getStringExtra(EXTRA_APPROVAL_ID) ?: return
        val decision = when (intent.getStringExtra(EXTRA_DECISION)) {
            DECISION_APPROVE -> Decision.APPROVE
            DECISION_DENY -> Decision.DENY
            else -> return
        }
        val clientDecisionId = intent.getStringExtra(EXTRA_CLIENT_DECISION_ID) ?: return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: approvalId
        val app = context.applicationContext as? RafiqApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                app.container.approvalActionHandler.handle(
                    approvalId = approvalId,
                    decision = decision,
                    clientDecisionId = clientDecisionId,
                    notificationId = notificationId,
                    title = title,
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_APPROVAL_DECISION = "app.rafiq.action.APPROVAL_DECISION"
        const val EXTRA_APPROVAL_ID = "approval_id"
        const val EXTRA_DECISION = "decision"
        const val EXTRA_CLIENT_DECISION_ID = "client_decision_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
        const val EXTRA_TITLE = "title"
        const val DECISION_APPROVE = "approve"
        const val DECISION_DENY = "deny"
    }
}
