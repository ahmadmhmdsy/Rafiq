package app.rafiq.data.push

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.rafiq.MainActivity
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Sends an approval decision triggered from a notification action and updates the notification
 * with the outcome. Runs from the background broadcast receiver, so it loads the session itself.
 *
 * When "confirm before approving" is enabled, an Approve that arrives while the device is still
 * locked is not sent: the app is opened on the approval instead, where the existing in-app lock
 * gate asks the user to unlock. Deny stays a single tap.
 */
class ApprovalActionHandler(
    context: Context,
    private val sessionStore: SessionStore,
    private val decide: suspend (approvalId: String, decision: Decision, clientDecisionId: String) -> Unit,
    private val notifier: RafiqNotifier = RafiqNotifier(context),
    private val log: RafiqLog = RafiqLog(),
    private val settingsRepository: SettingsRepository? = null,
    private val deviceLockedProvider: (() -> Boolean)? = null,
    private val openApproval: ((String) -> Unit)? = null,
) {
    private val appContext: Context = context.applicationContext

    suspend fun handle(
        approvalId: String,
        decision: Decision,
        clientDecisionId: String,
        notificationId: Int,
        title: String,
    ) {
        val decisionLabel = decision.name.lowercase()
        log.info(
            TAG,
            "approval_action_start approval_id=" + approvalId + " decision=" + decisionLabel +
                " notification_id=" + notificationId,
        )
        if (sessionStore.load() == null) {
            log.warn(TAG, "Ignoring notification decision: not paired")
            log.info(
                TAG,
                "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                    " result_code=not_paired",
            )
            return
        }
        if (decision == Decision.APPROVE && confirmBeforeApprove() && isDeviceLocked()) {
            log.info(
                TAG,
                "approve_needs_unlock approval_id=" + approvalId +
                    " notification_id=" + notificationId,
            )
            openApprovalScreen(approvalId)
            log.info(
                TAG,
                "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                    " result_code=needs_unlock",
            )
            return
        }
        try {
            decide(approvalId, decision, clientDecisionId)
            log.info(
                TAG,
                "Approval " + approvalId + " " + decisionLabel + " from notification",
            )
            log.info(
                TAG,
                "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                    " result_code=ok",
            )
            notifier.postApprovalDecided(notificationId, title, decision)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ApiException) {
            if (e.httpStatus == 404 || e.httpStatus == 409 || e.httpStatus == 410) {
                log.info(TAG, "Approval " + approvalId + " is no longer pending (" + e.httpStatus + ")")
                log.info(
                    TAG,
                    "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                        " result_code=http_" + e.httpStatus + " result=gone",
                )
                notifier.postApprovalGone(notificationId, title)
            } else {
                log.warn(TAG, "Approval action failed: " + e.code + " (" + e.httpStatus + ")")
                log.info(
                    TAG,
                    "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                        " result_code=http_" + e.httpStatus + " result=failed",
                )
                notifier.postApprovalDecisionFailed(notificationId, approvalId, title)
            }
        } catch (t: Throwable) {
            log.warn(TAG, "Approval action failed: " + t::class.simpleName + ": " + (t.message ?: ""))
            log.info(
                TAG,
                "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                    " result_code=error result=failed",
            )
            notifier.postApprovalDecisionFailed(notificationId, approvalId, title)
        }
    }

    private fun confirmBeforeApprove(): Boolean {
        val repo = settingsRepository ?: return false
        return try {
            runBlocking { repo.settings.first().confirmBeforeApprove }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.warn(TAG, "confirm_before_approve_lookup_failed error=" + t::class.simpleName)
            // Fail closed: if the setting cannot be read, ask for the in-app gate rather than
            // silently approving without the user's configured confirmation.
            true
        }
    }

    private fun isDeviceLocked(): Boolean {
        val provider = deviceLockedProvider
        if (provider != null) return provider()
        return try {
            val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (keyguard == null) {
                log.warn(TAG, "device_lock_lookup_unavailable")
                true
            } else {
                keyguard.isDeviceLocked
            }
        } catch (t: Throwable) {
            log.warn(TAG, "device_lock_lookup_failed error=" + t::class.simpleName)
            true
        }
    }

    private fun openApprovalScreen(approvalId: String) {
        val custom = openApproval
        if (custom != null) {
            custom(approvalId)
            return
        }
        try {
            val intent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK
                data = Uri.parse("rafiq://open/" + RafiqNotifier.DESTINATION_APPROVALS)
                putExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION, RafiqNotifier.DESTINATION_APPROVALS)
                putExtra(RafiqNotifier.EXTRA_APPROVAL_ID, approvalId)
            }
            appContext.startActivity(intent)
        } catch (t: Throwable) {
            log.warn(
                TAG,
                "open_approval_failed approval_id=" + approvalId + " error=" + t::class.simpleName,
            )
        }
    }

    companion object {
        private const val TAG = "ApprovalAction"
    }
}
