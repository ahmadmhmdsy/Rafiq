package app.rafiq.data.push

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.rafiq.RafiqApplication
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.data.RafiqLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

/** Epoch milliseconds of a server time, or null when it can't be read. */
internal fun epochMsOrNull(iso: String): Long? =
    runCatching { Instant.parse(iso.trim()).toEpochMilli() }.getOrNull()

/** Reminds the user of an approval that is still undecided. */
interface ApprovalReminders {
    fun schedule(approval: Approval)
    fun cancel(approvalId: String)
}

/** A stretch of time in which Android may deliver one reminder. */
data class ReminderSlot(val name: String, val startMs: Long, val windowMs: Long)

/**
 * One reminder around half the time and one around 5 minutes before the end. Android gives an app
 * without the exact-alarm permission a window of at least 10 minutes, so each window is laid around
 * its moment, and the last one closes 2 minutes before the end. An approval with less than
 * 20 minutes gets no reminder at half time: the two would come together.
 */
internal fun reminderSlots(createdAtMs: Long, expiresAtMs: Long, nowMs: Long): List<ReminderSlot> {
    val total = expiresAtMs - createdAtMs
    val half = ReminderSlot(SLOT_HALF, createdAtMs + total / 2 - WINDOW_MS / 2, WINDOW_MS)
    val last = ReminderSlot(SLOT_LAST, expiresAtMs - 2 * MINUTE_MS - WINDOW_MS, WINDOW_MS)
    return listOfNotNull(half.takeIf { total >= 20 * MINUTE_MS }, last).filter { it.startMs > nowMs }
}

private const val MINUTE_MS = 60_000L
private const val WINDOW_MS = 10 * MINUTE_MS
private const val SLOT_HALF = "half"
private const val SLOT_LAST = "last"

/** Inexact alarms, so no permission is needed. In deep sleep Android may hold them back. */
class AlarmApprovalReminders(
    context: Context,
    private val log: RafiqLog = RafiqLog(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : ApprovalReminders {
    private val appContext = context.applicationContext
    private val alarms: AlarmManager? = appContext.getSystemService(AlarmManager::class.java)

    override fun schedule(approval: Approval) {
        val created = epochMsOrNull(approval.createdAt) ?: return
        val expires = epochMsOrNull(approval.expiresAt) ?: return
        val slots = reminderSlots(created, expires, nowMs())
        for (slot in slots) {
            val operation = pendingIntent(approval.id, slot.name, PendingIntent.FLAG_UPDATE_CURRENT) ?: continue
            alarms?.setWindow(AlarmManager.RTC_WAKEUP, slot.startMs, slot.windowMs, operation)
        }
        log.info(TAG, "reminders_scheduled approval_id=" + approval.id + " count=" + slots.size)
    }

    override fun cancel(approvalId: String) {
        for (slot in listOf(SLOT_HALF, SLOT_LAST)) {
            val operation = pendingIntent(approvalId, slot, PendingIntent.FLAG_NO_CREATE) ?: continue
            alarms?.cancel(operation)
            operation.cancel()
        }
    }

    private fun pendingIntent(approvalId: String, slot: String, flag: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            appContext,
            0,
            Intent(appContext, ApprovalReminderReceiver::class.java).apply {
                action = ApprovalReminderReceiver.ACTION_REMIND
                // Makes the alarms of two approvals, and the two of one approval, different.
                data = Uri.parse("rafiq://reminder/" + Uri.encode(approvalId) + "/" + slot)
                putExtra(ApprovalReminderReceiver.EXTRA_APPROVAL_ID, approvalId)
            },
            flag or PendingIntent.FLAG_IMMUTABLE,
        )

    private companion object {
        const val TAG = "ApprovalReminders"
    }
}

/**
 * Decides whether a due reminder is still needed. The approval may have been decided on the PC, so
 * the server is asked first; only when it can't be reached does the phone's own copy count.
 */
class ApprovalReminderHandler(
    private val isPaired: suspend () -> Boolean,
    private val localApproval: suspend (String) -> Approval?,
    private val pendingOnServer: suspend () -> List<Approval>,
    private val notifier: RafiqNotifier,
    private val log: RafiqLog = RafiqLog(),
    private val serverTimeoutMs: Long = 5_000L,
) {
    suspend fun handle(approvalId: String) {
        if (!isPaired()) return
        val local = localApproval(approvalId)
        if (local != null && local.state != ApprovalState.PENDING) {
            notifier.clearApproval(approvalId)
            return
        }
        val onServer = withTimeoutOrNull(serverTimeoutMs) {
            try {
                pendingOnServer()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                log.warn(TAG, "reminder_server_check_failed error=" + e::class.simpleName)
                null
            }
        }
        val approval = if (onServer == null) local else onServer.firstOrNull { it.id == approvalId }
        when {
            approval != null -> notifier.remindOfApproval(approval)
            onServer != null -> notifier.clearApproval(approvalId)
        }
    }

    private companion object {
        const val TAG = "ApprovalReminders"
    }
}

class ApprovalReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REMIND) return
        val approvalId = intent.getStringExtra(EXTRA_APPROVAL_ID) ?: return
        val container = (context.applicationContext as? RafiqApplication)?.container ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                container.approvalReminderHandler.handle(approvalId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                container.rafiqLog.error(TAG, "reminder_failed approval_id=" + approvalId, t)
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ApprovalReminders"
        const val ACTION_REMIND = "app.rafiq.action.APPROVAL_REMINDER"
        const val EXTRA_APPROVAL_ID = "approval_id"
    }
}
