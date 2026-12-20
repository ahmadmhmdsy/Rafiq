package app.rafiq

import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.push.PushCatchUp
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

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
        notificationManager = context.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        notifier = RafiqNotifier(context, RafiqLog())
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

        val posted = catchUp.handle(
            PushPayload(v = 1, seq = 1042, kind = EventKinds.APPROVAL_REQUESTED, taskId = "tsk_1", approvalId = "apr_1"),
        )

        assertEquals(listOf(1041L to PushCatchUp.PUSH_FETCH_LIMIT), api.eventsSinceCalls)
        assertEquals(50, PushCatchUp.PUSH_FETCH_LIMIT)
        assertEquals(listOf(RafiqNotifier.approvalNotificationId("apr_1")), posted)
        assertNotNull(
            shadowOf(notificationManager).getNotification(RafiqNotifier.approvalNotificationId("apr_1")),
        )
    }

    @Test
    fun `handle clamps since to zero when the pushed seq is zero`() = runBlocking {
        val catchUp = PushCatchUp(api, notifier, RafiqLog())

        catchUp.handle(PushPayload(v = 1, seq = 0, kind = EventKinds.BRIEF_POSTED))

        assertEquals(listOf(0L to 50), api.eventsSinceCalls)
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
        assertTrue(catchUp.handle(PushPayload(v = 1, seq = 7, kind = EventKinds.TASK_UPDATED)).isEmpty())
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun `handle with sync repository resumes from persisted seq, pages to the push seq and skips when caught up`() = runBlocking {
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

            val posted = catchUp.handle(
                PushPayload(v = 1, seq = 120, kind = EventKinds.TASK_UPDATED, taskId = "tsk_120"),
            )

            assertEquals(
                listOf(10L to 50, 60L to 50, 110L to 50),
                api.eventsSinceCalls,
            )
            assertEquals(listOf(RafiqNotifier.eventNotificationId(120L)), posted)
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
            assertTrue(second.isEmpty())
            assertEquals(3, api.eventsSinceCalls.size)
        } finally {
            syncRepository.stop()
            database.close()
        }
    }

    private fun approvalRequestedEvent(seq: Long, approvalId: String, taskId: String): Event = Event(
        seq = seq,
        id = "evt_$seq",
        ts = "2026-12-19T10:00:00Z",
        kind = EventKinds.APPROVAL_REQUESTED,
        taskId = taskId,
        data = buildJsonObject {
            putJsonObject("approval") {
                put("id", approvalId)
                put("task_id", taskId)
                put("agent", "claude-code")
                put("title", "Edit README.md")
                put("kind", "edit")
                put("state", "pending")
                put("created_at", "2026-12-19T10:00:00Z")
                put("expires_at", "2026-12-19T10:30:00Z")
            }
        },
    )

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
        val eventsSinceCalls = mutableListOf<Pair<Long, Int>>()

        override suspend fun eventsSince(seq: Long, limit: Int): List<Event> {
            eventsSinceCalls.add(seq to limit)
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
