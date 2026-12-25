package app.rafiq

import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeAgentApiAndEventStreamTest {

    @Test
    fun `initial sample data has three tasks and one pending approval`() = runTest {
        val state = FakeBackendState()
        val api = FakeAgentApi(state)

        val tasks = api.tasks()
        assertEquals(3, tasks.size)
        assertEquals(1, tasks.count { it.state == TaskState.WORKING })
        assertEquals(1, tasks.count { it.state == TaskState.NEEDS_YOU })
        assertEquals(1, tasks.count { it.state == TaskState.DONE })

        val approvals = api.approvals(pendingOnly = true)
        assertEquals(1, approvals.size)
        assertEquals(ApprovalState.PENDING, approvals.first().state)
    }

    @Test
    fun `approving pending approval emits approval_resolved and moves task back to working`() = runTest {
        val state = FakeBackendState()
        val api = FakeAgentApi(state)
        val stream = FakeEventStream(state)

        val collected = mutableListOf<Event>()
        // Subscribe before the stream starts: an event sent with nobody listening is lost.
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            stream.events.take(2).toList(collected)
        }
        stream.start(sinceSeq = 5L)
        // Wait briefly for stream to enter CONNECTED
        while (stream.state.value != ConnState.CONNECTED) {
            kotlinx.coroutines.yield()
        }

        val pending = api.approvals(pendingOnly = true).first()
        val resolved = api.decide(
            approvalId = pending.id,
            decision = Decision.APPROVE,
            clientDecisionId = "dec_001",
        )
        assertEquals(ApprovalState.APPROVED, resolved.state)

        val updatedTask = api.task(pending.taskId)
        assertEquals(TaskState.WORKING, updatedTask.state)

        collectJob.join()
        assertEquals(EventKinds.APPROVAL_RESOLVED, collected[0].kind)
        assertEquals(EventKinds.TASK_UPDATED, collected[1].kind)
        stream.stop()
    }

    @Test
    fun `chat streams chat_delta events then one chat_message`() = runTest {
        val state = FakeBackendState()
        val api = FakeAgentApi(state)
        val stream = FakeEventStream(state)

        val chatEvents = mutableListOf<Event>()
        // Subscribe before the stream starts: an event sent with nobody listening is lost.
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            stream.events.collect { evt ->
                if (evt.kind == EventKinds.CHAT_DELTA || evt.kind == EventKinds.CHAT_MESSAGE) {
                    chatEvents.add(evt)
                }
            }
        }
        stream.start(sinceSeq = 5L)
        while (stream.state.value != ConnState.CONNECTED) {
            kotlinx.coroutines.yield()
        }

        api.chat("Status update please", "client_msg_1")

        while (chatEvents.none { it.kind == EventKinds.CHAT_MESSAGE }) {
            kotlinx.coroutines.delay(25L)
        }
        collectJob.cancel()
        stream.stop()

        assertTrue(chatEvents.any { it.kind == EventKinds.CHAT_DELTA })
        assertEquals(EventKinds.CHAT_MESSAGE, chatEvents.last().kind)
        assertEquals(1, chatEvents.count { it.kind == EventKinds.CHAT_MESSAGE })
    }
}
