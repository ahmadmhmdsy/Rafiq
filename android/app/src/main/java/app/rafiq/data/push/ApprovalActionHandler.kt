package app.rafiq.data.push

import android.content.Context
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import kotlinx.coroutines.CancellationException

/**
 * Sends an approval decision triggered from a notification action and updates the notification
 * with the outcome. Runs from the background broadcast receiver, so it loads the session itself.
 */
class ApprovalActionHandler(
    context: Context,
    private val sessionStore: SessionStore,
    private val decide: suspend (approvalId: String, decision: Decision, clientDecisionId: String) -> Unit,
    private val notifier: RafiqNotifier = RafiqNotifier(context),
    private val log: RafiqLog = RafiqLog(),
) {
    suspend fun handle(
        approvalId: String,
        decision: Decision,
        clientDecisionId: String,
        notificationId: Int,
        title: String,
    ) {
        if (sessionStore.load() == null) {
            log.warn(TAG, "Ignoring notification decision: not paired")
            return
        }
        try {
            decide(approvalId, decision, clientDecisionId)
            log.info(TAG, "Approval " + approvalId + " " + decision.name.lowercase() + " from notification")
            notifier.postApprovalDecided(notificationId, title, decision)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ApiException) {
            if (e.httpStatus == 404 || e.httpStatus == 409 || e.httpStatus == 410) {
                log.info(TAG, "Approval " + approvalId + " is no longer pending (" + e.httpStatus + ")")
                notifier.postApprovalGone(notificationId, title)
            } else {
                log.warn(TAG, "Approval action failed: " + e.code + " (" + e.httpStatus + ")")
                notifier.postApprovalDecisionFailed(notificationId, approvalId, title)
            }
        } catch (t: Throwable) {
            log.warn(TAG, "Approval action failed: " + t::class.simpleName + ": " + (t.message ?: ""))
            notifier.postApprovalDecisionFailed(notificationId, approvalId, title)
        }
    }

    companion object {
        private const val TAG = "ApprovalAction"
    }
}
