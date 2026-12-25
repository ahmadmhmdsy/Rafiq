package app.rafiq

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.ApprovalEntity
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.push.PushCatchUp
import app.rafiq.data.push.PushFetchWorker
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PushCatchUpTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private lateinit var notifier: RafiqNotifier
    private lateinit var api: CatchUpStub

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        notifier = RafiqNotifier(context, RafiqLog(), nowMs = { NOW_MS })
        api = CatchUpStub(FakeAgentApi(FakeBackendState(), Dispatchers.Unconfined, RafiqLog()))
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
    }

    @Test
    fun `handle fetches from pushed seq minus one with the catch-up limit and notifies`() = runBlocking {
        api.events = listOf(approvalRequestedEvent(1042, "apr_1", "tsk_1"))
        val catchUp = PushCatchUp(api, notifier, RafiqLog())

        val result = catchUp.handle(
            PushPayload(v = 1, seq = 1042, kind = EventKinds.APPROVAL_REQUESTED, taskId = "tsk_1", approvalId = "apr_1"),
        )

        assertEquals(listOf(1041L to PushCatchUp.PUSH_FETCH_LIMIT), api.eventsSinceCalls)
        assertEquals(500, PushCatchUp.PUSH_FETCH_LIMIT)
        assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_1")), result.posted)
        assertNotNull(
            shadowOf(notificationManager).getNotification(RafiqNotifier.approvalNotificationId("apr_1")),
        )
    }

    @Test
    fun `handle clamps since to zero when the pushed seq is zero`() = runBlocking {
        val catchUp = PushCatchUp(api, notifier, RafiqLog())

        catchUp.handle(PushPayload(v = 1, seq = 0, kind = EventKinds.BRIEF_POSTED))

        assertEquals(listOf(0L to 500), api.eventsSinceCalls)
    }

    @Test
    fun `handle is idempotent when the same batch arrives twice`() = runBlocking {
        api.events = listOf(
            approvalRequestedEvent(1042, "apr_1", "tsk_1"),
            taskUpdatedEvent(1043, "tsk_2", "needs_you"),
        )
        val catchUp = PushCatchUp(api, notifier, RafiqLog())
        val payload = PushPayload(v = 1, seq = 1042, kind = EventKinds.APPROVAL_REQUESTED)

        val first = catchUp.handle(payload)
        val second = catchUp.handle(payload)

        assertEquals(first, second)
        assertEquals(
            "Duplicate wake-ups must replace, not duplicate, notifications",
            2,
            shadowOf(notificationManager).allNotifications.size,
        )
    }

    @Test
    fun `handle returns empty when the server has no events for the wake`() = runBlocking {
        val catchUp = PushCatchUp(api, notifier, RafiqLog())
        assertTrue(catchUp.handle(PushPayload(v = 1, seq = 7, kind = EventKinds.TASK_UPDATED)).posted.isEmpty())
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun `handle with sync repository resumes from persisted seq, reads to the push seq and skips when caught up`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = InMemorySettings(initialLastSeq = 10L)
        val syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, RafiqLog()),
            ioDispatcher = Dispatchers.Unconfined,
            onEventsApplied = { events -> notifier.notifyForBackgroundEvents(events) },
        )
        try {
            api.events = (11L..120L).map { seq ->
                if (seq == 120L) {
                    taskUpdatedEvent(seq, "tsk_120", "needs_you")
                } else {
                    Event(
                        seq = seq,
                        id = "evt_$seq",
                        ts = "2026-12-19T10:00:02Z",
                        kind = "custom.noop",
                        taskId = "tsk_$seq",
                        data = buildJsonObject { put("n", seq) },
                    )
                }
            }
            val catchUp = PushCatchUp(api, notifier, RafiqLog(), syncRepository)

            val result = catchUp.handle(
                PushPayload(v = 1, seq = 120, kind = EventKinds.TASK_UPDATED, taskId = "tsk_120"),
            )

            assertEquals(listOf(10L to 500), api.eventsSinceCalls)
            // With a repository, notifications are posted only from onEventsApplied.
            assertTrue(result.posted.isEmpty())
            assertNotNull(
                shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(120L)),
            )
            assertEquals(120L, settings.getLastSeq())
            assertEquals(110, database.eventDao().count())

            // A duplicate wake-up after the catch-up was applied must not fetch or notify again.
            api.events = listOf(approvalRequestedEvent(121, "apr_121", "tsk_121"))
            val second = catchUp.handle(
                PushPayload(v = 1, seq = 120, kind = EventKinds.TASK_UPDATED, taskId = "tsk_120"),
            )
            assertTrue(second.posted.isEmpty())
            assertEquals(1, api.eventsSinceCalls.size)
        } finally {
            syncRepository.stop()
            database.close()
        }
    }

    @Test
    fun `a server restored from an older backup still alerts and the next sync reloads everything`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = InMemorySettings(initialLastSeq = 0L)
        val syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, RafiqLog()),
            ioDispatcher = Dispatchers.Unconfined,
            onEventsApplied = { events -> notifier.notifyForBackgroundEvents(events) },
        )
        try {
            // The phone has seen seq 1..20 of the old history.
            syncRepository.apply((1L..20L).map { taskUpdatedEvent(it, "tsk_old_$it", "working") })
            // The restored server only knows seq 1..11, and seq 11 is a new approval.
            val restored = (1L..10L).map { taskUpdatedEvent(it, "tsk_old_$it", "working") } +
                approvalRequestedEvent(11, "apr_new", "tsk_new")
            api.events = restored

            PushCatchUp(api, notifier, RafiqLog(), syncRepository).handle(
                PushPayload(
                    v = 1, seq = 11, kind = EventKinds.APPROVAL_REQUESTED,
                    taskId = "tsk_new", approvalId = "apr_new",
                ),
            )
            assertNotNull(
                shadowOf(notificationManager).getNotification(RafiqNotifier.approvalNotificationId("apr_new")),
            )

            syncRepository.refresh()
            assertEquals(11L, settings.getLastSeq())
            assertEquals(11, database.eventDao().count())
            assertNotNull(database.approvalDao().getById("apr_new"))
        } finally {
            syncRepository.stop()
            database.close()
        }
    }

    @Test
    fun `concurrent wakes for the same seq fetch apply and notify once`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = InMemorySettings(initialLastSeq = 0L)
        var notifyBatches = 0
        val syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, RafiqLog()),
            ioDispatcher = Dispatchers.Unconfined,
            onEventsApplied = { events ->
                notifyBatches += 1
                notifier.notifyForBackgroundEvents(events)
            },
        )
        try {
            api.events = listOf(taskUpdatedEvent(120, "tsk_120", "needs_you"))
            val catchUp = PushCatchUp(api, notifier, RafiqLog(), syncRepository)
            val payload = PushPayload(v = 1, seq = 120, kind = EventKinds.TASK_UPDATED, taskId = "tsk_120")

            val results = coroutineScope {
                val first = async(Dispatchers.Default) { catchUp.handle(payload) }
                val second = async(Dispatchers.Default) { catchUp.handle(payload) }
                listOf(first.await(), second.await())
            }

            assertTrue(results.all { it.posted.isEmpty() })
            assertEquals(1, api.eventsSinceCalls.size)
            assertEquals(1, notifyBatches)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
            assertNotNull(
                shadowOf(notificationManager).getNotification(RafiqNotifier.eventNotificationId(120L)),
            )
        } finally {
            syncRepository.stop()
            database.close()
        }
    }

    @Test
    fun `foreground app skips notifications but still persists catch-up events`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = InMemorySettings(initialLastSeq = 0L)
        val log = RafiqLog()
        val foregroundNotifier = RafiqNotifier(context, log)
        val syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, log),
            log = log,
            ioDispatcher = Dispatchers.Unconfined,
            onEventsApplied = { events -> foregroundNotifier.notifyForBackgroundEvents(events) },
        )
        setProcessForeground(true)
        try {
            api.events = listOf(approvalRequestedEvent(50, "apr_fg", "tsk_fg"))
            api.pendingApprovals = listOf(pendingApproval("apr_fg", "tsk_fg"))
            val catchUp = PushCatchUp(api, foregroundNotifier, log, syncRepository)

            val result = catchUp.handle(
                PushPayload(v = 1, seq = 50, kind = EventKinds.APPROVAL_REQUESTED, taskId = "tsk_fg", approvalId = "apr_fg"),
            )

            assertTrue(result.posted.isEmpty())
            assertNull(
                shadowOf(notificationManager).getNotification(
                    RafiqNotifier.approvalNotificationId("apr_fg"),
                ),
            )
            assertEquals(50L, settings.getLastSeq())
            assertTrue(log.lastLines().any { it.contains("notify_skip_foreground") && it.contains("apr_fg") })
        } finally {
            setProcessForeground(false)
            syncRepository.stop()
            database.close()
        }
    }

    @Test
    fun `stale approval request after resolution is skipped without notifying`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = InMemorySettings(initialLastSeq = 0L)
        val log = RafiqLog()
        val syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, log),
            log = log,
            ioDispatcher = Dispatchers.Unconfined,
            onEventsApplied = { events -> notifier.notifyForBackgroundEvents(events) },
        )
        try {
            val catchUp = PushCatchUp(api, notifier, log, syncRepository)

            api.events = listOf(approvalEvent(10, "apr_stale", "tsk_stale", EventKinds.APPROVAL_RESOLVED, "approved"))
            catchUp.handle(
                PushPayload(v = 1, seq = 10, kind = EventKinds.APPROVAL_RESOLVED, taskId = "tsk_stale", approvalId = "apr_stale"),
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            api.events = listOf(approvalRequestedEvent(20, "apr_stale", "tsk_stale"))
            val result = catchUp.handle(
                PushPayload(v = 1, seq = 20, kind = EventKinds.APPROVAL_REQUESTED, taskId = "tsk_stale", approvalId = "apr_stale"),
            )

            assertTrue(result.posted.isEmpty())
            assertNull(
                shadowOf(notificationManager).getNotification(
                    RafiqNotifier.approvalNotificationId("apr_stale"),
                ),
            )
            assertTrue(
                log.lastLines().any { it.contains("notify_skip_resolved") && it.contains("apr_stale") },
            )
        } finally {
            syncRepository.stop()
            database.close()
        }
    }

    @Test
    fun `notifier skips resolved approval from lookup and cancels a notification resolved after posting`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val log = RafiqLog()
        val dbNotifier = RafiqNotifier(
            context = context,
            log = log,
            approvalLookup = { id -> database.approvalDao().getById(id)?.state },
        )
        try {
            database.approvalDao().upsert(
                ApprovalEntity(
                    id = "apr_db_done",
                    taskId = "tsk_db",
                    agent = "claude-code",
                    title = "Edit README.md",
                    kind = ApprovalKind.EDIT,
                    state = ApprovalState.APPROVED,
                    createdAt = "2026-12-19T10:00:00Z",
                    expiresAt = "2026-12-19T10:30:00Z",
                ),
            )
            var posted = dbNotifier.notifyForEvents(listOf(approvalRequestedEvent(30, "apr_db_done", "tsk_db")))
            assertTrue(posted.isEmpty())
            assertNull(
                shadowOf(notificationManager).getNotification(
                    RafiqNotifier.approvalNotificationId("apr_db_done"),
                ),
            )
            assertTrue(log.lastLines().any { it.contains("notify_skip_resolved") && it.contains("apr_db_done") })

            val pending = ApprovalEntity(
                id = "apr_db_cancel",
                taskId = "tsk_db",
                agent = "claude-code",
                title = "Edit README.md",
                kind = ApprovalKind.EDIT,
                state = ApprovalState.PENDING,
                createdAt = "2026-12-19T10:00:00Z",
                expiresAt = "2026-12-19T10:30:00Z",
            )
            database.approvalDao().upsert(pending)
            posted = dbNotifier.notifyForEvents(listOf(approvalRequestedEvent(31, "apr_db_cancel", "tsk_db")))
            val cancelId = RafiqNotifier.approvalNotificationId("apr_db_cancel")
            assertEquals(listOf(cancelId), posted)
            assertNotNull(shadowOf(notificationManager).getNotification(cancelId))

            database.approvalDao().upsert(pending.copy(state = ApprovalState.APPROVED))
            posted = dbNotifier.notifyForEvents(listOf(approvalRequestedEvent(32, "apr_db_cancel", "tsk_db")))
            assertTrue(posted.isEmpty())
            assertNull(shadowOf(notificationManager).getNotification(cancelId))
            assertTrue(
                log.lastLines().count { it.contains("notify_skip_resolved") && it.contains("apr_db_cancel") } >= 1,
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun `an approval behind 5000 events is alerted exactly once`() = runBlocking {
        withRepository { alerts, settings, _, catchUp ->
            api.events = busyLog(5_000) + approvalRequestedEvent(5_001, "apr_late", "tsk_late")
            api.pendingApprovals = listOf(pendingApproval("apr_late", "tsk_late"))
            var shownBeforeReadingTheLog = false
            api.onEventsSince = {
                if (api.eventsSinceCalls.size == 1) {
                    shownBeforeReadingTheLog = notification("apr_late") != null
                }
            }

            val result = catchUp.handle(latePush)

            assertTrue(result.finished)
            assertEquals(5_001L, settings.getLastSeq())
            assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_late")), alerts)
            assertTrue("The log must not delay the alert", shownBeforeReadingTheLog)
        }
    }

    @Test
    fun `an approval behind 5000 events is alerted from the log when it cannot be fetched directly`() = runBlocking {
        withRepository { alerts, settings, _, catchUp ->
            api.events = busyLog(5_000) + approvalRequestedEvent(5_001, "apr_late", "tsk_late")
            api.approvalsError = IOException("down")

            assertTrue(catchUp.handle(latePush).finished)

            assertEquals(5_001L, settings.getLastSeq())
            assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_late")), alerts)
        }
    }

    @Test
    fun `running out of time keeps the missed alert and the retry continues from there`() = runTest {
        withRepository { alerts, settings, countingNotifier, catchUp ->
            api.events = busyLog(5_000) + approvalRequestedEvent(5_001, "apr_late", "tsk_late")
            api.approvalsError = IOException("down")
            api.pageDelayMs = 6_000L // Three pages fit in the 20 seconds.
            countingNotifier.postMissedAlert(EventKinds.TASK_UPDATED)
            alerts.clear()
            suspend fun work(attempt: Int) = PushFetchWorker.run(
                payload = latePush,
                attempt = attempt,
                log = RafiqLog(),
                catchUp = { catchUp.handle(it) },
                onMissed = { countingNotifier.postMissedAlert(it.kind, it.approvalId) },
            )

            assertEquals(ListenableWorker.Result.retry(), work(attempt = 0))
            assertEquals(1_500L, settings.getLastSeq())
            assertNotNull(missedAlert())
            assertTrue(alerts.isEmpty())

            api.pageDelayMs = 0L
            api.eventsSinceCalls.clear()
            assertEquals(ListenableWorker.Result.success(), work(attempt = 1))
            assertEquals(1_500L, api.eventsSinceCalls.first().first)
            assertEquals(5_001L, settings.getLastSeq())
            assertNull(missedAlert())
            assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_late")), alerts)
        }
    }

    @Test
    fun `out of time and out of retries alerts once, with the approval itself when it was fetched`() = runTest {
        withRepository { alerts, _, countingNotifier, catchUp ->
            api.events = busyLog(5_000) + approvalRequestedEvent(5_001, "apr_late", "tsk_late")
            api.pageDelayMs = 21_000L
            suspend fun giveUp() = PushFetchWorker.run(
                payload = latePush,
                attempt = PushFetchWorker.MAX_ATTEMPTS,
                log = RafiqLog(),
                catchUp = { catchUp.handle(it) },
                onMissed = { countingNotifier.postMissedAlert(it.kind, it.approvalId) },
            )

            api.approvalsError = IOException("down")
            assertEquals(ListenableWorker.Result.success(), giveUp())
            assertEquals(listOf(RafiqNotifier.MISSED_ALERT_ID), alerts)

            alerts.clear()
            api.approvalsError = null
            api.pendingApprovals = listOf(pendingApproval("apr_late", "tsk_late"))
            assertEquals(ListenableWorker.Result.success(), giveUp())
            assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_late")), alerts)
        }
    }

    @Test
    fun `reading the log does not bring back an approval decided from its alert`() = runBlocking {
        withRepository { _, _, countingNotifier, catchUp ->
            api.events = busyLog(3) + approvalRequestedEvent(4, "apr_late", "tsk_late")
            api.pendingApprovals = listOf(pendingApproval("apr_late", "tsk_late"))
            api.onEventsSince = {
                countingNotifier.postApprovalDecided(
                    RafiqNotifier.approvalNotificationId("apr_late"), "Edit README.md", Decision.DENY,
                )
            }

            catchUp.handle(latePush.copy(seq = 4))

            assertTrue(notification("apr_late")!!.actions.isNullOrEmpty())
        }
    }

    @Test
    fun `a restored server that also lists the approval alerts once`() = runBlocking {
        withRepository(initialLastSeq = 20L) { alerts, _, _, catchUp ->
            api.events = busyLog(10) + approvalRequestedEvent(11, "apr_late", "tsk_late")
            api.pendingApprovals = listOf(pendingApproval("apr_late", "tsk_late"))

            assertTrue(catchUp.handle(latePush.copy(seq = 11)).finished)

            assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_late")), alerts)
        }
    }

    @Test
    fun `a log that ends before the pushed seq is not retried`() = runBlocking {
        withRepository { alerts, settings, countingNotifier, catchUp ->
            api.events = busyLog(3)
            countingNotifier.postMissedAlert(EventKinds.TASK_UPDATED)
            alerts.clear()

            assertTrue(catchUp.handle(latePush).finished)

            assertEquals(3L, settings.getLastSeq())
            assertNull(missedAlert())
            assertTrue(alerts.isEmpty())
        }
    }

    @Test
    fun `a cut command fetched directly offers Open and Deny but never Approve`() = runBlocking {
        withRepository { _, _, _, catchUp ->
            api.pendingApprovals = listOf(
                pendingApproval("apr_late", "tsk_late")
                    .copy(rawInput = "start\n[Rafiq cut 6200 characters here]\nend"),
            )

            catchUp.handle(latePush)

            assertEquals(listOf("Open", "Deny"), notification("apr_late")!!.actions.map { it.title.toString() })
        }
    }

    private val latePush = PushPayload(
        v = 1, seq = 5_001, kind = EventKinds.APPROVAL_REQUESTED, taskId = "tsk_late", approvalId = "apr_late",
    )

    private fun notification(approvalId: String) =
        shadowOf(notificationManager).getNotification(RafiqNotifier.approvalNotificationId(approvalId))

    private fun missedAlert() = shadowOf(notificationManager).getNotification(RafiqNotifier.MISSED_ALERT_ID)

    /** Runs [block] with a catch-up on a real repository and the ids of every alert it posts. */
    private companion object {
        /** A few minutes after the events in this file: a day later they would be old news. */
        val NOW_MS = java.time.Instant.parse("2026-12-19T10:05:00Z").toEpochMilli()
    }

    private suspend fun withRepository(
        initialLastSeq: Long = 0L,
        block: suspend (MutableList<Int>, InMemorySettings, RafiqNotifier, PushCatchUp) -> Unit,
    ) {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val alerts = mutableListOf<Int>()
        val countingNotifier = RafiqNotifier(
            context = context,
            nowMs = { NOW_MS },
            postNotification = { id, notification ->
                alerts += id
                notificationManager.notify(id, notification)
            },
        )
        countingNotifier.ensureChannels()
        val settings = InMemorySettings(initialLastSeq)
        val syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, RafiqLog()),
            ioDispatcher = Dispatchers.Unconfined,
            onEventsApplied = { events -> countingNotifier.notifyForBackgroundEvents(events) },
        )
        try {
            block(alerts, settings, countingNotifier, PushCatchUp(api, countingNotifier, RafiqLog(), syncRepository))
        } finally {
            syncRepository.stop()
            database.close()
        }
    }

    /** Events 1..[count] of task output, which never alert. */
    private fun busyLog(count: Int): List<Event> = (1L..count).map { seq ->
        Event(
            seq = seq,
            id = "evt_$seq",
            ts = "2026-12-19T10:00:02Z",
            kind = "custom.noop",
            taskId = "tsk_busy",
            data = buildJsonObject { put("n", seq) },
        )
    }

    private fun pendingApproval(id: String, taskId: String) = Approval(
        id = id,
        taskId = taskId,
        agent = "claude-code",
        title = "Edit README.md",
        kind = ApprovalKind.EDIT,
        state = ApprovalState.PENDING,
        createdAt = "2026-12-19T10:00:00Z",
        expiresAt = "2026-12-19T10:30:00Z",
    )

    private fun approvalRequestedEvent(seq: Long, approvalId: String, taskId: String): Event =
        approvalEvent(seq, approvalId, taskId, EventKinds.APPROVAL_REQUESTED, "pending")

    private fun approvalEvent(
        seq: Long,
        approvalId: String,
        taskId: String,
        kind: String,
        state: String,
    ): Event = Event(
        seq = seq,
        id = "evt_$seq",
        ts = "2026-12-19T10:00:00Z",
        kind = kind,
        taskId = taskId,
        data = buildJsonObject {
            putJsonObject("approval") {
                put("id", approvalId)
                put("task_id", taskId)
                put("agent", "claude-code")
                put("title", "Edit README.md")
                put("kind", "edit")
                put("state", state)
                put("created_at", "2026-12-19T10:00:00Z")
                put("expires_at", "2026-12-19T10:30:00Z")
            }
        },
    )

    private fun setProcessForeground(foreground: Boolean) {
        val owner = ProcessLifecycleOwner.get()
        val type = owner.javaClass
        val handlerField = runCatching {
            type.getDeclaredField("handler").apply { isAccessible = true }
        }.getOrNull()
        if (handlerField != null && handlerField.get(owner) == null) {
            val attach = type.declaredMethods.first {
                it.name.startsWith("attach") && it.parameterCount == 1
            }
            attach.invoke(owner, context)
        }
        fun invoke(prefix: String) {
            val method = type.declaredMethods.firstOrNull {
                it.name.startsWith(prefix) && it.parameterCount == 0
            } ?: error("ProcessLifecycleOwner method not found: ${prefix}*")
            method.invoke(owner)
        }
        if (foreground) {
            invoke("activityStarted")
            invoke("activityResumed")
        } else {
            invoke("activityPaused")
            invoke("dispatchPauseIfNeeded")
            invoke("activityStopped")
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun taskUpdatedEvent(seq: Long, taskId: String, state: String): Event = Event(
        seq = seq,
        id = "evt_$seq",
        ts = "2026-12-19T10:00:01Z",
        kind = EventKinds.TASK_UPDATED,
        taskId = taskId,
        data = buildJsonObject {
            putJsonObject("task") {
                put("id", taskId)
                put("title", "Ship B2 pairing")
                put("state", state)
                put("agent", "dsh")
                put("created_at", "2026-12-19T09:00:00Z")
                put("updated_at", "2026-12-19T10:00:01Z")
                put("needs_you_reason", "Waiting for your input")
            }
        },
    )

    private class CatchUpStub(private val delegate: AgentApi) : AgentApi by delegate {
        var events: List<Event> = emptyList()
        var pendingApprovals: List<Approval> = emptyList()
        var approvalsError: Exception? = null
        var pageDelayMs = 0L
        var onEventsSince: () -> Unit = {}
        val eventsSinceCalls = mutableListOf<Pair<Long, Int>>()

        override suspend fun approvals(pendingOnly: Boolean): List<Approval> {
            approvalsError?.let { throw it }
            return pendingApprovals
        }

        override suspend fun eventsSince(seq: Long, limit: Int): List<Event> {
            eventsSinceCalls.add(seq to limit)
            onEventsSince()
            delay(pageDelayMs)
            return events.filter { it.seq > seq }.sortedBy { it.seq }.take(limit)
        }
    }

    private class InMemorySettings(initialLastSeq: Long = 0L) : SettingsRepository {
        private val state = MutableStateFlow(AppSettings(lastSeq = initialLastSeq))
        override val settings: Flow<AppSettings> = state.asStateFlow()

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
}