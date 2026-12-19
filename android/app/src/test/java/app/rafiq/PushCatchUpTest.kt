package app.rafiq

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.push.PushCatchUp
import app.rafiq.data.push.RafiqNotifier
import kotlinx.coroutines.Dispatchers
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
            return events
        }
    }
}
