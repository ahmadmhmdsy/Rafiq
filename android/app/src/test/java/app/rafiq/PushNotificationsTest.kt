package app.rafiq

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushPayload
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.push.ApprovalActionHandler
import app.rafiq.data.push.ApprovalActionReceiver
import app.rafiq.data.push.PushEndpointStore
import app.rafiq.data.push.PushPayloadCodec
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.data.push.StoredPushEndpoint
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PushNotificationsTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private lateinit var notifier: RafiqNotifier
    private lateinit var endpointStore: PushEndpointStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        notifier = RafiqNotifier(context, RafiqLog())
        endpointStore = PushEndpointStore(context)
        endpointStore.clear()
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        endpointStore.clear()
    }

    // --- channels ---

    @Test
    fun `ensureChannels creates approvals tasks and brief channels with expected importance`() {
        notifier.ensureChannels()

        val approvals = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_APPROVALS)
        assertNotNull(approvals)
        assertEquals("Approval requests", approvals.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, approvals.importance)
        // Left to the phone's own lock-screen setting; each alert carries a private version.
        assertNotEquals(Notification.VISIBILITY_PUBLIC, approvals.lockscreenVisibility)
        assertEquals(
            "Tool actions an agent is waiting for you to approve or deny",
            approvals.description.toString(),
        )

        val tasks = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_TASKS)
        assertNotNull(tasks)
        assertEquals("Task updates", tasks.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, tasks.importance)

        val brief = notificationManager.getNotificationChannel(RafiqNotifier.CHANNEL_BRIEF)
        assertNotNull(brief)
        assertEquals("Morning brief", brief.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, brief.importance)
    }

    // --- approval.requested ---

    @Test
    fun `approval requested posts high priority notification with approve and deny broadcast actions`() {
        val id = RafiqNotifier.approvalNotificationId("apr_1")
        val posted = notifier.notifyEvents(
            listOf(
                event(
                    seq = 1042,
                    kind = EventKinds.APPROVAL_REQUESTED,
                    data = approvalData(
                        id = "apr_1",
                        taskId = "tsk_1",
                        title = "Edit src/auth/login.py",
                        rawInput = "SECRET_RAW_INPUT_SHOULD_NOT_LEAK",
                    ),
                    taskId = "tsk_1",
                ),
            ),
        )

        assertEquals(listOf(id), posted)
        val notification = shadowOf(notificationManager).getNotification(id)
        assertNotNull(notification)
        assertEquals(RafiqNotifier.CHANNEL_APPROVALS, notification.channelId)
        assertEquals("Edit src/auth/login.py", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("claude-code · edit", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Approval needed", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertTrue(notification.actions.size == 2)
        assertEquals("Approve", notification.actions[0].title.toString())
        assertEquals("Deny", notification.actions[1].title.toString())

        val approve = shadowOf(notification.actions[0].actionIntent)
        assertTrue(approve.isBroadcast)
        val approveIntent = approve.savedIntent
        assertEquals(ApprovalActionReceiver.ACTION_APPROVAL_DECISION, approveIntent.action)
        assertEquals(ApprovalActionReceiver::class.java.name, approveIntent.component?.className)
        assertEquals("apr_1", approveIntent.getStringExtra(ApprovalActionReceiver.EXTRA_APPROVAL_ID))
        assertEquals("approve", approveIntent.getStringExtra(ApprovalActionReceiver.EXTRA_DECISION))
        assertEquals(
            RafiqNotifier.clientDecisionId("apr_1", Decision.APPROVE),
            approveIntent.getStringExtra(ApprovalActionReceiver.EXTRA_CLIENT_DECISION_ID),
        )
        assertEquals(id, approveIntent.getIntExtra(ApprovalActionReceiver.EXTRA_NOTIFICATION_ID, -1))
        assertEquals(
            "Edit src/auth/login.py",
            approveIntent.getStringExtra(ApprovalActionReceiver.EXTRA_TITLE),
        )
        assertEquals("rafiq://approval/apr_1/approve", approveIntent.dataString)

        val deny = shadowOf(notification.actions[1].actionIntent)
        assertTrue(deny.isBroadcast)
        val denyIntent = deny.savedIntent
        assertEquals("deny", denyIntent.getStringExtra(ApprovalActionReceiver.EXTRA_DECISION))
        assertEquals(
            RafiqNotifier.clientDecisionId("apr_1", Decision.DENY),
            denyIntent.getStringExtra(ApprovalActionReceiver.EXTRA_CLIENT_DECISION_ID),
        )
        assertEquals("rafiq://approval/apr_1/deny", denyIntent.dataString)
        assertTrue(
            "Approve and deny must use distinct client decision ids",
            RafiqNotifier.clientDecisionId("apr_1", Decision.APPROVE) !=
                RafiqNotifier.clientDecisionId("apr_1", Decision.DENY),
        )

        val open = shadowOf(notification.contentIntent)
        assertTrue(open.isActivity)
        val openIntent = open.savedIntent
        assertEquals(MainActivity::class.java.name, openIntent.component?.className)
        assertEquals(
            RafiqNotifier.DESTINATION_APPROVALS,
            openIntent.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION),
        )
        assertEquals("rafiq://open/approvals", openIntent.dataString)

        val texts = allTexts(notification)
        assertFalse("raw_input must never appear: $texts", texts.contains("SECRET_RAW_INPUT_SHOULD_NOT_LEAK"))
        assertFalse(texts.contains("old_string"))
    }

    @Test
    fun `an approval with a hidden part offers Open and Deny but never Approve`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_cut")
        notifier.notifyEvents(
            listOf(
                event(
                    seq = 1043,
                    kind = EventKinds.APPROVAL_REQUESTED,
                    data = approvalData(
                        id = "apr_cut",
                        taskId = "tsk_1",
                        rawInput = "echo aaa\n[Rafiq cut 6200 characters here]\nrm -rf /important",
                    ),
                    taskId = "tsk_1",
                ),
            ),
        )
        assertOpenAndDeny(shadowOf(notificationManager).getNotification(id))

        // A Deny that could not be sent reposts the alert; Approve must not come back with it.
        val denyIntent = shadowOf(shadowOf(notificationManager).getNotification(id).actions[1].actionIntent).savedIntent
        val handler = ApprovalActionHandler(
            context = context,
            sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
            decide = { _, _, _ -> throw ApiException("server_error", "boom", 500) },
            notifier = notifier,
            log = RafiqLog(),
        )
        handler.handle(
            approvalId = "apr_cut",
            decision = Decision.DENY,
            clientDecisionId = "cid_deny",
            notificationId = id,
            title = "Edit src/auth/login.py",
            hasHiddenPart = denyIntent.getBooleanExtra(ApprovalActionReceiver.EXTRA_HAS_HIDDEN_PART, false),
        )
        val failed = shadowOf(notificationManager).getNotification(id)
        assertEquals(
            "Could not send your decision. Open RafiqSham to try again.",
            failed.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertOpenAndDeny(failed)
    }

    private fun assertOpenAndDeny(notification: Notification) {
        assertEquals(listOf("Open", "Deny"), notification.actions.map { it.title.toString() })
        val open = shadowOf(notification.actions[0].actionIntent)
        assertTrue(open.isActivity)
        assertEquals("apr_cut", open.savedIntent.getStringExtra(RafiqNotifier.EXTRA_APPROVAL_ID))
        assertEquals(
            "deny",
            shadowOf(notification.actions[1].actionIntent).savedIntent
                .getStringExtra(ApprovalActionReceiver.EXTRA_DECISION),
        )
    }

    @Test
    fun `approval requested is skipped when it is not pending`() {
        val posted = notifier.notifyEvents(
            listOf(
                event(
                    seq = 1,
                    kind = EventKinds.APPROVAL_REQUESTED,
                    data = approvalData(id = "apr_done", taskId = "tsk_1", state = "approved"),
                    taskId = "tsk_1",
                ),
            ),
        )
        assertTrue(posted.isEmpty())
        assertNull(shadowOf(notificationManager).getNotification(RafiqNotifier.approvalNotificationId("apr_done")))
    }

    @Test
    fun `approval resolved cancels the matching approval notification`() {
        val id = RafiqNotifier.approvalNotificationId("apr_1")
        notifier.notifyEvents(
            listOf(event(10, EventKinds.APPROVAL_REQUESTED, approvalData("apr_1", "tsk_1"), "tsk_1")),
        )
        assertNotNull(shadowOf(notificationManager).getNotification(id))

        val posted = notifier.notifyEvents(
            listOf(
                event(
                    seq = 11,
                    kind = EventKinds.APPROVAL_RESOLVED,
                    data = buildJsonObject { putJsonObject("approval") { put("id", "apr_1") } },
                    taskId = "tsk_1",
                ),
            ),
        )
        assertTrue(posted.isEmpty())
        assertNull(shadowOf(notificationManager).getNotification(id))
    }

    @Test
    fun `same batch approval and resolution skips the approval and notifies the task`() {
        val task = Task(
            id = "tsk_2",
            title = "Fix login redirect",
            state = TaskState.NEEDS_YOU,
            agent = "claude-code",
            createdAt = "2026-12-19T09:00:00Z",
            updatedAt = "2026-12-19T09:30:00Z",
            needsYouReason = "Waiting for approval",
        )
        val posted = notifier.notifyEvents(
            listOf(
                event(20, EventKinds.APPROVAL_REQUESTED, approvalData("apr_2", "tsk_2"), "tsk_2"),
                event(
                    21,
                    EventKinds.APPROVAL_RESOLVED,
                    buildJsonObject { putJsonObject("approval") { put("id", "apr_2") } },
                    "tsk_2",
                ),
                event(22, EventKinds.TASK_UPDATED, taskData(task), "tsk_2"),
            ),
        )
        val approvalId = RafiqNotifier.approvalNotificationId("apr_2")
        val taskId = RafiqNotifier.eventNotificationId(22)
        assertNull(shadowOf(notificationManager).getNotification(approvalId))
        assertEquals(listOf(taskId), posted)
        assertNotNull(shadowOf(notificationManager).getNotification(taskId))
    }

    // --- task.updated ---

    @Test
    fun `task updated notifies needs you blocked and failed states on the tasks channel`() {
        val cases = listOf(
            TaskState.NEEDS_YOU to "Task needs you",
            TaskState.BLOCKED to "Task blocked",
            TaskState.FAILED to "Task failed",
        )
        var seq = 30L
        for ((state, expectedTitle) in cases) {
            val task = Task(
                id = "tsk_${seq}",
                title = "Task $state",
                state = state,
                agent = "dsh",
                createdAt = "2026-12-19T09:00:00Z",
                updatedAt = "2026-12-19T09:30:00Z",
                needsYouReason = "Reason for $state",
            )
            val posted = notifier.notifyEvents(
                listOf(event(seq, EventKinds.TASK_UPDATED, taskData(task), task.id)),
            )
            val id = RafiqNotifier.eventNotificationId(seq)
            assertEquals(listOf(id), posted)
            val notification = shadowOf(notificationManager).getNotification(id)
            assertNotNull(notification)
            assertEquals(RafiqNotifier.CHANNEL_TASKS, notification.channelId)
            assertEquals(expectedTitle, notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("Task $state", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertTrue(notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("Reason for $state"))
            assertEquals("dsh", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
            assertTrue(notification.actions.isNullOrEmpty())
            val openIntent = shadowOf(notification.contentIntent).savedIntent
            assertEquals(
                RafiqNotifier.DESTINATION_TASKS,
                openIntent.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION),
            )
            seq++
        }
    }

    @Test
    fun `task updated ignores working and cancelled states but notifies done`() {
        val working = Task(
            id = "tsk_w",
            title = "Working task",
            state = TaskState.WORKING,
            agent = "dsh",
            createdAt = "2026-12-19T09:00:00Z",
            updatedAt = "2026-12-19T09:30:00Z",
        )
        val done = working.copy(id = "tsk_d", title = "Finished task", state = TaskState.DONE)
        val cancelled = working.copy(id = "tsk_c", state = TaskState.CANCELLED)
        assertTrue(
            notifier.notifyEvents(
                listOf(
                    event(40, EventKinds.TASK_UPDATED, taskData(working), "tsk_w"),
                    event(42, EventKinds.TASK_UPDATED, taskData(cancelled), "tsk_c"),
                ),
            ).isEmpty(),
        )

        val donePosted = notifier.notifyEvents(
            listOf(event(41, EventKinds.TASK_UPDATED, taskData(done), "tsk_d")),
        )
        assertEquals(listOf(RafiqNotifier.eventNotificationId(41)), donePosted)
        val doneNotification = shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(41))
        assertNotNull(doneNotification)
        assertEquals(RafiqNotifier.CHANNEL_TASKS, doneNotification.channelId)
        assertEquals("Task done", doneNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Finished task", doneNotification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(doneNotification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("Finished task"))

        // A task NEEDS_YOU update in the same batch as its pending approval is covered by the
        // approval notification already; show only the approval.
        val needsYou = working.copy(id = "tsk_5", state = TaskState.NEEDS_YOU)
        val posted = notifier.notifyEvents(
            listOf(
                event(43, EventKinds.APPROVAL_REQUESTED, approvalData("apr_5", "tsk_5"), "tsk_5"),
                event(44, EventKinds.TASK_UPDATED, taskData(needsYou), "tsk_5"),
            ),
        )
        assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_5")), posted)
        assertNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(44)))
    }

    @Test
    fun `needs you task waiting on approval does not duplicate approval notification across batches`() {
        val approvalPosted = notifier.notifyEvents(
            listOf(
                event(60, EventKinds.APPROVAL_REQUESTED, approvalData("apr_60", "tsk_60"), "tsk_60"),
            ),
        )
        assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_60")), approvalPosted)

        val approvalTask = Task(
            id = "tsk_60",
            title = "Approve me",
            state = TaskState.NEEDS_YOU,
            agent = "claude-code",
            createdAt = "2026-12-19T09:00:00Z",
            updatedAt = "2026-12-19T09:30:00Z",
            needsYouReason = "approval",
        )
        // WebSocket batches apply one event at a time, so needs_you+approval arrives after the
        // approval notification without the pendingApprovalTaskIds hint.
        assertTrue(
            notifier.notifyEvents(
                listOf(event(61, EventKinds.TASK_UPDATED, taskData(approvalTask), approvalTask.id)),
            ).isEmpty(),
        )
        assertNull(shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(61)))

        val otherTask = approvalTask.copy(id = "tsk_62", needsYouReason = "input needed")
        val otherPosted = notifier.notifyEvents(
            listOf(event(63, EventKinds.TASK_UPDATED, taskData(otherTask), otherTask.id)),
        )
        assertEquals(listOf(RafiqNotifier.eventNotificationId(63)), otherPosted)
    }

    // --- brief.posted ---

    @Test
    fun `brief posted notifies with first line summary and opens chat`() {
        val markdown = "# Morning list\n- Review the auth PR\n- Merge B2 pairing"
        val posted = notifier.notifyEvents(
            listOf(
                event(
                    50,
                    EventKinds.BRIEF_POSTED,
                    briefData(markdown),
                ),
            ),
        )
        val id = RafiqNotifier.eventNotificationId(50)
        assertEquals(listOf(id), posted)
        val notification = shadowOf(notificationManager).getNotification(id)
        assertNotNull(notification)
        assertEquals(RafiqNotifier.CHANNEL_BRIEF, notification.channelId)
        assertEquals("Morning brief", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Morning list", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(markdown, notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        val openIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(RafiqNotifier.DESTINATION_CHAT, openIntent.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION))
    }

    @Test
    fun `notifyForEvents returns empty for empty input and blank brief`() {
        assertTrue(notifier.notifyEvents(emptyList()).isEmpty())
        assertTrue(
            notifier.notifyEvents(
                listOf(
                    event(
                        51,
                        EventKinds.BRIEF_POSTED,
                        briefData("   "),
                    ),
                ),
            ).isEmpty(),
        )
    }

    @Test
    fun `server notice posts notification on tasks channel and opens tasks`() {
        val posted = notifier.notifyEvents(
            listOf(
                event(
                    70,
                    EventKinds.SERVER_NOTICE,
                    buildJsonObject {
                        put("level", "warn")
                        put("text", "Push for Pixel 9 stopped working.")
                    },
                ),
            ),
        )
        val id = RafiqNotifier.eventNotificationId(70)
        assertEquals(listOf(id), posted)
        val notification = shadowOf(notificationManager).getNotification(id)
        assertNotNull(notification)
        assertEquals(RafiqNotifier.CHANNEL_TASKS, notification.channelId)
        assertEquals("RafiqSham", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            "Push for Pixel 9 stopped working.",
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertTrue(
            allTexts(notification).contains("Push for Pixel 9 stopped working."),
        )
        val openIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(
            RafiqNotifier.DESTINATION_TASKS,
            openIntent.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION),
        )
    }

    // --- decision result notifications ---

    @Test
    fun `postApprovalDecided replaces the notification without action buttons`() {
        val id = RafiqNotifier.approvalNotificationId("apr_1")
        notifier.notifyEvents(
            listOf(event(60, EventKinds.APPROVAL_REQUESTED, approvalData("apr_1", "tsk_1"), "tsk_1")),
        )

        notifier.postApprovalDecided(id, "Edit src/auth/login.py", Decision.APPROVE)
        val approved = shadowOf(notificationManager).getNotification(id)
        assertNotNull(approved)
        assertEquals("Approved", approved.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Decision sent", approved.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertTrue(approved.actions.isNullOrEmpty())

        notifier.postApprovalDecided(id, "Edit src/auth/login.py", Decision.DENY)
        val denied = shadowOf(notificationManager).getNotification(id)
        assertEquals("Denied", denied.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(denied.actions.isNullOrEmpty())
    }

    @Test
    fun `postApprovalDecisionFailed keeps retry actions and postApprovalGone removes them`() {
        val id = RafiqNotifier.approvalNotificationId("apr_1")
        runBlocking { notifier.postApprovalDecisionFailed(id, "apr_1", "Edit src/auth/login.py") }
        val failed = shadowOf(notificationManager).getNotification(id)
        assertNotNull(failed)
        assertEquals(
            "Could not send your decision. Open RafiqSham to try again.",
            failed.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(2, failed.actions.size)
        assertEquals("approve", shadowOf(failed.actions[0].actionIntent).savedIntent.getStringExtra(ApprovalActionReceiver.EXTRA_DECISION))
        assertEquals("deny", shadowOf(failed.actions[1].actionIntent).savedIntent.getStringExtra(ApprovalActionReceiver.EXTRA_DECISION))

        notifier.postApprovalGone(id, "Edit src/auth/login.py")
        val gone = shadowOf(notificationManager).getNotification(id)
        assertNotNull(gone)
        assertEquals(
            "This approval is no longer pending.",
            gone.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertTrue(gone.actions.isNullOrEmpty())
    }

    @Test
    fun `cancelAll removes every posted notification`() {
        notifier.notifyEvents(
            listOf(
                event(70, EventKinds.APPROVAL_REQUESTED, approvalData("apr_7", "tsk_7"), "tsk_7"),
                event(
                    71,
                    EventKinds.BRIEF_POSTED,
                    briefData("Hello"),
                ),
            ),
        )
        assertTrue(shadowOf(notificationManager).allNotifications.isNotEmpty())
        notifier.cancelAll()
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    // --- ids and client decision ids ---

    @Test
    fun `notification ids are stable and keep approval and event ranges apart`() {
        val approvalId = RafiqNotifier.approvalNotificationId("apr_1")
        assertEquals(approvalId, RafiqNotifier.approvalNotificationId("apr_1"))
        assertTrue((approvalId and 0x40000000) != 0)
        assertEquals("apr_1".hashCode() and 0x3fffffff or 0x40000000, approvalId)

        assertEquals(1042, RafiqNotifier.eventNotificationId(1042L))
        assertEquals(5, RafiqNotifier.eventNotificationId(0x40000000L + 5L))
        assertEquals(
            "e1f3c0b6-4a72-3f0b-9f5f-7b0d4f1c9a2e".length,
            RafiqNotifier.clientDecisionId("apr_1", Decision.APPROVE).length,
        )
        assertEquals(
            RafiqNotifier.clientDecisionId("apr_1", Decision.APPROVE),
            java.util.UUID.nameUUIDFromBytes("rafiq-notification:apr_1:approve".toByteArray()).toString(),
        )
    }

    // --- ApprovalActionHandler ---

    @Test
    fun `approval action handler sends decision and marks notification approved`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_1")
        notifier.notifyEvents(
            listOf(event(80, EventKinds.APPROVAL_REQUESTED, approvalData("apr_1", "tsk_1"), "tsk_1")),
        )
        var called: Triple<String, Decision, String>? = null
        val handler = ApprovalActionHandler(
            context = context,
            sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
            decide = { approvalId, decision, clientDecisionId ->
                called = Triple(approvalId, decision, clientDecisionId)
            },
            notifier = notifier,
            log = RafiqLog(),
        )

        handler.handle("apr_1", Decision.APPROVE, "cid_approve", id, "Edit src/auth/login.py")

        assertEquals(Triple("apr_1", Decision.APPROVE, "cid_approve"), called)
        val notification = shadowOf(notificationManager).getNotification(id)
        assertEquals("Approved", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Decision sent", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertTrue(notification.actions.isNullOrEmpty())
    }

    @Test
    fun `approval action handler keeps retry actions on server failure`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_1")
        notifier.notifyEvents(
            listOf(event(81, EventKinds.APPROVAL_REQUESTED, approvalData("apr_1", "tsk_1"), "tsk_1")),
        )
        val handler = ApprovalActionHandler(
            context = context,
            sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
            decide = { _, _, _ -> throw ApiException("server_error", "boom", 500) },
            notifier = notifier,
            log = RafiqLog(),
        )

        handler.handle("apr_1", Decision.DENY, "cid_deny", id, "Edit src/auth/login.py")

        val notification = shadowOf(notificationManager).getNotification(id)
        assertNotNull(notification)
        assertEquals(
            "Could not send your decision. Open RafiqSham to try again.",
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(2, notification.actions.size)
    }

    @Test
    fun `approval action handler treats 404 409 and 410 as already gone`() = runBlocking {
        for (status in listOf(404, 409, 410)) {
            val id = RafiqNotifier.approvalNotificationId("apr_gone_$status")
            notifier.notifyEvents(
                listOf(
                    event(
                        seq = 90L + status,
                        kind = EventKinds.APPROVAL_REQUESTED,
                        data = approvalData("apr_gone_$status", "tsk_1"),
                        taskId = "tsk_1",
                    ),
                ),
            )
            val handler = ApprovalActionHandler(
                context = context,
                sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
                decide = { _, _, _ -> throw ApiException("already_resolved", "gone", status) },
                notifier = notifier,
                log = RafiqLog(),
            )

            handler.handle("apr_gone_$status", Decision.APPROVE, "cid_$status", id, "Edit src/auth/login.py")

            val notification = shadowOf(notificationManager).getNotification(id)
            assertNotNull("status=$status", notification)
            assertEquals(
                "status=$status",
                "This approval is no longer pending.",
                notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
            )
            assertTrue("status=$status", notification.actions.isNullOrEmpty())
        }
    }

    @Test
    fun `approval action handler does nothing when not paired`() = runBlocking {
        var called = false
        val handler = ApprovalActionHandler(
            context = context,
            sessionStore = sessionStore(null),
            decide = { _, _, _ -> called = true },
            notifier = notifier,
            log = RafiqLog(),
        )
        val id = RafiqNotifier.approvalNotificationId("apr_1")
        handler.handle("apr_1", Decision.APPROVE, "cid_1", id, "Title")
        assertFalse(called)
        assertNull(shadowOf(notificationManager).getNotification(id))
    }

    // --- PushEndpointStore ---

    @Test
    fun `push endpoint store round trips and clears`() {
        assertNull(endpointStore.load())
        val stored = StoredPushEndpoint(
            endpoint = "https://ntfy.example/up/abc",
            p256dh = "p256dh-key",
            auth = "auth-key",
            serverId = "srv_1",
        )
        endpointStore.save(stored)
        assertEquals(stored, endpointStore.load())
        assertNull(StoredPushEndpoint("https://ntfy.example/up/x", null, null).p256dh)
        endpointStore.clear()
        assertNull(endpointStore.load())
    }

    // --- PushPayloadCodec ---

    @Test
    fun `push payload codec decodes v1 and rejects malformed payloads`() {
        val raw = """{"v":1,"seq":1042,"kind":"approval.requested","task_id":"tsk_1","approval_id":"apr_1"}"""
        val payload = PushPayloadCodec.decode(raw)
        assertEquals(PushPayload(v = 1, seq = 1042, kind = "approval.requested", taskId = "tsk_1", approvalId = "apr_1"), payload)
        assertEquals(payload, PushPayloadCodec.decode(raw.toByteArray(Charsets.UTF_8)))

        assertNull(PushPayloadCodec.decode("not-json"))
        assertNull(PushPayloadCodec.decode("""{"v":2,"seq":1,"kind":"approval.requested"}"""))
        assertNull(PushPayloadCodec.decode("""{"v":1,"seq":-1,"kind":"approval.requested"}"""))
        assertNull(PushPayloadCodec.decode("""{"v":1,"seq":1,"kind":"   "}"""))
        assertNull(PushPayloadCodec.decode("[]"))
        assertNull(PushPayloadCodec.decode(""))
    }

    // --- A1: confirm before approve / auth-required approvals ---

    @Test
    @Config(sdk = [31])
    fun `confirm before approve requires authentication on the approve action on api 31`() {
        val confirmNotifier = RafiqNotifier(
            context = context,
            log = RafiqLog(),
            settingsRepository = FakeSettings(confirmBeforeApprove = true),
        )
        confirmNotifier.notifyEvents(
            listOf(event(300, EventKinds.APPROVAL_REQUESTED, approvalData("apr_auth31", "tsk_auth31"), "tsk_auth31")),
        )
        val notification = shadowOf(notificationManager).getNotification(
            RafiqNotifier.approvalNotificationId("apr_auth31"),
        )
        assertNotNull(notification)
        assertEquals(2, notification.actions.size)
        assertTrue(notification.actions[0].isAuthenticationRequired())
        assertFalse(notification.actions[1].isAuthenticationRequired())
        assertEquals("Approve", notification.actions[0].title.toString())
        assertEquals("Deny", notification.actions[1].title.toString())
        assertTrue(shadowOf(notification.actions[0].actionIntent).isBroadcast)
        assertTrue(shadowOf(notification.actions[1].actionIntent).isBroadcast)

        val plainNotifier = RafiqNotifier(
            context = context,
            log = RafiqLog(),
            settingsRepository = FakeSettings(confirmBeforeApprove = false),
        )
        plainNotifier.notifyEvents(
            listOf(event(301, EventKinds.APPROVAL_REQUESTED, approvalData("apr_plain31", "tsk_plain31"), "tsk_plain31")),
        )
        val plain = shadowOf(notificationManager).getNotification(
            RafiqNotifier.approvalNotificationId("apr_plain31"),
        )
        assertNotNull(plain)
        assertFalse(plain.actions[0].isAuthenticationRequired())
    }

    @Test
    @Config(sdk = [29])
    fun `confirm before approve opens the app from the approve action on api 29`() {
        val confirmNotifier = RafiqNotifier(
            context = context,
            log = RafiqLog(),
            settingsRepository = FakeSettings(confirmBeforeApprove = true),
        )
        confirmNotifier.notifyEvents(
            listOf(event(302, EventKinds.APPROVAL_REQUESTED, approvalData("apr_auth29", "tsk_auth29"), "tsk_auth29")),
        )
        val notification = shadowOf(notificationManager).getNotification(
            RafiqNotifier.approvalNotificationId("apr_auth29"),
        )
        assertNotNull(notification)
        assertEquals(2, notification.actions.size)

        val approve = shadowOf(notification.actions[0].actionIntent)
        assertTrue(approve.isActivity)
        val approveIntent = approve.savedIntent
        assertEquals(MainActivity::class.java.name, approveIntent.component?.className)
        assertEquals("rafiq://open/approvals", approveIntent.dataString)
        assertEquals(
            RafiqNotifier.DESTINATION_APPROVALS,
            approveIntent.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION),
        )
        assertEquals("apr_auth29", approveIntent.getStringExtra(RafiqNotifier.EXTRA_APPROVAL_ID))

        // Deny stays a one-tap broadcast.
        val deny = shadowOf(notification.actions[1].actionIntent)
        assertTrue(deny.isBroadcast)
        assertEquals("deny", deny.savedIntent.getStringExtra(ApprovalActionReceiver.EXTRA_DECISION))
        assertEquals("apr_auth29", deny.savedIntent.getStringExtra(ApprovalActionReceiver.EXTRA_APPROVAL_ID))
    }

    @Test
    @Config(sdk = [29])
    fun `approve action stays a broadcast on api 29 when confirm before approve is off`() {
        val plainNotifier = RafiqNotifier(
            context = context,
            log = RafiqLog(),
            settingsRepository = FakeSettings(confirmBeforeApprove = false),
        )
        plainNotifier.notifyEvents(
            listOf(event(303, EventKinds.APPROVAL_REQUESTED, approvalData("apr_plain29", "tsk_plain29"), "tsk_plain29")),
        )
        val notification = shadowOf(notificationManager).getNotification(
            RafiqNotifier.approvalNotificationId("apr_plain29"),
        )
        assertNotNull(notification)
        assertTrue(shadowOf(notification.actions[0].actionIntent).isBroadcast)
        assertTrue(shadowOf(notification.actions[1].actionIntent).isBroadcast)
    }

    @Test
    fun `approve is not sent and the notification says so when the device stays locked`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_locked")
        notifier.notifyEvents(
            listOf(event(310, EventKinds.APPROVAL_REQUESTED, approvalData("apr_locked", "tsk_locked"), "tsk_locked")),
        )
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val app = context as Application
        clearStartedActivities(app)
        shadowOf(keyguard).setIsDeviceLocked(true)
        var called = false
        val log = RafiqLog()
        try {
            val handler = ApprovalActionHandler(
                context = context,
                sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
                decide = { _, _, _ -> called = true },
                notifier = notifier,
                log = log,
                settingsRepository = FakeSettings(confirmBeforeApprove = true),
                unlockWaitMs = 200,
            )

            handler.handle("apr_locked", Decision.APPROVE, "cid_locked", id, "Edit src/auth/login.py")

            assertFalse("Locked device must not send an approval decision", called)
            assertNull("Android blocks activity starts from a receiver", shadowOf(app).nextStartedActivity)
            assertTrue(log.lastLines().any { it.contains("approve_needs_unlock") && it.contains("apr_locked") })
            val notification = shadowOf(notificationManager).getNotification(id)
            assertEquals(
                context.getString(R.string.notification_approval_needs_unlock),
                notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
            )
            assertEquals("Approve and Deny must stay available", 2, notification.actions.size)
        } finally {
            shadowOf(keyguard).setIsDeviceLocked(false)
        }
    }

    @Test
    fun `approve is sent when the device reports unlocked shortly after the PIN is entered`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_race")
        var lockedReads = 3
        var decidedAtReads: Int? = null
        val handler = ApprovalActionHandler(
            context = context,
            sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
            decide = { _, _, _ -> decidedAtReads = lockedReads },
            notifier = notifier,
            log = RafiqLog(),
            settingsRepository = FakeSettings(confirmBeforeApprove = true),
            deviceLockedProvider = { lockedReads-- > 0 },
        )

        handler.handle("apr_race", Decision.APPROVE, "cid_race", id, "Edit src/auth/login.py")

        assertEquals("Decide exactly once the device reports unlocked", -1, decidedAtReads)
        assertEquals(-1, lockedReads)
        val notification = shadowOf(notificationManager).getNotification(id)
        assertEquals("Approved", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun `deny action still decides immediately while locked with confirm on`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_deny_locked")
        notifier.notifyEvents(
            listOf(
                event(
                    311,
                    EventKinds.APPROVAL_REQUESTED,
                    approvalData("apr_deny_locked", "tsk_locked"),
                    "tsk_locked",
                ),
            ),
        )
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val app = context as Application
        clearStartedActivities(app)
        shadowOf(keyguard).setIsDeviceLocked(true)
        var called: Triple<String, Decision, String>? = null
        try {
            val handler = ApprovalActionHandler(
                context = context,
                sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
                decide = { approvalId, decision, clientDecisionId ->
                    called = Triple(approvalId, decision, clientDecisionId)
                },
                notifier = notifier,
                log = RafiqLog(),
                settingsRepository = FakeSettings(confirmBeforeApprove = true),
            )

            handler.handle("apr_deny_locked", Decision.DENY, "cid_deny_locked", id, "Edit src/auth/login.py")

            assertEquals(Triple("apr_deny_locked", Decision.DENY, "cid_deny_locked"), called)
            assertNull(shadowOf(app).nextStartedActivity)
            val notification = shadowOf(notificationManager).getNotification(id)
            assertNotNull(notification)
            assertEquals("Denied", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertTrue(notification.actions.isNullOrEmpty())
        } finally {
            shadowOf(keyguard).setIsDeviceLocked(false)
        }
    }

    @Test
    fun `approve still decides while locked when confirm before approve is off`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_plain_locked")
        notifier.notifyEvents(
            listOf(
                event(
                    312,
                    EventKinds.APPROVAL_REQUESTED,
                    approvalData("apr_plain_locked", "tsk_locked"),
                    "tsk_locked",
                ),
            ),
        )
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val app = context as Application
        clearStartedActivities(app)
        shadowOf(keyguard).setIsDeviceLocked(true)
        var called = false
        try {
            val handler = ApprovalActionHandler(
                context = context,
                sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
                decide = { _, _, _ -> called = true },
                notifier = notifier,
                log = RafiqLog(),
                settingsRepository = FakeSettings(confirmBeforeApprove = false),
            )

            handler.handle("apr_plain_locked", Decision.APPROVE, "cid_plain_locked", id, "Edit src/auth/login.py")

            assertTrue(called)
            assertNull(shadowOf(app).nextStartedActivity)
            val notification = shadowOf(notificationManager).getNotification(id)
            assertNotNull(notification)
            assertEquals("Approved", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        } finally {
            shadowOf(keyguard).setIsDeviceLocked(false)
        }
    }

    @Test
    fun `approve decides immediately while unlocked with confirm before approve on`() = runBlocking {
        val id = RafiqNotifier.approvalNotificationId("apr_unlocked")
        notifier.notifyEvents(
            listOf(
                event(
                    313,
                    EventKinds.APPROVAL_REQUESTED,
                    approvalData("apr_unlocked", "tsk_unlocked"),
                    "tsk_unlocked",
                ),
            ),
        )
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val app = context as Application
        clearStartedActivities(app)
        shadowOf(keyguard).setIsDeviceLocked(false)
        var called = false
        val handler = ApprovalActionHandler(
            context = context,
            sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
            decide = { _, _, _ -> called = true },
            notifier = notifier,
            log = RafiqLog(),
            settingsRepository = FakeSettings(confirmBeforeApprove = true),
        )

        handler.handle("apr_unlocked", Decision.APPROVE, "cid_unlocked", id, "Edit src/auth/login.py")

        assertTrue(called)
        assertNull(shadowOf(app).nextStartedActivity)
        val notification = shadowOf(notificationManager).getNotification(id)
        assertNotNull(notification)
        assertEquals("Approved", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun `posted notifications only alert once`() {
        notifier.notifyEvents(
            listOf(
                event(320, EventKinds.APPROVAL_REQUESTED, approvalData("apr_once", "tsk_once"), "tsk_once"),
                event(321, EventKinds.BRIEF_POSTED, briefData("# Morning\n- Item")),
            ),
        )
        val approval = shadowOf(notificationManager).getNotification(RafiqNotifier.approvalNotificationId("apr_once"))
        assertNotNull(approval)
        assertTrue((approval.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        val brief = shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(321))
        assertNotNull(brief)
        assertTrue((brief.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
    }

    // --- R5b ---

    @Test
    @Config(sdk = [31])
    fun `notifier fails closed when confirm before approve setting cannot be read`() {
        val log = RafiqLog()
        val brokenNotifier = RafiqNotifier(
            context = context,
            log = log,
            settingsRepository = FakeSettings(readFailure = IllegalStateException("datastore unavailable")),
        )

        brokenNotifier.notifyEvents(
            listOf(
                event(
                    330,
                    EventKinds.APPROVAL_REQUESTED,
                    approvalData("apr_broken", "tsk_broken"),
                    "tsk_broken",
                ),
            ),
        )

        val notification = shadowOf(notificationManager).getNotification(
            RafiqNotifier.approvalNotificationId("apr_broken"),
        )
        assertNotNull(notification)
        assertEquals(2, notification.actions.size)
        assertTrue(
            "Approve must require authentication when the settings read fails",
            notification.actions[0].isAuthenticationRequired(),
        )
        assertFalse(notification.actions[1].isAuthenticationRequired())
        assertTrue(log.lastLines().any { it.contains("confirm_before_approve_lookup_failed") })
    }

    @Test
    fun `notifier and handler read settings in the caller's coroutine without runBlocking`() = runBlocking {
        val callerJob = currentCoroutineContext()[Job]
        var notifierSettingsJob: Job? = null
        var notifierLookupJob: Job? = null
        val notifierWithFlows = RafiqNotifier(
            context = context,
            log = RafiqLog(),
            settingsRepository = FakeSettings(
                customSettings = flow {
                    notifierSettingsJob = currentCoroutineContext()[Job]
                    emit(AppSettings(confirmBeforeApprove = true))
                },
            ),
            approvalLookup = {
                notifierLookupJob = currentCoroutineContext()[Job]
                null
            },
        )

        notifierWithFlows.notifyForEvents(
            listOf(
                event(
                    340,
                    EventKinds.APPROVAL_REQUESTED,
                    approvalData("apr_suspend", "tsk_suspend"),
                    "tsk_suspend",
                ),
            ),
        )

        assertSame("notifier settings read must use the caller's coroutine", callerJob, notifierSettingsJob)
        assertSame("approval lookup must use the caller's coroutine", callerJob, notifierLookupJob)

        var handlerSettingsJob: Job? = null
        val handler = ApprovalActionHandler(
            context = context,
            sessionStore = sessionStore(Session("http://127.0.0.1:7432", "srv_1", "box", "dev_1", "tok_secret")),
            decide = { _, _, _ -> },
            notifier = notifierWithFlows,
            log = RafiqLog(),
            settingsRepository = FakeSettings(
                customSettings = flow {
                    handlerSettingsJob = currentCoroutineContext()[Job]
                    emit(AppSettings(confirmBeforeApprove = false))
                },
            ),
            deviceLockedProvider = { false },
        )

        handler.handle(
            "apr_suspend",
            Decision.APPROVE,
            "cid_suspend",
            RafiqNotifier.approvalNotificationId("apr_suspend"),
            "Edit src/auth/login.py",
        )

        assertSame("handler settings read must use the caller's coroutine", callerJob, handlerSettingsJob)
    }

    // --- helpers ---

    private fun RafiqNotifier.notifyEvents(events: List<Event>): List<Int> =
        runBlocking { notifyForEvents(events) }

    private fun briefData(markdown: String): JsonObject = buildJsonObject {
        putJsonObject("message") {
            put("id", "msg_brief")
            put("role", "assistant")
            put("text", markdown)
            put("created_at", "2026-12-19T05:00:00Z")
        }
    }

    private fun event(seq: Long, kind: String, data: JsonObject, taskId: String? = null): Event = Event(
        seq = seq,
        id = "evt_$seq",
        ts = "2026-12-19T10:00:00Z",
        kind = kind,
        taskId = taskId,
        data = data,
    )

    private fun approvalData(
        id: String,
        taskId: String,
        title: String = "Edit src/auth/login.py",
        rawInput: String = "SECRET_RAW_INPUT_SHOULD_NOT_LEAK",
        state: String = "pending",
    ): JsonObject = buildJsonObject {
        putJsonObject("approval") {
            put("id", id)
            put("task_id", taskId)
            put("agent", "claude-code")
            put("title", title)
            put("kind", "edit")
            put("raw_input", rawInput)
            put("state", state)
            put("created_at", "2026-12-17T06:52:40Z")
            put("expires_at", "2026-12-17T07:22:40Z")
        }
    }

    private fun taskData(task: Task): JsonObject = buildJsonObject {
        put("task", RafiqJson.encodeToJsonElement(task))
    }

    private fun allTexts(notification: Notification): String = listOf(
        notification.extras.getCharSequence(Notification.EXTRA_TITLE),
        notification.extras.getCharSequence(Notification.EXTRA_TEXT),
        notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT),
        notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
        notification.tickerText,
    ).joinToString("\n") { it?.toString().orEmpty() }

    private fun clearStartedActivities(app: Application) {
        while (shadowOf(app).nextStartedActivity != null) {
            // drain
        }
    }

    private class FakeSettings(
        confirmBeforeApprove: Boolean = false,
        readFailure: Throwable? = null,
        customSettings: Flow<AppSettings>? = null,
    ) : SettingsRepository {
        private val state = MutableStateFlow(AppSettings(confirmBeforeApprove = confirmBeforeApprove))
        override val settings: Flow<AppSettings> = customSettings
            ?: readFailure?.let { failure -> flow<AppSettings> { throw failure } }
            ?: state.asStateFlow()

        override suspend fun getLastSeq(): Long = state.value.lastSeq

        override suspend fun setLastSeq(seq: Long) {
            state.value = state.value.copy(lastSeq = seq)
        }

        override suspend fun setThemePreset(preset: ThemePreset) {
            state.value = state.value.copy(themePreset = preset)
        }

        override suspend fun syncLanguageFromSystem(language: AppLanguage) {
            state.value = state.value.copy(language = language)
        }

        override suspend fun setPushMode(mode: PushMode) {
            state.value = state.value.copy(pushMode = mode)
        }

        override suspend fun setUseFakeServer(enabled: Boolean) {
            state.value = state.value.copy(useFakeServer = enabled)
        }

        override suspend fun setConfirmBeforeApprove(confirm: Boolean) {
            state.value = state.value.copy(confirmBeforeApprove = confirm)
        }
    }

    private fun sessionStore(session: Session?): SessionStore = object : SessionStore {
        private var current: Session? = session
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }
        override suspend fun clear() {
            current = null
        }
    }
}
