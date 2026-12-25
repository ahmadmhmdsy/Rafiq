package app.rafiq.data.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.text.BidiFormatter
import androidx.core.text.TextDirectionHeuristicsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.rafiq.MainActivity
import app.rafiq.R
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.ApprovalDao
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.net.ConnectionStatus
import app.rafiq.data.net.RafiqConnectionService
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.hiddenCharacterCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

/**
 * Present in the coroutine context while an unfinished push catch-up applies its events: the
 * "could not load" alert must then stay, because the pushed event has not been read yet.
 */
internal object KeepMissedAlert : CoroutineContext.Element, CoroutineContext.Key<KeepMissedAlert> {
    override val key: CoroutineContext.Key<*> get() = this
}

/** What an alert is about, stored in the alert itself so that it is still known after a restart. */
enum class AlertKind {
    /** An approval that waits for a decision. */
    APPROVAL,
    TASK,
    BRIEF,
    SCHEDULED,

    /** Everything that opening the app answers: a sent decision, a notice, "could not load". */
    PASSING,
}

/** One alert that is on the phone now. */
data class ActiveAlert(
    val notificationId: Int,
    val kind: AlertKind,
    val taskId: String?,
    val approvalId: String?,
    val needsYou: Boolean,
)

/**
 * Turns synced server events into local Android notifications:
 *  - approval.requested -> high-priority notification with Approve / Deny actions, or Open / Deny
 *    when the server had to hide part of the input
 *  - task.updated (needs_you / blocked / failed / done) -> task alert, unless an approval for that
 *    task is already being shown in the same batch; the server.notice mirroring a just-posted
 *    blocked task alert is suppressed (the event and in-app notice remain)
 *  - brief.posted -> morning brief notification
 *
 * The same event batch can arrive twice (push wake-up and the WebSocket catch-up while the
 * process is still alive); notifications use stable ids derived from the approval id or event
 * seq, so the second pass replaces the first instead of duplicating it.
 */
class RafiqNotifier(
    context: Context,
    private val log: RafiqLog = RafiqLog(),
    private val settingsRepository: SettingsRepository? = null,
    private val approvalLookup: (suspend (String) -> ApprovalState?)? = null,
    private val approvalDao: ApprovalDao? = null,
    private val database: RafiqDatabase? = null,
    private val approvalStateLookup: (suspend (String) -> ApprovalState?)? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val postNotification: ((Int, Notification) -> Unit)? = null,
    private val reminders: ApprovalReminders? = null,
) {
    private val appContext: Context = context.applicationContext
    private val manager = NotificationManagerCompat.from(appContext)
    private val locallyResolvedApprovalIds = ConcurrentHashMap.newKeySet<String>()

    /** Approvals shown from [notifyForPendingApproval]; their log event must not show them again. */
    private val directlyShownApprovalIds = ConcurrentHashMap.newKeySet<String>()
    private val recentBlockedTasks = ConcurrentHashMap<String, RecentBlockedTask>()

    private data class RecentBlockedTask(
        val title: String,
        val reason: String?,
        val postedAtMs: Long,
    )

    constructor(context: Context, log: RafiqLog, approvalDao: ApprovalDao) :
        this(context, log, null, null, approvalDao, null, null)

    constructor(context: Context, log: RafiqLog, database: RafiqDatabase) :
        this(context, log, null, null, null, database, null)

    constructor(context: Context, log: RafiqLog, approvalLookup: suspend (String) -> ApprovalState?) :
        this(context, log, null, approvalLookup, null, null, null)

    fun ensureChannels(context: Context = appContext) {
        val approvals = NotificationChannel(
            CHANNEL_APPROVALS,
            context.getString(R.string.notification_channel_approvals),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notification_channel_approvals_desc)
            enableVibration(true)
        }
        val tasks = NotificationChannel(
            CHANNEL_TASKS,
            context.getString(R.string.notification_channel_tasks),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_tasks_desc)
        }
        val brief = NotificationChannel(
            CHANNEL_BRIEF,
            context.getString(R.string.notification_channel_brief),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_brief_desc)
        }
        val connection = NotificationChannel(
            CHANNEL_CONNECTION,
            context.getString(R.string.notification_channel_connection),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_connection_desc)
            setShowBadge(false)
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            log.warn(TAG, "notification_channels_unavailable")
            return
        }
        manager.createNotificationChannels(listOf(approvals, tasks, brief, connection))
        val locale = context.resources.configuration.locales[0]?.toLanguageTag() ?: "und"
        log.info(TAG, "notification_channels_ensured locale=" + locale)
    }

    /**
     * Called from the sync layer: only shows system notifications while the app is in the
     * background, so events applied in the foreground stay in the in-app UI.
     */
    suspend fun notifyForBackgroundEvents(events: List<Event>): List<Int> {
        // Events arrived, so the real alerts replace the "could not load" placeholder.
        if (events.isNotEmpty() && currentCoroutineContext()[KeepMissedAlert] == null) cancelMissedAlert()
        clearSettled(events)
        if (isAppInForeground()) {
            val approvalIds = events.mapNotNull { approvalIdFrom(it) }.distinct().joinToString(",")
            log.info(
                TAG,
                "notify_skip_foreground events=" + events.size +
                    " approval_ids=" + approvalIds.ifEmpty { "-" },
            )
            return emptyList()
        }
        val (old, recent) = events.partition { isOldNews(it) }
        val summary = if (old.any { wouldAlert(it) } && postOldUpdates()) listOf(OLD_UPDATES_ID) else emptyList()
        return summary + notifyForEvents(recent)
    }

    /** Takes down the alerts that these events answer, also while the app is open. */
    private fun clearSettled(events: List<Event>) {
        if (OLD_BEHAVIOUR) return
        for (event in events) {
            when (event.kind) {
                EventKinds.APPROVAL_RESOLVED -> approvalIdFrom(event)?.let { clearApproval(it) }
                EventKinds.TASK_UPDATED -> taskFrom(event)
                    ?.takeIf { it.state == TaskState.DONE || it.state !in NOTIFY_TASK_STATES }
                    ?.let { clearTaskAlerts(it.id) }
            }
        }
    }

    /** More than a day old. An approval that can still be decided is never old. */
    private fun isOldNews(event: Event): Boolean {
        if (OLD_BEHAVIOUR) return false
        val now = nowMs()
        val happenedAt = epochMsOrNull(event.ts) ?: return false
        if (now - happenedAt <= OLD_NEWS_MS) return false
        val approval = if (event.kind == EventKinds.APPROVAL_REQUESTED) approvalFrom(event) else null
        return approval == null || epochMsOrNull(approval.expiresAt)?.let { it <= now } ?: true
    }

    private fun wouldAlert(event: Event): Boolean = when (event.kind) {
        EventKinds.APPROVAL_REQUESTED, EventKinds.BRIEF_POSTED, EventKinds.SERVER_NOTICE -> true
        EventKinds.TASK_UPDATED -> taskFrom(event)?.state in NOTIFY_TASK_STATES
        else -> false
    }

    /** The alerts on the phone now, without the permanent connection notification. */
    fun activeAlerts(): List<ActiveAlert> {
        val active = try {
            appContext.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty()
        } catch (t: Throwable) {
            log.warn(TAG, "active_alerts_unavailable error=" + t::class.simpleName)
            return emptyList()
        }
        return active.filter { it.id != RafiqConnectionService.NOTIFICATION_ID }.map { shown ->
            val extras = shown.notification.extras
            ActiveAlert(
                notificationId = shown.id,
                // Alerts from before this was stored count as passing; open approvals come back.
                kind = AlertKind.entries.firstOrNull { it.name == extras.getString(ALERT_KIND) } ?: AlertKind.PASSING,
                taskId = extras.getString(ALERT_TASK_ID),
                approvalId = extras.getString(ALERT_APPROVAL_ID),
                needsYou = extras.getBoolean(ALERT_NEEDS_YOU),
            )
        }
    }

    fun clear(alert: ActiveAlert) = cancel(alert.notificationId)

    /** The approval is decided or over: no alert and no reminder for it any more. */
    fun clearApproval(approvalId: String) {
        locallyResolvedApprovalIds.add(approvalId)
        reminders?.cancel(approvalId)
        cancel(approvalNotificationId(approvalId))
    }

    /** The task's page was opened, or the task went on. Its open approvals keep their alerts. */
    fun clearTaskAlerts(taskId: String) =
        activeAlerts().filter { it.kind == AlertKind.TASK && it.taskId == taskId }.forEach { clear(it) }

    fun clearBriefAlerts() = activeAlerts().filter { it.kind == AlertKind.BRIEF }.forEach { clear(it) }

    /** Puts the alert of an open approval back without a sound. */
    suspend fun restoreApproval(approval: Approval): Boolean {
        if (isAppInForeground() || isApprovalLocallyResolved(approval.id)) return false
        return postApprovalRequest(approval, approvalNotificationId(approval.id), ApprovalAlert.RESTORED)
    }

    /** Alerts again, with a sound, for an approval that is still open and has time left. */
    suspend fun remindOfApproval(approval: Approval): Boolean {
        if (OLD_BEHAVIOUR) return false
        if (isAppInForeground() || isApprovalLocallyResolved(approval.id)) return false
        val expiresAt = epochMsOrNull(approval.expiresAt) ?: return false
        if (expiresAt - nowMs() < MIN_REMINDER_LEFT_MS) return false
        return postApprovalRequest(approval, approvalNotificationId(approval.id), ApprovalAlert.REMINDER)
    }

    private enum class ApprovalAlert(val logName: String) {
        NEW("requested"),
        RESTORED("restored"),
        REMINDER("reminder"),
    }

    private fun postOldUpdates(): Boolean {
        val body = appContext.getString(R.string.notification_old_updates_body)
        val notification = baseBuilder(CHANNEL_TASKS)
            .setContentTitle(appContext.getString(R.string.notification_old_updates_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, OLD_UPDATES_ID))
            .about(AlertKind.PASSING)
            .build()
        return notify(OLD_UPDATES_ID, notification, "old_updates")
    }

    /**
     * Posts the alert for a pending approval that was fetched directly instead of read from the
     * event log. Returns the notification id, or null when nothing new was shown.
     */
    suspend fun notifyForPendingApproval(approval: Approval): Int? {
        val skip = when {
            approval.state != ApprovalState.PENDING || isApprovalLocallyResolved(approval.id) -> "resolved"
            approval.id in directlyShownApprovalIds -> "already_shown"
            isAppInForeground() -> "foreground"
            else -> null
        }
        if (skip != null) {
            log.info(TAG, "notify_direct_skip reason=" + skip + " approval_id=" + approval.id)
            return null
        }
        val notificationId = approvalNotificationId(approval.id)
        if (!postApprovalRequest(approval, notificationId)) return null
        directlyShownApprovalIds.add(approval.id)
        return notificationId
    }

    /** Posts notifications for the relevant events in [events] and returns the posted ids. */
    suspend fun notifyForEvents(events: List<Event>): List<Int> {
        if (events.isEmpty()) return emptyList()

        val resolvedApprovalIds = events.asSequence()
            .filter { it.kind == EventKinds.APPROVAL_RESOLVED }
            .mapNotNull { approvalIdFrom(it) }
            .toSet()
        locallyResolvedApprovalIds.addAll(resolvedApprovalIds)
        val requestedApprovals = events.asSequence()
            .filter { it.kind == EventKinds.APPROVAL_REQUESTED }
            .mapNotNull { approvalFrom(it) }
            .toList()
        val requestedApprovalIds = events.asSequence()
            .filter { it.kind == EventKinds.APPROVAL_REQUESTED }
            .mapNotNull { approvalIdFrom(it) }
            .toSet()
        // A stale approval.requested can be newer by seq while the local DB already knows the
        // approval was resolved (e.g. a worker raced a resolution applied elsewhere). Never post
        // a notification for an approval that is already resolved, and cancel an existing one.
        val locallyResolvedIds = mutableSetOf<String>()
        for (approvalId in requestedApprovalIds) {
            if (approvalId !in resolvedApprovalIds && isApprovalLocallyResolved(approvalId)) {
                locallyResolvedIds.add(approvalId)
            }
        }
        requestedApprovals
            .filter { it.state != ApprovalState.PENDING }
            .forEach { locallyResolvedIds.add(it.id) }
        val pendingApprovalTaskIds = requestedApprovals.asSequence()
            .filter {
                it.state == ApprovalState.PENDING &&
                    it.id !in resolvedApprovalIds &&
                    it.id !in locallyResolvedIds
            }
            .map { it.taskId }
            .toMutableSet()

        val posted = mutableListOf<Int>()
        for (event in events) {
            when (event.kind) {
                EventKinds.APPROVAL_RESOLVED -> {
                    approvalIdFrom(event)?.let { clearApproval(it) }
                }

                EventKinds.APPROVAL_REQUESTED -> {
                    val approval = approvalFrom(event)
                    val approvalId = approval?.id ?: approvalIdFrom(event) ?: continue
                    if (approvalId in resolvedApprovalIds) continue
                    val notificationId = approvalNotificationId(approvalId)
                    if (approvalId in locallyResolvedIds) {
                        clearApproval(approvalId)
                        log.info(TAG, "notify_skip_resolved approval_id=" + approvalId)
                        continue
                    }
                    if (approval == null || approval.state != ApprovalState.PENDING) continue
                    if (approvalId in directlyShownApprovalIds) {
                        // It may have been decided or swiped away since; showing it again would undo that.
                        log.info(TAG, "notify_skip_already_shown approval_id=" + approvalId)
                        continue
                    }
                    if (postApprovalRequest(approval, notificationId)) {
                        posted.add(notificationId)
                    }
                }

                EventKinds.TASK_UPDATED -> {
                    val task = taskFrom(event) ?: continue
                    if (task.state !in NOTIFY_TASK_STATES) continue
                    if (task.id in pendingApprovalTaskIds) continue
                    // Mirrors server notify.wants(): a needs_you task waiting on an approval is
                    // covered by approval.requested even when the two events arrive in separate
                    // batches (WebSocket applies one event per batch, unlike push catch-up).
                    if (task.state == TaskState.NEEDS_YOU && task.needsYouReason == APPROVAL_REASON) {
                        continue
                    }
                    val notificationId = eventNotificationId(event.seq)
                    if (postTaskUpdate(task, notificationId)) {
                        rememberBlockedTask(task)
                        posted.add(notificationId)
                    }
                }

                EventKinds.BRIEF_POSTED -> {
                    val brief = briefFrom(event) ?: continue
                    if (brief.isBlank()) continue
                    val notificationId = eventNotificationId(event.seq)
                    if (postBrief(brief, notificationId)) {
                        posted.add(notificationId)
                    }
                }

                EventKinds.SERVER_NOTICE -> {
                    val text = serverNoticeFrom(event) ?: continue
                    val noticeTaskId = event.taskId ?: event.data.string("task_id")
                    if (isDuplicateBlockedTaskNotice(noticeTaskId, text)) {
                        log.info(
                            TAG,
                            "notify_skip_duplicate_task_notice task_id=" + noticeTaskId +
                                " notice_seq=" + event.seq,
                        )
                        continue
                    }
                    // An early stop sends the task and then a notice that says why: one alert, the
                    // notice in the place of the task's, instead of two for the same stop.
                    val earlier = noticeTaskId?.takeIf { !OLD_BEHAVIOUR }?.let { taskId ->
                        activeAlerts().firstOrNull { it.kind == AlertKind.TASK && it.taskId == taskId && it.needsYou }
                    }
                    val notificationId = earlier?.notificationId ?: eventNotificationId(event.seq)
                    if (postServerNotice(text, notificationId, noticeTaskId, needsYou = earlier != null)) {
                        if (notificationId !in posted) posted.add(notificationId)
                    }
                }
            }
        }
        return posted
    }

    /** Replaces an approval notification after the user approved or denied it from the shade. */
    fun postApprovalDecided(notificationId: Int, title: String, decision: Decision, approvalId: String? = null) {
        approvalId?.let { reminders?.cancel(it) }
        val resultRes = if (decision == Decision.APPROVE) {
            R.string.notification_approval_approved
        } else {
            R.string.notification_approval_denied
        }
        val result = appContext.getString(resultRes)
        val notification = baseBuilder(CHANNEL_APPROVALS)
            .setContentTitle(title)
            .setContentText(result)
            .setSubText(appContext.getString(R.string.notification_approval_decided))
            .setStyle(NotificationCompat.BigTextStyle().bigText(result))
            .setContentIntent(openAppPendingIntent(DESTINATION_APPROVALS, notificationId))
            .about(AlertKind.PASSING)
            .build()
        notify(notificationId, notification, "approval_decided")
    }

    /** Keeps the actions so the user can retry when the decision could not reach the server. */
    suspend fun postApprovalDecisionFailed(
        notificationId: Int,
        approvalId: String,
        title: String,
        hasHiddenPart: Boolean = false,
    ) = postApprovalStillPending(
        notificationId,
        approvalId,
        title,
        R.string.notification_approval_failed,
        "approval_decision_failed",
        hasHiddenPart,
    )

    /** Approve was tapped but the device stayed locked, so nothing was sent; keep the buttons. */
    suspend fun postApprovalNeedsUnlock(notificationId: Int, approvalId: String, title: String) =
        postApprovalStillPending(
            notificationId, approvalId, title, R.string.notification_approval_needs_unlock, "approval_needs_unlock",
        )

    private suspend fun postApprovalStillPending(
        notificationId: Int,
        approvalId: String,
        title: String,
        textRes: Int,
        kind: String,
        hasHiddenPart: Boolean = false,
    ) {
        val text = appContext.getString(textRes)
        val confirm = confirmBeforeApprove()
        val notification = baseBuilder(CHANNEL_APPROVALS)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppPendingIntent(DESTINATION_APPROVALS, notificationId, approvalId))
            .addApprovalActions(approvalId, title, notificationId, confirm, hasHiddenPart)
            .about(AlertKind.APPROVAL, approvalId = approvalId)
            .build()
        notify(notificationId, notification, kind)
    }

    /** The server says the approval is already decided or expired; drop the action buttons. */
    fun postApprovalGone(notificationId: Int, title: String, approvalId: String? = null) {
        approvalId?.let { reminders?.cancel(it) }
        val gone = appContext.getString(R.string.notification_approval_gone)
        val notification = baseBuilder(CHANNEL_APPROVALS)
            .setContentTitle(title)
            .setContentText(gone)
            .setStyle(NotificationCompat.BigTextStyle().bigText(gone))
            .setContentIntent(openAppPendingIntent(DESTINATION_APPROVALS, notificationId))
            .about(AlertKind.PASSING)
            .build()
        notify(notificationId, notification, "approval_gone")
    }

    /**
     * A push arrived but its details could not be loaded (server unreachable). Says only that
     * Rafiq needs the user: the push payload carries no title, so nothing more is known here.
     * Skipped when the pushed approval already has its own alert.
     */
    fun postMissedAlert(pushKind: String, approvalId: String? = null): Boolean {
        if (approvalId != null && approvalId in directlyShownApprovalIds) return false
        if (isAppInForeground()) return false
        val isApproval = pushKind == EventKinds.APPROVAL_REQUESTED
        val body = appContext.getString(R.string.notification_missed_body)
        val notification = baseBuilder(if (isApproval) CHANNEL_APPROVALS else CHANNEL_TASKS)
            .setContentTitle(appContext.getString(R.string.notification_missed_title))
            .setContentText(body)
            // The text holds nothing private, and each missed push should make a sound again.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPublicVersion(null)
            .setOnlyAlertOnce(false)
            .setContentIntent(
                openAppPendingIntent(
                    if (isApproval) DESTINATION_APPROVALS else DESTINATION_TASKS,
                    MISSED_ALERT_ID,
                ),
            )
            .build()
        return notify(MISSED_ALERT_ID, notification, "missed_alert")
    }

    fun cancelMissedAlert() = cancel(MISSED_ALERT_ID)

    /** The permanent notification Android requires while Stay connected runs. */
    fun connectionNotification(status: ConnectionStatus, turnOff: PendingIntent): Notification {
        val text = when (status) {
            is ConnectionStatus.Connected ->
                appContext.getString(R.string.notification_connection_connected, status.serverName)
            ConnectionStatus.Reconnecting -> appContext.getString(R.string.notification_connection_reconnecting)
            is ConnectionStatus.Retrying ->
                appContext.getString(R.string.notification_connection_retrying, status.seconds.toInt())
            ConnectionStatus.WaitingForNetwork ->
                appContext.getString(R.string.notification_connection_waiting)
        }
        return NotificationCompat.Builder(appContext, CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_stat_rafiq)
            .setContentTitle(appContext.getString(R.string.notification_connection_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, RafiqConnectionService.NOTIFICATION_ID))
            .addAction(0, appContext.getString(R.string.notification_connection_stop), turnOff)
            .build()
    }

    /** Stay connected ended because the server no longer accepts this phone: say so. */
    fun postSignedOut() {
        val notification = baseBuilder(CHANNEL_TASKS)
            .setContentTitle(appContext.getString(R.string.notification_signed_out_title))
            .setContentText(appContext.getString(R.string.notification_signed_out_body))
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, SIGNED_OUT_ID))
            .build()
        notify(SIGNED_OUT_ID, notification, "signed_out")
    }

    /** A scheduled task did not start, or may not have. [message] says which. */
    fun postScheduledTaskProblem(scheduleId: String, title: String, message: String): Boolean {
        val notificationId = scheduledTaskNotificationId(scheduleId)
        val notification = baseBuilder(CHANNEL_TASKS)
            .setContentTitle(title)
            .setContentText(message)
            .setSubText(appContext.getString(R.string.scheduled_tasks_title))
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, notificationId))
            .about(AlertKind.SCHEDULED)
            .build()
        return notify(notificationId, notification, "scheduled_task_problem")
    }

    fun cancelAll() {
        activeAlerts().mapNotNull { it.approvalId }.forEach { reminders?.cancel(it) }
        manager.cancelAll()
    }

    private suspend fun postApprovalRequest(
        approval: Approval,
        notificationId: Int,
        alert: ApprovalAlert = ApprovalAlert.NEW,
    ): Boolean {
        val summary = approval.agent + " · " + approval.kind.name.lowercase()
        // Shown on an unlocked phone only; publicVersion is what a locked one shows.
        val command = approval.commandPreview()
        val commandLine = command?.let {
            BidiFormatter.getInstance().unicodeWrap(it.firstLine, TextDirectionHeuristicsCompat.LTR)
        }
        val reminder = if (alert == ApprovalAlert.REMINDER) {
            val expiresAt = DateFormat.getTimeFormat(appContext).format(Date(epochMsOrNull(approval.expiresAt) ?: nowMs()))
            appContext.getString(R.string.notification_approval_reminder, expiresAt)
        } else {
            null
        }
        val more = if (command?.hasMore == true) appContext.getString(R.string.notification_command_more) else null
        val details = if (commandLine != null) listOfNotNull(commandLine, more, summary) else listOf(approval.title)
        val confirm = confirmBeforeApprove()
        val builder = baseBuilder(CHANNEL_APPROVALS)
            .setContentTitle(approval.title)
            .setContentText(reminder ?: commandLine ?: summary)
            .setSubText(appContext.getString(R.string.notification_approval_title))
            .setStyle(
                NotificationCompat.BigTextStyle().bigText((listOfNotNull(reminder) + details).joinToString("\n")),
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(alert == ApprovalAlert.RESTORED)
            .setOnlyAlertOnce(alert != ApprovalAlert.REMINDER)
            .setContentIntent(
                openAppPendingIntent(DESTINATION_APPROVALS, notificationId, approval.id, approval.taskId),
            )
            .addApprovalActions(
                approval.id,
                approval.title,
                notificationId,
                confirm,
                hasHiddenPart = approval.hiddenCharacterCount() != null,
                taskId = approval.taskId,
            )
            .about(AlertKind.APPROVAL, taskId = approval.taskId, approvalId = approval.id)
        val posted = notify(notificationId, builder.build(), "approval_" + alert.logName)
        if (!OLD_BEHAVIOUR && posted && alert != ApprovalAlert.REMINDER) reminders?.schedule(approval)
        return posted
    }

    private fun postTaskUpdate(task: Task, notificationId: Int): Boolean {
        val titleRes = when (task.state) {
            TaskState.NEEDS_YOU -> R.string.notification_task_needs_you
            TaskState.BLOCKED -> R.string.notification_task_blocked
            TaskState.DONE -> R.string.notification_task_done
            else -> R.string.notification_task_failed
        }
        val contentTitle = task.title.takeIf { it.isNotBlank() } ?: task.id
        val reason = task.alertReason(appContext)
        val bigText = if (reason != null) contentTitle + "\n" + reason else contentTitle
        val builder = baseBuilder(CHANNEL_TASKS)
            .setContentTitle(appContext.getString(titleRes))
            .setContentText(contentTitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, notificationId, taskId = task.id))
            .about(AlertKind.TASK, taskId = task.id, needsYou = task.state == TaskState.NEEDS_YOU)
        if (task.agent.isNotBlank()) {
            builder.setSubText(task.agent)
        }
        return notify(notificationId, builder.build(), "task_updated:" + task.state.name.lowercase())
    }

    private fun postBrief(brief: String, notificationId: Int): Boolean {
        val notification = baseBuilder(CHANNEL_BRIEF)
            .setContentTitle(appContext.getString(R.string.notification_brief_title))
            .setContentText(briefSummary(brief))
            .setStyle(NotificationCompat.BigTextStyle().bigText(brief))
            .setContentIntent(openAppPendingIntent(DESTINATION_CHAT, notificationId))
            .about(AlertKind.BRIEF)
            .build()
        return notify(notificationId, notification, "brief_posted")
    }

    private fun postServerNotice(text: String, notificationId: Int, taskId: String?, needsYou: Boolean): Boolean {
        val titleRes = if (needsYou) R.string.notification_task_needs_you else R.string.app_name
        val notification = baseBuilder(CHANNEL_TASKS)
            .setContentTitle(appContext.getString(titleRes))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, notificationId, taskId = taskId))
            .about(if (taskId != null) AlertKind.TASK else AlertKind.PASSING, taskId = taskId, needsYou = needsYou)
            .build()
        return notify(notificationId, notification, "server_notice")
    }

    /** Approve is left out when part of the input is hidden: that needs the card in the app. */
    private fun NotificationCompat.Builder.addApprovalActions(
        approvalId: String,
        title: String,
        notificationId: Int,
        confirmBeforeApprove: Boolean,
        hasHiddenPart: Boolean,
        taskId: String? = null,
    ): NotificationCompat.Builder {
        val first = if (hasHiddenPart) {
            NotificationCompat.Action.Builder(
                0,
                appContext.getString(R.string.notification_action_open),
                openAppPendingIntent(DESTINATION_APPROVALS, notificationId, approvalId, taskId),
            ).build()
        } else {
            approvalAction(approvalId, title, Decision.APPROVE, notificationId, confirmBeforeApprove, taskId = taskId)
        }
        return addAction(first).addAction(
            approvalAction(
                approvalId, title, Decision.DENY, notificationId, confirmBeforeApprove, hasHiddenPart,
            ),
        )
    }

    private fun approvalAction(
        approvalId: String,
        title: String,
        decision: Decision,
        notificationId: Int,
        confirmBeforeApprove: Boolean,
        hasHiddenPart: Boolean = false,
        taskId: String? = null,
    ): NotificationCompat.Action {
        val decisionKey = decisionKey(decision)
        val labelRes = if (decision == Decision.APPROVE) {
            R.string.notification_action_approve
        } else {
            R.string.notification_action_deny
        }
        val requiresAuth = confirmBeforeApprove && decision == Decision.APPROVE
        val pendingIntent = if (requiresAuth && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // Android 11/12: a notification's authentication-required action flag is not
            // available, so Approve opens the app's approval screen; the in-app coordinator
            // runs the same lock/confirm gate before sending the decision.
            openAppPendingIntent(DESTINATION_APPROVALS, notificationId, approvalId, taskId)
        } else {
            val intent = Intent(appContext, ApprovalActionReceiver::class.java).apply {
                action = ApprovalActionReceiver.ACTION_APPROVAL_DECISION
                data = Uri.parse("rafiq://approval/" + Uri.encode(approvalId) + "/" + decisionKey)
                putExtra(ApprovalActionReceiver.EXTRA_APPROVAL_ID, approvalId)
                putExtra(ApprovalActionReceiver.EXTRA_DECISION, decisionKey)
                putExtra(
                    ApprovalActionReceiver.EXTRA_CLIENT_DECISION_ID,
                    clientDecisionId(approvalId, decision),
                )
                putExtra(ApprovalActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(ApprovalActionReceiver.EXTRA_TITLE, title)
                putExtra(ApprovalActionReceiver.EXTRA_HAS_HIDDEN_PART, hasHiddenPart)
            }
            PendingIntent.getBroadcast(
                appContext,
                notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val builder = NotificationCompat.Action.Builder(
            0,
            appContext.getString(labelRes),
            pendingIntent,
        )
        if (requiresAuth && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAuthenticationRequired(true)
        }
        return builder.build()
    }

    private fun openAppPendingIntent(
        destination: String,
        requestCode: Int,
        approvalId: String? = null,
        taskId: String? = null,
    ): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.parse("rafiq://open/" + destination)
            putExtra(EXTRA_OPEN_DESTINATION, destination)
            if (approvalId != null) {
                putExtra(EXTRA_APPROVAL_ID, approvalId)
            }
            if (taskId != null) {
                putExtra(EXTRA_TASK_ID, taskId)
            }
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun NotificationCompat.Builder.about(
        kind: AlertKind,
        taskId: String? = null,
        approvalId: String? = null,
        needsYou: Boolean = false,
    ): NotificationCompat.Builder = addExtras(
        Bundle().apply {
            putString(ALERT_KIND, kind.name)
            putString(ALERT_TASK_ID, taskId)
            putString(ALERT_APPROVAL_ID, approvalId)
            putBoolean(ALERT_NEEDS_YOU, needsYou)
        },
    )

    private fun baseBuilder(channelId: String): NotificationCompat.Builder =
        NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_stat_rafiq)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(channelId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)

    /** What a locked phone shows when it hides sensitive content: no title, command or project. */
    private fun publicVersion(channelId: String): Notification {
        val textRes = when (channelId) {
            CHANNEL_APPROVALS -> R.string.notification_private_approval
            CHANNEL_BRIEF -> R.string.notification_private_brief
            else -> R.string.notification_private_task
        }
        return NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_stat_rafiq)
            .setContentTitle(appContext.getString(R.string.app_name))
            .setContentText(appContext.getString(textRes))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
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

    private suspend fun isApprovalLocallyResolved(approvalId: String): Boolean {
        if (approvalId in locallyResolvedApprovalIds) return true
        val daoTarget = approvalDao
        val dbTarget = database
        val lookup: suspend (String) -> ApprovalState? = when {
            approvalLookup != null -> approvalLookup
            approvalStateLookup != null -> approvalStateLookup
            daoTarget != null -> { id -> daoTarget.getById(id)?.state }
            dbTarget != null -> { id -> dbTarget.approvalDao().getById(id)?.state }
            else -> return false
        }
        val state = try {
            lookup(approvalId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.warn(
                TAG,
                "approval_state_lookup_failed approval_id=" + approvalId +
                    " error=" + t::class.simpleName,
            )
            null
        }
        val resolved = state != null && state != ApprovalState.PENDING
        if (resolved) {
            locallyResolvedApprovalIds.add(approvalId)
        }
        return resolved
    }

    private fun notify(notificationId: Int, notification: Notification, kind: String): Boolean {
        val channelId = notification.channelId ?: "unknown"
        when (notificationSkipReason(channelId)) {
            "no_permission" -> {
                log.warn(
                    TAG,
                    "notify_skip_no_permission notification_id=" + notificationId +
                        " channel=" + channelId + " kind=" + kind,
                )
                return false
            }
            "notifications_disabled" -> {
                log.warn(
                    TAG,
                    "notify_skip_notifications_disabled notification_id=" + notificationId +
                        " channel=" + channelId + " kind=" + kind,
                )
                return false
            }
            "channel_disabled" -> {
                log.warn(
                    TAG,
                    "notify_skip_channel_disabled notification_id=" + notificationId +
                        " channel=" + channelId + " kind=" + kind,
                )
                return false
            }
            else -> Unit
        }
        return try {
            if (postNotification != null) {
                postNotification(notificationId, notification)
            } else {
                manager.notify(notificationId, notification)
            }
            log.info(
                TAG,
                "notify_posted notification_id=" + notificationId +
                    " channel=" + channelId + " kind=" + kind,
            )
            true
        } catch (e: SecurityException) {
            log.warn(
                TAG,
                "notify_failed_permission notification_id=" + notificationId +
                    " channel=" + channelId + " kind=" + kind +
                    " error=" + e::class.simpleName,
            )
            false
        }
    }

    private fun notificationSkipReason(channelId: String): String? = when {
        !NotificationPermission.isPermissionGranted(appContext) -> "no_permission"
        !NotificationPermission.areNotificationsEnabled(appContext) -> "notifications_disabled"
        !NotificationPermission.isChannelEnabled(appContext, channelId) -> "channel_disabled"
        else -> null
    }

    private fun rememberBlockedTask(task: Task) {
        if (task.state != TaskState.BLOCKED) return
        val now = nowMs()
        pruneRecentBlockedTasks(now)
        val title = task.title.takeIf { it.isNotBlank() } ?: task.id
        val reason = task.needsYouReason?.takeIf { it.isNotBlank() }
        recentBlockedTasks[task.id] = RecentBlockedTask(title, reason, now)
        while (recentBlockedTasks.size > MAX_RECENT_BLOCKED_TASKS) {
            val oldest = recentBlockedTasks.entries.minByOrNull { it.value.postedAtMs } ?: break
            recentBlockedTasks.remove(oldest.key)
        }
    }

    private fun pruneRecentBlockedTasks(now: Long) {
        val cutoff = now - BLOCKED_NOTICE_TTL_MS
        recentBlockedTasks.entries.removeIf { it.value.postedAtMs < cutoff }
    }

    private fun isDuplicateBlockedTaskNotice(taskId: String?, text: String): Boolean {
        if (taskId.isNullOrBlank()) return false
        val recent = recentBlockedTasks[taskId] ?: return false
        val now = nowMs()
        if (now - recent.postedAtMs > BLOCKED_NOTICE_TTL_MS) {
            recentBlockedTasks.remove(taskId)
            return false
        }
        val expected = if (recent.reason != null) {
            recent.title + ": " + recent.reason
        } else {
            recent.title
        }
        return text.trim() == expected.trim()
    }

    private fun cancel(notificationId: Int) {
        try {
            manager.cancel(notificationId)
        } catch (_: SecurityException) {
            // Nothing to cancel without the notification permission.
        }
    }

    private fun isAppInForeground(): Boolean = try {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    } catch (_: Throwable) {
        false
    }

    private fun approvalFrom(event: Event): Approval? {
        val payload = unwrapPayload(event.data, "approval")
        return decodeOrNull<Approval>(payload)
    }

    private fun approvalIdFrom(event: Event): String? {
        val payload = unwrapPayload(event.data, "approval")
        return payload.string("id") ?: payload.string("approval_id")
    }

    private fun taskFrom(event: Event): Task? {
        val payload = unwrapPayload(event.data, "task")
        decodeOrNull<Task>(payload)?.let { return it }
        val id = payload.string("id") ?: event.taskId ?: return null
        val state = payload["state"]?.let { element ->
            decodeOrNull<TaskState>(element)
        } ?: return null
        return Task(
            id = id,
            title = payload.string("title") ?: payload.string("needs_you_reason") ?: id,
            state = state,
            agent = payload.string("agent") ?: "",
            repo = payload.string("repo"),
            branch = payload.string("branch"),
            createdAt = payload.string("created_at") ?: event.ts,
            updatedAt = payload.string("updated_at") ?: event.ts,
            needsYouReason = payload.string("needs_you_reason"),
            summary = payload.string("summary"),
        )
    }

    private fun serverNoticeFrom(event: Event): String? =
        event.data.string("text") ?: event.data.string("message") ?: event.data.string("summary")

    private fun briefFrom(event: Event): String? {
        // contracts.md section 3: brief.posted is {message: ChatMessage}. Keep the old AI Studio
        // "brief" wrapper and flat fields as fallbacks.
        val payload = (event.data["message"] as? JsonObject)
            ?: (event.data["brief"] as? JsonObject)
            ?: event.data
        return payload.string("markdown")
            ?: payload.string("text")
            ?: (payload["message"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: payload.string("summary")
            ?: payload.string("body")
    }

    private fun unwrapPayload(data: JsonObject, key: String): JsonObject {
        val nested = data[key]
        return if (nested is JsonObject) nested else data
    }

    private fun briefSummary(raw: String): String {
        val firstLine = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: raw.trim()
        return firstLine.trimStart('#', '-', '*', '>', ' ').take(160)
    }

    private inline fun <reified T> decodeOrNull(element: JsonElement): T? = try {
        RafiqJson.decodeFromJsonElement<T>(element)
    } catch (_: Throwable) {
        null
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    companion object {
        private const val TAG = "RafiqNotifier"

        const val EXTRA_OPEN_DESTINATION = "app.rafiq.extra.OPEN_DESTINATION"
        const val EXTRA_APPROVAL_ID = "approval_id"
        const val EXTRA_TASK_ID = "task_id"

        private const val ALERT_KIND = "app.rafiq.alert.KIND"
        private const val ALERT_TASK_ID = "app.rafiq.alert.TASK_ID"
        private const val ALERT_APPROVAL_ID = "app.rafiq.alert.APPROVAL_ID"
        private const val ALERT_NEEDS_YOU = "app.rafiq.alert.NEEDS_YOU"
        const val DESTINATION_APPROVALS = "approvals"
        const val DESTINATION_TASKS = "tasks"
        const val DESTINATION_CHAT = "chat"

        const val CHANNEL_APPROVALS = "rafiq_approvals"
        const val CHANNEL_TASKS = "rafiq_tasks"
        const val CHANNEL_BRIEF = "rafiq_brief"
        const val CHANNEL_CONNECTION = "rafiq_connection"

        /** Negative, so it never collides with approval or event notification ids. */
        const val MISSED_ALERT_ID = -1

        /** -2 is the permanent connection notification ([RafiqConnectionService.NOTIFICATION_ID]). */
        const val SIGNED_OUT_ID = -3

        /** One alert for everything that happened more than a day before the phone heard of it. */
        const val OLD_UPDATES_ID = -4

        private const val OLD_NEWS_MS = 24 * 60 * 60 * 1_000L
        private const val MIN_REMINDER_LEFT_MS = 60_000L

        private val NOTIFY_TASK_STATES = setOf(
            TaskState.NEEDS_YOU,
            TaskState.BLOCKED,
            TaskState.FAILED,
            TaskState.DONE,
        )
        private const val APPROVAL_REASON = "approval"
        private const val BLOCKED_NOTICE_TTL_MS = 120_000L
        private const val MAX_RECENT_BLOCKED_TASKS = 16

        fun decisionKey(decision: Decision): String =
            if (decision == Decision.APPROVE) "approve" else "deny"

        fun clientDecisionId(approvalId: String, decision: Decision): String =
            UUID.nameUUIDFromBytes(
                ("rafiq-notification:" + approvalId + ":" + decisionKey(decision))
                    .toByteArray(Charsets.UTF_8),
            ).toString()

        fun approvalNotificationId(approvalId: String): Int =
            (approvalId.hashCode() and 0x3fffffff) or 0x40000000

        /** Below the fixed negative ids above, so it never collides with any other alert. */
        fun scheduledTaskNotificationId(scheduleId: String): Int =
            -1000 - (scheduleId.hashCode() and 0x3fffffff)

        fun eventNotificationId(seq: Long): Int = (seq and 0x3fffffffL).toInt()
    }
}
