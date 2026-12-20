package app.rafiq.data.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
import app.rafiq.data.local.RafiqJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.UUID

/**
 * Turns synced server events into local Android notifications:
 *  - approval.requested -> high-priority notification with Approve / Deny actions
 *  - task.updated (needs_you / blocked / failed) -> task alert, unless an approval for that task
 *    is already being shown in the same batch
 *  - brief.posted -> morning brief notification
 *
 * The same event batch can arrive twice (push wake-up and the WebSocket catch-up while the
 * process is still alive); notifications use stable ids derived from the approval id or event
 * seq, so the second pass replaces the first instead of duplicating it.
 */
class RafiqNotifier(
    context: Context,
    private val log: RafiqLog = RafiqLog(),
) {
    private val appContext: Context = context.applicationContext
    private val manager = NotificationManagerCompat.from(appContext)

    fun ensureChannels() {
        val approvals = NotificationChannel(
            CHANNEL_APPROVALS,
            appContext.getString(R.string.notification_channel_approvals),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.notification_channel_approvals_desc)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val tasks = NotificationChannel(
            CHANNEL_TASKS,
            appContext.getString(R.string.notification_channel_tasks),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = appContext.getString(R.string.notification_channel_tasks_desc)
        }
        val brief = NotificationChannel(
            CHANNEL_BRIEF,
            appContext.getString(R.string.notification_channel_brief),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = appContext.getString(R.string.notification_channel_brief_desc)
        }
        appContext.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannels(listOf(approvals, tasks, brief))
    }

    /**
     * Called from the sync layer: only shows system notifications while the app is in the
     * background, so events applied in the foreground stay in the in-app UI.
     */
    fun notifyForBackgroundEvents(events: List<Event>) {
        if (isAppInForeground()) return
        notifyForEvents(events)
    }

    /** Posts notifications for the relevant events in [events] and returns the posted ids. */
    fun notifyForEvents(events: List<Event>): List<Int> {
        if (events.isEmpty()) return emptyList()

        val resolvedApprovalIds = events.asSequence()
            .filter { it.kind == EventKinds.APPROVAL_RESOLVED }
            .mapNotNull { approvalIdFrom(it) }
            .toSet()
        val pendingApprovalTaskIds = events.asSequence()
            .filter { it.kind == EventKinds.APPROVAL_REQUESTED }
            .mapNotNull { approvalFrom(it) }
            .filter { it.state == ApprovalState.PENDING && it.id !in resolvedApprovalIds }
            .map { it.taskId }
            .toMutableSet()

        val posted = mutableListOf<Int>()
        for (event in events) {
            when (event.kind) {
                EventKinds.APPROVAL_RESOLVED -> {
                    approvalIdFrom(event)?.let { cancel(approvalNotificationId(it)) }
                }

                EventKinds.APPROVAL_REQUESTED -> {
                    val approval = approvalFrom(event) ?: continue
                    if (approval.state != ApprovalState.PENDING) continue
                    if (approval.id in resolvedApprovalIds) continue
                    val notificationId = approvalNotificationId(approval.id)
                    postApprovalRequest(approval, notificationId)
                    posted.add(notificationId)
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
                    postTaskUpdate(task, notificationId)
                    posted.add(notificationId)
                }

                EventKinds.BRIEF_POSTED -> {
                    val brief = briefFrom(event) ?: continue
                    if (brief.isBlank()) continue
                    val notificationId = eventNotificationId(event.seq)
                    postBrief(brief, notificationId)
                    posted.add(notificationId)
                }

                EventKinds.SERVER_NOTICE -> {
                    val text = serverNoticeFrom(event) ?: continue
                    val notificationId = eventNotificationId(event.seq)
                    postServerNotice(text, notificationId)
                    posted.add(notificationId)
                }
            }
        }
        return posted
    }

    /** Replaces an approval notification after the user approved or denied it from the shade. */
    fun postApprovalDecided(notificationId: Int, title: String, decision: Decision) {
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
            .build()
        notify(notificationId, notification)
    }

    /** Keeps the actions so the user can retry when the decision could not reach the server. */
    fun postApprovalDecisionFailed(notificationId: Int, approvalId: String, title: String) {
        val failed = appContext.getString(R.string.notification_approval_failed)
        val notification = baseBuilder(CHANNEL_APPROVALS)
            .setContentTitle(title)
            .setContentText(failed)
            .setStyle(NotificationCompat.BigTextStyle().bigText(failed))
            .setContentIntent(openAppPendingIntent(DESTINATION_APPROVALS, notificationId))
            .addAction(approvalAction(approvalId, title, Decision.APPROVE, notificationId))
            .addAction(approvalAction(approvalId, title, Decision.DENY, notificationId))
            .build()
        notify(notificationId, notification)
    }

    /** The server says the approval is already decided or expired; drop the action buttons. */
    fun postApprovalGone(notificationId: Int, title: String) {
        val gone = appContext.getString(R.string.notification_approval_gone)
        val notification = baseBuilder(CHANNEL_APPROVALS)
            .setContentTitle(title)
            .setContentText(gone)
            .setStyle(NotificationCompat.BigTextStyle().bigText(gone))
            .setContentIntent(openAppPendingIntent(DESTINATION_APPROVALS, notificationId))
            .build()
        notify(notificationId, notification)
    }

    fun cancelAll() {
        manager.cancelAll()
    }

    private fun postApprovalRequest(approval: Approval, notificationId: Int) {
        val summary = approval.agent + " · " + approval.kind.name.lowercase()
        val notification = baseBuilder(CHANNEL_APPROVALS)
            .setContentTitle(approval.title)
            .setContentText(summary)
            .setSubText(appContext.getString(R.string.notification_approval_title))
            .setStyle(NotificationCompat.BigTextStyle().bigText(approval.title))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openAppPendingIntent(DESTINATION_APPROVALS, notificationId))
            .addAction(approvalAction(approval.id, approval.title, Decision.APPROVE, notificationId))
            .addAction(approvalAction(approval.id, approval.title, Decision.DENY, notificationId))
            .build()
        notify(notificationId, notification)
    }

    private fun postTaskUpdate(task: Task, notificationId: Int) {
        val titleRes = when (task.state) {
            TaskState.NEEDS_YOU -> R.string.notification_task_needs_you
            TaskState.BLOCKED -> R.string.notification_task_blocked
            else -> R.string.notification_task_failed
        }
        val contentTitle = task.title.takeIf { it.isNotBlank() } ?: task.id
        val reason = task.needsYouReason?.takeIf { it.isNotBlank() }
        val bigText = if (reason != null) contentTitle + "\n" + reason else contentTitle
        val builder = baseBuilder(CHANNEL_TASKS)
            .setContentTitle(appContext.getString(titleRes))
            .setContentText(contentTitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, notificationId))
        if (task.agent.isNotBlank()) {
            builder.setSubText(task.agent)
        }
        notify(notificationId, builder.build())
    }

    private fun postBrief(brief: String, notificationId: Int) {
        val notification = baseBuilder(CHANNEL_BRIEF)
            .setContentTitle(appContext.getString(R.string.notification_brief_title))
            .setContentText(briefSummary(brief))
            .setStyle(NotificationCompat.BigTextStyle().bigText(brief))
            .setContentIntent(openAppPendingIntent(DESTINATION_CHAT, notificationId))
            .build()
        notify(notificationId, notification)
    }

    private fun postServerNotice(text: String, notificationId: Int) {
        val notification = baseBuilder(CHANNEL_TASKS)
            .setContentTitle(appContext.getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppPendingIntent(DESTINATION_TASKS, notificationId))
            .build()
        notify(notificationId, notification)
    }

    private fun approvalAction(
        approvalId: String,
        title: String,
        decision: Decision,
        notificationId: Int,
    ): NotificationCompat.Action {
        val decisionKey = decisionKey(decision)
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
        }
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val labelRes = if (decision == Decision.APPROVE) {
            R.string.notification_action_approve
        } else {
            R.string.notification_action_deny
        }
        return NotificationCompat.Action(0, appContext.getString(labelRes), pendingIntent)
    }

    private fun openAppPendingIntent(destination: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.parse("rafiq://open/" + destination)
            putExtra(EXTRA_OPEN_DESTINATION, destination)
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun baseBuilder(channelId: String): NotificationCompat.Builder =
        NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_stat_rafiq)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)

    private fun notify(notificationId: Int, notification: Notification) {
        try {
            manager.notify(notificationId, notification)
        } catch (e: SecurityException) {
            log.warn(TAG, "Notification permission missing: " + (e.message ?: "SecurityException"))
        }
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
        const val DESTINATION_APPROVALS = "approvals"
        const val DESTINATION_TASKS = "tasks"
        const val DESTINATION_CHAT = "chat"

        const val CHANNEL_APPROVALS = "rafiq_approvals"
        const val CHANNEL_TASKS = "rafiq_tasks"
        const val CHANNEL_BRIEF = "rafiq_brief"

        private val NOTIFY_TASK_STATES = setOf(
            TaskState.NEEDS_YOU,
            TaskState.BLOCKED,
            TaskState.FAILED,
        )
        private const val APPROVAL_REASON = "approval"

        fun decisionKey(decision: Decision): String =
            if (decision == Decision.APPROVE) "approve" else "deny"

        fun clientDecisionId(approvalId: String, decision: Decision): String =
            UUID.nameUUIDFromBytes(
                ("rafiq-notification:" + approvalId + ":" + decisionKey(decision))
                    .toByteArray(Charsets.UTF_8),
            ).toString()

        fun approvalNotificationId(approvalId: String): Int =
            (approvalId.hashCode() and 0x3fffffff) or 0x40000000

        fun eventNotificationId(seq: Long): Int = (seq and 0x3fffffffL).toInt()
    }
}
