package app.rafiq.data.push

import android.app.KeyguardManager
import android.content.Context
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Sends an approval decision triggered from a notification action and updates the notification
 * with the outcome. Runs from the background broadcast receiver, so it loads the session itself.
 *
 * When "confirm before approving" is enabled, an Approve is only sent once the device is unlocked.
 * Android delivers the tap right after the user enters the PIN, slightly before it stops
 * reporting the device as locked, so the handler waits up to [unlockWaitMs] for that. If the
 * device stays locked nothing is sent and the notification says so (opening the app from here is
 * not possible: Android 12+ blocks starting an activity from a notification's receiver).
 * Deny stays a single tap.
 */
class ApprovalActionHandler(
    context: Context,
    private val sessionStore: SessionStore,
    private val decide: suspend (approvalId: String, decision: Decision, clientDecisionId: String) -> Unit,
    private val notifier: RafiqNotifier = RafiqNotifier(context),
    private val log: RafiqLog = RafiqLog(),
    private val settingsRepository: SettingsRepository? = null,
    private val deviceLockedProvider: (() -> Boolean)? = null,
    private val unlockWaitMs: Long = UNLOCK_WAIT_MS,
) {
    private val appContext: Context = context.applicationContext

    suspend fun handle(
        approvalId: String,
        decision: Decision,
        clientDecisionId: String,
        notificationId: Int,
        title: String,
        hasHiddenPart: Boolean = false,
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
        if (decision == Decision.APPROVE && confirmBeforeApprove() && !awaitUnlocked()) {
            log.info(
                TAG,
                "approve_needs_unlock approval_id=" + approvalId +
                    " notification_id=" + notificationId,
            )
            notifier.postApprovalNeedsUnlock(notificationId, approvalId, title)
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
            notifier.postApprovalDecided(notificationId, title, decision, approvalId)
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
                notifier.postApprovalGone(notificationId, title, approvalId)
            } else {
                log.warn(TAG, "Approval action failed: " + e.code + " (" + e.httpStatus + ")")
                log.info(
                    TAG,
                    "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                        " result_code=http_" + e.httpStatus + " result=failed",
                )
                notifier.postApprovalDecisionFailed(notificationId, approvalId, title, hasHiddenPart)
            }
        } catch (t: Throwable) {
            log.error(TAG, "approval_action_failed error=" + t::class.simpleName, t)
            log.info(
                TAG,
                "approval_action_outcome approval_id=" + approvalId + " decision=" + decisionLabel +
                    " result_code=error result=failed",
            )
            notifier.postApprovalDecisionFailed(notificationId, approvalId, title, hasHiddenPart)
        }
    }

    private suspend fun confirmBeforeApprove(): Boolean {
        val repo = settingsRepository ?: return false
        return try {
            repo.settings.first().confirmBeforeApprove
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.warn(TAG, "confirm_before_approve_lookup_failed error=" + t::class.simpleName)
            // Fail closed: if the setting cannot be read, ask for the in-app gate rather than
            // silently approving without the user's configured confirmation.
            true
        }
    }

    private suspend fun awaitUnlocked(): Boolean {
        var waited = 0L
        while (isDeviceLocked()) {
            if (waited >= unlockWaitMs) return false
            delay(UNLOCK_POLL_MS)
            waited += UNLOCK_POLL_MS
        }
        if (waited > 0) log.info(TAG, "approve_waited_for_unlock ms=" + waited)
        return true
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

    companion object {
        private const val TAG = "ApprovalAction"

        // Well inside the 10 seconds a broadcast receiver may run.
        private const val UNLOCK_WAIT_MS = 5_000L
        private const val UNLOCK_POLL_MS = 100L
    }
}
