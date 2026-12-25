package app.rafiq

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.local.toDomain
import app.rafiq.data.local.toEntity
import app.rafiq.data.push.AlarmApprovalReminders
import app.rafiq.data.push.AlertKeeper
import app.rafiq.data.push.ApprovalReminderHandler
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.data.push.commandPreview
import app.rafiq.data.push.reminderSlots
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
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
import java.io.IOException
import java.time.Instant

/** Alerts stay until they are decided or read, and remind before an approval runs out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AlertsStayTest {

    private lateinit var app: Application
    private lateinit var manager: NotificationManager
    private lateinit var alarms: AlarmManager
    private lateinit var database: RafiqDatabase
    private lateinit var notifier: RafiqNotifier
    private lateinit var keeper: AlertKeeper
    private val log = RafiqLog()
    private var now = at("2026-12-25T10:00:00Z")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        alarms = app.getSystemService(AlarmManager::class.java)
        database = Room.inMemoryDatabaseBuilder(app, RafiqDatabase::class.java).allowMainThreadQueries().build()
        notifier = RafiqNotifier(
            context = app,
            log = log,
            approvalLookup = { database.approvalDao().getById(it)?.state },
            nowMs = { now },
            reminders = AlarmApprovalReminders(app, log) { now },
        )
        notifier.ensureChannels()
        keeper = AlertKeeper(notifier, database.approvalDao(), database.taskDao(), log) { now }
    }

    @After
    fun tearDown() {
        manager.cancelAll()
        database.close()
    }

    // --- opening and closing the app ---

    @Test
    fun `opening the app keeps an undecided approval and clears a decided one`() = runBlocking {
        val open = approval("apr_open")
        val decided = approval("apr_decided")
        notifier.notifyForEvents(listOf(requested(1, open), requested(2, decided)))
        store(open, decided.copy(state = ApprovalState.DENIED))

        keeper.onAppForeground()

        assertNotNull(alertOf(open))
        assertNull(alertOf(decided))
        assertEquals("the decided one has no reminder left", setOf("apr_open"), remindedApprovals())
    }

    @Test
    fun `an approval that ran out is cleared when the app opens`() = runBlocking {
        val open = approval("apr_late")
        notifier.notifyForEvents(listOf(requested(1, open)))
        store(open)
        now = at("2026-12-25T10:31:00Z")

        keeper.onAppForeground()

        assertNull(alertOf(open))
        keeper.onAppBackground()
        assertNull("it can't be decided any more", alertOf(open))
    }

    @Test
    fun `closing the app brings back open approvals without a sound`() = runBlocking {
        val open = approval("apr_back")
        store(open, approval("apr_done").copy(state = ApprovalState.APPROVED))

        keeper.onAppBackground()

        val alert = alertOf(open)
        assertNotNull(alert)
        assertEquals(NotificationCompat.GROUP_ALERT_SUMMARY, NotificationCompat.getGroupAlertBehavior(alert!!))
        assertEquals(1, manager.activeNotifications.size)
        assertEquals(setOf("apr_back"), remindedApprovals())
    }

    @Test
    fun `closing the app leaves an alert that is still there alone`() = runBlocking {
        val open = approval("apr_kept")
        store(open)
        notifier.notifyForEvents(listOf(requested(1, open)))
        val before = alertOf(open)

        keeper.onAppBackground()

        assertTrue(before === alertOf(open))
    }

    @Test
    fun `a task alert goes when its page is opened or the task went on`() = runBlocking {
        val read = task("tsk_read", TaskState.FAILED)
        val unread = task("tsk_unread", TaskState.FAILED)
        val goneOn = task("tsk_goneon", TaskState.NEEDS_YOU)
        notifier.notifyForEvents(listOf(updated(1, read), updated(2, unread), updated(3, goneOn)))
        for (task in listOf(read, unread, goneOn.copy(state = TaskState.WORKING))) {
            database.taskDao().upsert(task.toEntity(lastEventSeq = 3))
        }

        keeper.onAppForeground()
        assertEquals(setOf(1, 2), manager.activeNotifications.map { it.id }.toSet())

        notifier.clearTaskAlerts("tsk_read")
        assertEquals(setOf(2), manager.activeNotifications.map { it.id }.toSet())
    }

    @Test
    fun `the brief waits for Chat and passing alerts go when the app opens`() = runBlocking {
        notifier.notifyForEvents(
            listOf(
                event(1, EventKinds.BRIEF_POSTED, buildJsonObject { put("text", "# Morning") }),
                event(2, EventKinds.SERVER_NOTICE, buildJsonObject { put("text", "Push stopped working.") }),
            ),
        )
        notifier.postScheduledTaskProblem("sched", "Nightly", "Not started.")

        keeper.onAppForeground()
        val scheduled = RafiqNotifier.scheduledTaskNotificationId("sched")
        assertEquals(setOf(1, scheduled), manager.activeNotifications.map { it.id }.toSet())

        notifier.clearBriefAlerts()
        assertEquals(setOf(scheduled), manager.activeNotifications.map { it.id }.toSet())
    }

    @Test
    fun `a decision made in the open app takes its alert and reminders away`() = runBlocking {
        val open = approval("apr_inapp")
        notifier.notifyForEvents(listOf(requested(1, open)))
        assertEquals(setOf("apr_inapp"), remindedApprovals())
        setForeground(true)
        try {
            notifier.notifyForBackgroundEvents(listOf(resolved(2, open)))
        } finally {
            setForeground(false)
        }
        assertNull(alertOf(open))
        assertTrue(remindedApprovals().isEmpty())
    }

    // --- reminders ---

    @Test
    fun `reminders come around half the time and around five minutes before the end`() {
        val start = at("2026-12-25T10:00:00Z")
        val minute = 60_000L
        val slots = reminderSlots(start, start + 30 * minute, start)
        assertEquals(2, slots.size)
        assertTrue(start + 15 * minute in slots[0].startMs..(slots[0].startMs + slots[0].windowMs))
        assertTrue(start + 25 * minute in slots[1].startMs..(slots[1].startMs + slots[1].windowMs))
        assertTrue("never at or after the end", slots[1].startMs + slots[1].windowMs < start + 30 * minute)

        assertEquals("only the last one is left", 1, reminderSlots(start, start + 30 * minute, start + 12 * minute).size)
        assertTrue(reminderSlots(start, start + 30 * minute, start + 25 * minute).isEmpty())
        assertTrue("too short for a reminder", reminderSlots(start, start + 10 * minute, start).isEmpty())
    }

    @Test
    fun `an approval plans two alarms and a decision cancels both`() = runBlocking {
        val open = approval("apr_alarm")
        notifier.notifyForEvents(listOf(requested(1, open)))
        assertEquals(2, shadowOf(alarms).scheduledAlarms.size)

        notifier.notifyForEvents(listOf(resolved(2, open)))
        assertTrue(shadowOf(alarms).scheduledAlarms.isEmpty())

        val sent = approval("apr_sent")
        notifier.notifyForEvents(listOf(requested(3, sent)))
        notifier.postApprovalDecided(5, "t", Decision.DENY, sent.id)
        assertTrue(shadowOf(alarms).scheduledAlarms.isEmpty())
    }

    @Test
    fun `a due reminder sounds again and says when the approval ends`() = runBlocking {
        val open = approval("apr_due")
        store(open)
        now = at("2026-12-25T10:16:00Z")

        handler(onServer = { listOf(open) }).handle(open.id)

        val alert = alertOf(open)
        assertNotNull(alert)
        assertTrue(text(alert!!).startsWith("Still waiting for you."))
        assertEquals("it must sound again", 0, alert.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        assertEquals(2, alert.actions.size)
    }

    @Test
    fun `no reminder after a decision on the phone or on the PC or after the end`() = runBlocking {
        val open = approval("apr_none")
        store(open.copy(state = ApprovalState.APPROVED))
        handler(onServer = { listOf(open) }).handle(open.id)
        assertNull(alertOf(open))

        // The phone still thinks it is open, but it was decided on the PC.
        val elsewhere = approval("apr_pc")
        store(elsewhere)
        notifier.notifyForEvents(listOf(requested(1, elsewhere)))
        handler(onServer = { emptyList() }).handle(elsewhere.id)
        assertNull(alertOf(elsewhere))

        val over = approval("apr_over")
        store(over)
        now = at("2026-12-25T10:30:00Z")
        handler(onServer = { listOf(over) }).handle(over.id)
        assertNull(alertOf(over))
    }

    @Test
    fun `an unreachable server does not stop a reminder but an unknown approval does`() = runBlocking {
        val open = approval("apr_offline")
        store(open)
        handler(onServer = { throw IOException("down") }).handle(open.id)
        assertNotNull(alertOf(open))

        handler(onServer = { throw IOException("down") }).handle("apr_unknown")
        assertEquals(1, manager.activeNotifications.size)
    }

    // --- the command ---

    @Test
    fun `the alert shows the first line of the command and the locked phone does not`() = runBlocking {
        val raw = "{\n  \"command\": \"npm test\\nrm -rf build\",\n  \"description\": \"Run\"\n}"
        val run = approval("apr_cmd").copy(kind = ApprovalKind.EXECUTE, rawInput = raw)
        notifier.notifyForEvents(listOf(requested(1, run)))

        val alert = alertOf(run)!!
        assertEquals("npm test", text(alert))
        val big = alert.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(big, big.contains("There is more."))
        assertFalse(big, big.contains("rm -rf"))
        assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
        val locked = alert.publicVersion.extras
        assertEquals("An agent needs your approval. Unlock to see it.", locked.getString(Notification.EXTRA_TEXT))
        assertFalse(locked.getString(Notification.EXTRA_TITLE)!!.contains("npm"))
    }

    @Test
    fun `the command is found in plain text and in cut JSON and only for commands`() {
        val run = approval("apr_x").copy(kind = ApprovalKind.EXECUTE)
        fun preview(raw: String?) = run.copy(rawInput = raw).commandPreview()

        assertEquals("git push" to false, preview("git push")!!.let { it.firstLine to it.hasMore })
        assertEquals("ls -la" to false, preview("{\"command\": [\"ls\", \"-la\"]}")!!.let { it.firstLine to it.hasMore })
        val cut = "{\n  \"command\": \"echo \\\"a\\\" " + "a".repeat(2_800) +
            "\n[Rafiq cut 6200 characters here]\nrm -rf /\"\n}"
        val fromCut = preview(cut)!!
        assertTrue(fromCut.firstLine.startsWith("echo \"a\" aaa"))
        assertTrue(fromCut.firstLine.length <= 201)
        assertTrue(fromCut.hasMore)
        assertEquals("a\uFFFDb", preview("a\u202Eb")!!.firstLine)
        assertNull(preview("{\"file_path\": \"x\"}"))
        assertNull(preview(null))
        assertNull(run.copy(kind = ApprovalKind.EDIT, rawInput = "secret").commandPreview())
    }

    // --- after a long absence ---

    @Test
    fun `events older than a day give one summary instead of an alert each`() = runBlocking {
        val old = "2026-12-23T10:00:00Z"
        val stillOpen = approval("apr_long").copy(createdAt = old, expiresAt = "2026-12-26T10:00:00Z")
        val expired = approval("apr_gone").copy(createdAt = old, expiresAt = "2026-12-23T10:30:00Z")
        val fresh = task("tsk_new", TaskState.DONE)

        val posted = notifier.notifyForBackgroundEvents(
            listOf(
                updated(1, task("tsk_a", TaskState.FAILED)).copy(ts = old),
                updated(2, task("tsk_b", TaskState.DONE)).copy(ts = old),
                requested(3, expired).copy(ts = old),
                requested(4, stillOpen).copy(ts = old),
                updated(5, fresh),
            ),
        )

        val expected = setOf(RafiqNotifier.OLD_UPDATES_ID, RafiqNotifier.approvalNotificationId("apr_long"), 5)
        assertEquals(expected, posted.toSet())
        assertEquals(expected, manager.activeNotifications.map { it.id }.toSet())
    }

    @Test
    fun `old events that never alert give no summary`() = runBlocking {
        val working = updated(1, task("tsk_w", TaskState.WORKING)).copy(ts = "2026-12-20T10:00:00Z")
        assertTrue(notifier.notifyForBackgroundEvents(listOf(working)).isEmpty())
        assertEquals(0, manager.activeNotifications.size)
    }

    // --- one early stop, one alert ---

    @Test
    fun `the notice of an early stop takes the place of the task alert`() = runBlocking {
        val stopped = task("tsk_early", TaskState.NEEDS_YOU).copy(needsYouReason = "review")
        val why = "Fix login: The agent stopped early."
        notifier.notifyForEvents(listOf(updated(1, stopped)))
        notifier.notifyForEvents(
            listOf(
                event(2, EventKinds.SERVER_NOTICE, buildJsonObject { put("text", why) }).copy(taskId = stopped.id),
            ),
        )

        val only = manager.activeNotifications.single()
        assertEquals(1, only.id)
        assertEquals("Task needs you", only.notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(why, text(only.notification))
        assertTrue(only.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    // --- helpers ---

    private fun at(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private fun handler(onServer: suspend () -> List<Approval>) = ApprovalReminderHandler(
        isPaired = { true },
        localApproval = { id -> database.approvalDao().getById(id)?.toDomain() },
        pendingOnServer = onServer,
        notifier = notifier,
        log = log,
    )

    private suspend fun store(vararg approvals: Approval) = approvals.forEach {
        database.approvalDao().upsert(it.toEntity())
    }

    private fun alertOf(approval: Approval): Notification? =
        shadowOf(manager).getNotification(RafiqNotifier.approvalNotificationId(approval.id))

    private fun text(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    private fun remindedApprovals(): Set<String> = shadowOf(alarms).scheduledAlarms
        .map { shadowOf(it.operation).savedIntent.getStringExtra("approval_id")!! }.toSet()

    private fun approval(id: String) = Approval(
        id = id,
        taskId = "tsk_1",
        agent = "claude-code",
        title = "Edit README.md",
        kind = ApprovalKind.EDIT,
        state = ApprovalState.PENDING,
        createdAt = "2026-12-25T10:00:00Z",
        expiresAt = "2026-12-25T10:30:00Z",
    )

    private fun task(id: String, state: TaskState) = Task(
        id = id,
        title = "Fix login",
        state = state,
        agent = "dsh",
        createdAt = "2026-12-25T09:00:00Z",
        updatedAt = "2026-12-25T10:00:00Z",
    )

    private fun event(seq: Long, kind: String, data: JsonObject) =
        Event(seq = seq, id = "evt_$seq", ts = "2026-12-25T10:00:00Z", kind = kind, data = data)

    private fun requested(seq: Long, approval: Approval) = event(
        seq,
        EventKinds.APPROVAL_REQUESTED,
        buildJsonObject { put("approval", RafiqJson.encodeToJsonElement(approval)) },
    )

    private fun resolved(seq: Long, approval: Approval) = event(
        seq,
        EventKinds.APPROVAL_RESOLVED,
        buildJsonObject {
            put("approval", RafiqJson.encodeToJsonElement(approval.copy(state = ApprovalState.APPROVED)))
        },
    )

    private fun updated(seq: Long, task: Task) =
        event(seq, EventKinds.TASK_UPDATED, buildJsonObject { put("task", RafiqJson.encodeToJsonElement(task)) })

    private fun setForeground(foreground: Boolean) {
        val owner = ProcessLifecycleOwner.get()
        val type = owner.javaClass
        val handler = type.getDeclaredField("handler").apply { isAccessible = true }
        if (handler.get(owner) == null) {
            type.declaredMethods.first { it.name.startsWith("attach") && it.parameterCount == 1 }.invoke(owner, app)
        }
        val steps = if (foreground) {
            listOf("activityStarted", "activityResumed")
        } else {
            listOf("activityPaused", "dispatchPauseIfNeeded", "activityStopped")
        }
        for (step in steps) {
            type.declaredMethods.first { it.name.startsWith(step) && it.parameterCount == 0 }.invoke(owner)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
