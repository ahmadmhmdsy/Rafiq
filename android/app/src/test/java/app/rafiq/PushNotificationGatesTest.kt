package app.rafiq

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.data.RafiqLog
import app.rafiq.data.push.RafiqNotifier
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PushNotificationGatesTest {

    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager
    private lateinit var log: RafiqLog
    private lateinit var notifier: RafiqNotifier

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        log = RafiqLog()
        notifier = RafiqNotifier(app, log)
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        while (shadowOf(app).nextStartedActivity != null) {
            // drain any pending navigation intents
        }
    }

    // --- notification permission / enabled / channel gates ---

    @Test
    fun `notifier logs and skips when the runtime permission is missing`() = runBlocking {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val id = RafiqNotifier.approvalNotificationId("apr_no_perm")

        notifier.notifyForEvents(
            listOf(event(1, EventKinds.APPROVAL_REQUESTED, approvalData("apr_no_perm", "tsk_no_perm"))),
        )

        assertNull(shadowOf(notificationManager).getNotification(id))
        val line = log.lastLines().firstOrNull { it.contains("notify_skip_no_permission") }
        assertNotNull(line)
        assertTrue(line!!.contains("notification_id=$id"))
        assertTrue(line.contains("channel=rafiq_approvals"))
        assertTrue(line.contains("kind=approval_requested"))
        assertFalse(line.contains("Edit src/auth/login.py"))
        assertFalse(line.contains("SECRET_RAW_INPUT_SHOULD_NOT_LEAK"))
    }

    @Test
    fun `notifier logs and skips when app notifications are disabled`() = runBlocking {
        shadowOf(notificationManager).setNotificationsEnabled(false)
        val id = RafiqNotifier.eventNotificationId(2)

        notifier.notifyForEvents(listOf(taskEvent(2, "tsk_disabled", "Task title", "needs_you")))

        assertNull(shadowOf(notificationManager).getNotification(id))
        val line = log.lastLines().firstOrNull { it.contains("notify_skip_notifications_disabled") }
        assertNotNull(line)
        assertTrue(line!!.contains("notification_id=$id"))
        assertTrue(line.contains("channel=rafiq_tasks"))
        assertTrue(line.contains("kind=task_updated:needs_you"))
        assertFalse(line.contains("Task title"))
    }

    @Test
    fun `notifier logs and skips when the target channel is muted`() = runBlocking {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                RafiqNotifier.CHANNEL_TASKS,
                "Muted tasks",
                NotificationManager.IMPORTANCE_NONE,
            ),
        )
        val id = RafiqNotifier.eventNotificationId(3)

        notifier.notifyForEvents(listOf(taskEvent(3, "tsk_muted", "Muted title", "blocked", "boom")))

        assertNull(shadowOf(notificationManager).getNotification(id))
        val line = log.lastLines().firstOrNull { it.contains("notify_skip_channel_disabled") }
        assertNotNull(line)
        assertTrue(line!!.contains("channel=rafiq_tasks"))
        assertTrue(line.contains("kind=task_updated:blocked"))
        assertFalse(line.contains("Muted title"))
    }

    @Test
    fun `notifier logs a redacted line when posting succeeds`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_posted")

        notifier.notifyForEvents(
            listOf(event(4, EventKinds.APPROVAL_REQUESTED, approvalData("apr_posted", "tsk_posted"))),
        )

        assertNotNull(shadowOf(notificationManager).getNotification(id))
        val line = log.lastLines().firstOrNull { it.contains("notify_posted") }
        assertNotNull(line)
        assertTrue(line!!.contains("notification_id=$id"))
        assertTrue(line.contains("channel=rafiq_approvals"))
        assertTrue(line.contains("kind=approval_requested"))
        assertFalse(line.contains("Edit src/auth/login.py"))
        assertFalse(line.contains("SECRET_RAW_INPUT_SHOULD_NOT_LEAK"))
    }

    // --- B05 duplicate blocked server notice ---

    @Test
    fun `blocked task alert suppresses the mirrored server notice in the same batch`() = runBlocking {
        val taskSeq = 10L
        val noticeSeq = 11L

        val posted = notifier.notifyForEvents(
            listOf(
                taskEvent(taskSeq, "tsk_dup", "Fix login", "blocked", "Could not create the git worktree: boom"),
                serverNoticeEvent(
                    noticeSeq,
                    "Fix login: Could not create the git worktree: boom",
                    taskId = "tsk_dup",
                ),
            ),
        )

        assertEquals(listOf(RafiqNotifier.eventNotificationId(taskSeq)), posted)
        assertNotNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(taskSeq)))
        assertNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(noticeSeq)))
        assertTrue(
            log.lastLines().any {
                it.contains("notify_skip_duplicate_task_notice") &&
                    it.contains("task_id=tsk_dup") &&
                    it.contains("notice_seq=$noticeSeq")
            },
        )
    }

    @Test
    fun `blocked task alert suppresses the mirrored server notice in a later batch`() = runBlocking {
        notifier.notifyForEvents(
            listOf(taskEvent(20, "tsk_split", "Split task", "blocked", "The task's worktree is missing.")),
        )

        val posted = notifier.notifyForEvents(
            listOf(
                serverNoticeEvent(
                    21,
                    "Split task: The task's worktree is missing.",
                    taskId = "tsk_split",
                ),
            ),
        )

        assertTrue(posted.isEmpty())
        assertNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(21)))
        assertTrue(log.lastLines().any { it.contains("notify_skip_duplicate_task_notice") && it.contains("task_id=tsk_split") })
    }

    @Test
    fun `server notice with different text still posts after a blocked task alert`() = runBlocking {
        notifier.notifyForEvents(
            listOf(taskEvent(30, "tsk_diff", "Diff task", "blocked", "first reason")),
        )

        val posted = notifier.notifyForEvents(
            listOf(serverNoticeEvent(31, "Diff task: a different reason", taskId = "tsk_diff")),
        )

        assertEquals(listOf(RafiqNotifier.eventNotificationId(31)), posted)
        assertNotNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(31)))
    }

    @Test
    fun `server notice without a task id is not treated as a duplicate`() = runBlocking {
        notifier.notifyForEvents(
            listOf(taskEvent(40, "tsk_noid", "No id task", "blocked", "reason")),
        )

        val posted = notifier.notifyForEvents(
            listOf(serverNoticeEvent(41, "No id task: reason", taskId = null)),
        )

        assertEquals(listOf(RafiqNotifier.eventNotificationId(41)), posted)
        assertNotNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(41)))
    }

    @Test
    fun `duplicate blocked notice suppression expires after the ttl`() = runBlocking {
        var now = 1_000_000L
        val timed = RafiqNotifier(app, log, nowMs = { now })
        timed.notifyForEvents(
            listOf(taskEvent(50, "tsk_ttl", "TTL task", "blocked", "reason")),
        )

        now += 120_001L
        val posted = timed.notifyForEvents(
            listOf(serverNoticeEvent(51, "TTL task: reason", taskId = "tsk_ttl")),
        )

        assertEquals(listOf(RafiqNotifier.eventNotificationId(51)), posted)
        assertNotNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(51)))
    }

    @Test
    fun `non blocked task updates do not suppress a server notice`() = runBlocking {
        notifier.notifyForEvents(
            listOf(taskEvent(60, "tsk_fail", "Failed task", "failed", "boom")),
        )

        val posted = notifier.notifyForEvents(
            listOf(serverNoticeEvent(61, "Failed task: boom", taskId = "tsk_fail")),
        )

        assertEquals(listOf(RafiqNotifier.eventNotificationId(61)), posted)
    }

    @Test
    fun `blocked task skipped for missing permission is not recorded for dedupe`() = runBlocking {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val skipped = notifier.notifyForEvents(
            listOf(taskEvent(80, "tsk_unposted", "Unposted task", "blocked", "reason")),
        )
        assertTrue(skipped.isEmpty())
        assertNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(80)))

        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val posted = notifier.notifyForEvents(
            listOf(serverNoticeEvent(81, "Unposted task: reason", taskId = "tsk_unposted")),
        )

        assertEquals(listOf(RafiqNotifier.eventNotificationId(81)), posted)
        assertNotNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(81)))
        assertFalse(log.lastLines().any { it.contains("notify_skip_duplicate_task_notice") })
    }

    @Test
    fun `posting security exception is logged without content and does not record dedupe`() = runBlocking {
        val failing = RafiqNotifier(
            app,
            log,
            postNotification = { _, _ -> throw SecurityException("permission denied by policy") },
        )
        val approvalId = RafiqNotifier.approvalNotificationId("apr_secure_fail")
        val failed = failing.notifyForEvents(
            listOf(event(90, EventKinds.APPROVAL_REQUESTED, approvalData("apr_secure_fail", "tsk_secure"))),
        )
        assertTrue(failed.isEmpty())
        assertNull(shadowOf(notificationManager).getNotification(approvalId))
        val line = log.lastLines().firstOrNull { it.contains("notify_failed_permission") }
        assertNotNull(line)
        assertTrue(line!!.contains("notification_id=$approvalId"))
        assertTrue(line.contains("channel=rafiq_approvals"))
        assertTrue(line.contains("kind=approval_requested"))
        assertTrue(line.contains("error=SecurityException"))
        assertFalse(line.contains("Edit src/auth/login.py"))
        assertFalse(line.contains("SECRET_RAW_INPUT_SHOULD_NOT_LEAK"))

        val blocked = failing.notifyForEvents(
            listOf(taskEvent(91, "tsk_secure_block", "Secure block", "blocked", "reason")),
        )
        assertTrue(blocked.isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notice = notifier.notifyForEvents(
            listOf(serverNoticeEvent(92, "Secure block: reason", taskId = "tsk_secure_block")),
        )
        assertEquals(listOf(RafiqNotifier.eventNotificationId(92)), notice)
        assertFalse(log.lastLines().any { it.contains("notify_skip_duplicate_task_notice") })
    }

    // --- B08 localized channel names ---

    @Test
    @Config(qualifiers = "ar")
    fun `ensureChannels localizes channel names and re-applies them for another locale`() {
        val localizedNotifier = RafiqNotifier(app, log)
        localizedNotifier.ensureChannels(app)

        val approvals = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_APPROVALS)
        val tasks = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_TASKS)
        val brief = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_BRIEF)
        assertEquals(app.getString(R.string.notification_channel_approvals), approvals.name.toString())
        assertEquals(app.getString(R.string.notification_channel_tasks), tasks.name.toString())
        assertEquals(app.getString(R.string.notification_channel_brief), brief.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, approvals.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, tasks.importance)
        assertTrue(log.lastLines().any { it.contains("notification_channels_ensured locale=ar") })

        val englishConfig = Configuration(app.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val englishContext = app.createConfigurationContext(englishConfig)
        localizedNotifier.ensureChannels(englishContext)

        val englishApprovals = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_APPROVALS)
        val englishTasks = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_TASKS)
        val englishBrief = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_BRIEF)
        assertEquals("Approval requests", englishApprovals.name.toString())
        assertEquals("Task updates", englishTasks.name.toString())
        assertEquals("Morning brief", englishBrief.name.toString())
        val connection = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_CONNECTION)
        assertEquals("Connection", connection.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_LOW, connection.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, englishApprovals.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, englishTasks.importance)
        assertTrue(log.lastLines().any { it.contains("notification_channels_ensured locale=en") })

        // Re-running is idempotent: same four channels, same importance, no duplicates.
        localizedNotifier.ensureChannels(englishContext)
        assertEquals(4, notificationManager.notificationChannels.size)
        assertEquals("Task updates", notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_TASKS).name.toString())
    }

    // --- B04 done state localized ---

    @Test
    @Config(qualifiers = "ar")
    fun `done task notification uses the Arabic title`() = runBlocking {
        val posted = notifier.notifyForEvents(
            listOf(taskEvent(70, "tsk_done_ar", "مهمة منتهية", "done")),
        )

        assertEquals(listOf(RafiqNotifier.eventNotificationId(70)), posted)
        val notification = shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(70))
        assertNotNull(notification)
        assertEquals("اكتملت المهمة", notification!!.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("مهمة منتهية", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    private fun event(seq: Long, kind: String, data: JsonObject, taskId: String? = null): Event = Event(
        seq = seq,
        id = "evt_$seq",
        ts = "2026-12-19T10:00:00Z",
        kind = kind,
        taskId = taskId,
        data = data,
    )

    private fun approvalData(id: String, taskId: String): JsonObject = buildJsonObject {
        putJsonObject("approval") {
            put("id", id)
            put("task_id", taskId)
            put("agent", "claude-code")
            put("title", "Edit src/auth/login.py")
            put("kind", "edit")
            put("raw_input", "SECRET_RAW_INPUT_SHOULD_NOT_LEAK")
            put("state", "pending")
            put("created_at", "2026-12-17T06:52:40Z")
            put("expires_at", "2026-12-17T07:22:40Z")
        }
    }

    private fun taskEvent(
        seq: Long,
        taskId: String,
        title: String,
        state: String,
        reason: String? = null,
    ): Event = Event(
        seq = seq,
        id = "evt_$seq",
        ts = "2026-12-19T10:00:00Z",
        kind = EventKinds.TASK_UPDATED,
        taskId = taskId,
        data = buildJsonObject {
            putJsonObject("task") {
                put("id", taskId)
                put("title", title)
                put("state", state)
                put("agent", "dsh")
                put("created_at", "2026-12-19T09:00:00Z")
                put("updated_at", "2026-12-19T10:00:00Z")
                if (reason != null) put("needs_you_reason", reason)
            }
        },
    )

    private fun serverNoticeEvent(seq: Long, text: String, taskId: String?): Event = Event(
        seq = seq,
        id = "evt_$seq",
        ts = "2026-12-19T10:00:01Z",
        kind = "server.notice",
        taskId = taskId,
        data = buildJsonObject {
            put("level", "error")
            put("text", text)
            if (taskId != null) put("task_id", taskId)
        },
    )
}