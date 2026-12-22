package app.rafiq

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.TaskEventsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncRepositoryTest {

    private lateinit var database: RafiqDatabase
    private lateinit var settings: FakeSettingsRepository
    private lateinit var backend: FakeBackendState
    private lateinit var agentApi: FakeAgentApi
    private lateinit var eventStream: FakeEventStream
    private lateinit var syncRepository: SyncRepository
    private lateinit var tasksRepository: TasksRepository
    private lateinit var approvalsRepository: ApprovalsRepository
    private lateinit var chatRepository: ChatRepository
    private lateinit var taskEventsRepository: TaskEventsRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = FakeSettingsRepository()
        backend = FakeBackendState()
        agentApi = FakeAgentApi(backend, Dispatchers.Unconfined)
        eventStream = FakeEventStream(backend, Dispatchers.Unconfined)
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = agentApi,
            eventStream = eventStream,
            ioDispatcher = Dispatchers.Unconfined,
        )
        tasksRepository = TasksRepository(database.taskDao())
        approvalsRepository = ApprovalsRepository(database.approvalDao())
        chatRepository = ChatRepository(database.chatMessageDao(), syncRepository)
        taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        syncRepository.stop()
        database.close()
    }

    @Test
    fun `apply skips duplicates and out-of-order old events`() = runTest {
        val task1 = sampleTask("t1", "Task One", TaskState.WORKING, "2026-12-17T10:00:00Z")
        val task2 = sampleTask("t2", "Task Two", TaskState.WORKING, "2026-12-17T10:01:00Z")

        val evt2 = Event(
            seq = 2L,
            id = "e2",
            ts = "2026-12-17T10:01:00Z",
            kind = EventKinds.TASK_CREATED,
            taskId = "t2",
            data = RafiqJson.encodeToJsonElement(task2).jsonObject,
        )
        val evt1 = Event(
            seq = 1L,
            id = "e1",
            ts = "2026-12-17T10:00:00Z",
            kind = EventKinds.TASK_CREATED,
            taskId = "t1",
            data = RafiqJson.encodeToJsonElement(task1).jsonObject,
        )
        val dupEvt2 = evt2.copy(id = "e2_dup")

        // Out-of-order + duplicate inside first batch
        syncRepository.apply(listOf(evt2, evt1, dupEvt2))
        assertEquals(2L, settings.getLastSeq())
        assertEquals(2, database.eventDao().count())

        // Old seq <= lastSeq and unknown older event must be skipped
        val staleTask1 = task1.copy(state = TaskState.FAILED, updatedAt = "2026-12-17T10:05:00Z")
        val staleEvt = Event(
            seq = 2L,
            id = "e2_stale",
            ts = "2026-12-17T10:05:00Z",
            kind = EventKinds.TASK_UPDATED,
            taskId = "t1",
            data = RafiqJson.encodeToJsonElement(staleTask1).jsonObject,
        )
        val olderEvt = Event(
            seq = 1L,
            id = "e1_old",
            ts = "2026-12-17T10:05:00Z",
            kind = EventKinds.TASK_UPDATED,
            taskId = "t1",
            data = RafiqJson.encodeToJsonElement(staleTask1).jsonObject,
        )
        syncRepository.apply(listOf(staleEvt, olderEvt))

        assertEquals(2L, settings.getLastSeq())
        assertEquals(2, database.eventDao().count())
        val storedT1 = tasksRepository.observeTask("t1").first()!!
        assertEquals(TaskState.WORKING, storedT1.state)
    }

    @Test
    fun `brief_posted follows the contract message payload and becomes a brief chat message`() = runTest {
        val brief = ChatMessage(
            id = "msg_brief_1",
            role = "assistant",
            text = "Good morning. Nothing changed in the last 24 hours.",
            createdAt = "2026-12-19T05:00:00Z",
        )
        val event = Event(
            seq = 1L,
            id = "evt_brief",
            ts = "2026-12-19T05:00:00Z",
            kind = EventKinds.BRIEF_POSTED,
            taskId = null,
            data = buildJsonObject { put("message", RafiqJson.encodeToJsonElement(brief)) },
        )

        syncRepository.apply(listOf(event))

        val stored = chatRepository.observeMessages().first().single().message
        assertEquals("msg_brief_1", stored.id)
        assertEquals(ChatRepository.ROLE_BRIEF, stored.role)
        assertEquals("Good morning. Nothing changed in the last 24 hours.", stored.text)
        assertEquals("2026-12-19T05:00:00Z", stored.createdAt)
    }

    @Test
    fun `task_updated after task_created keeps the newer updated_at`() = runTest {
        val created = sampleTask("t1", "Initial", TaskState.WORKING, "2026-12-17T10:00:00Z")
        val updatedNewer = created.copy(
            state = TaskState.DONE,
            updatedAt = "2026-12-17T10:10:00Z",
            summary = "Completed",
        )
        val updatedOlder = created.copy(
            state = TaskState.FAILED,
            updatedAt = "2026-12-17T09:55:00Z",
        )

        syncRepository.apply(
            listOf(
                Event(
                    seq = 1L,
                    id = "e1",
                    ts = "2026-12-17T10:00:00Z",
                    kind = EventKinds.TASK_CREATED,
                    taskId = "t1",
                    data = RafiqJson.encodeToJsonElement(created).jsonObject,
                ),
                Event(
                    seq = 2L,
                    id = "e2",
                    ts = "2026-12-17T10:10:00Z",
                    kind = EventKinds.TASK_UPDATED,
                    taskId = "t1",
                    data = RafiqJson.encodeToJsonElement(updatedNewer).jsonObject,
                ),
                Event(
                    seq = 3L,
                    id = "e3",
                    ts = "2026-12-17T10:11:00Z",
                    kind = EventKinds.TASK_UPDATED,
                    taskId = "t1",
                    data = RafiqJson.encodeToJsonElement(updatedOlder).jsonObject,
                ),
            ),
        )

        val stored = tasksRepository.observeTask("t1").first()!!
        assertEquals("2026-12-17T10:10:00Z", stored.updatedAt)
        assertEquals(TaskState.DONE, stored.state)
        assertEquals("Completed", stored.summary)
    }

    @Test
    fun `approval_resolved changes state from pending to resolved history`() = runTest {
        val pending = Approval(
            id = "a1",
            taskId = "t1",
            agent = "dsh",
            title = "Delete temp build files",
            kind = ApprovalKind.DELETE,
            locations = listOf(Location("build/tmp", 1)),
            state = ApprovalState.PENDING,
            createdAt = "2026-12-17T10:00:00Z",
            expiresAt = "2026-12-17T10:30:00Z",
        )
        syncRepository.apply(
            listOf(
                Event(
                    seq = 1L,
                    id = "e1",
                    ts = "2026-12-17T10:00:00Z",
                    kind = EventKinds.APPROVAL_REQUESTED,
                    taskId = "t1",
                    data = RafiqJson.encodeToJsonElement(pending).jsonObject,
                ),
            ),
        )
        assertEquals(1, approvalsRepository.observePending().first().size)
        assertEquals(0, approvalsRepository.observeHistory().first().size)

        val approved = pending.copy(
            state = ApprovalState.APPROVED,
            decidedAt = "2026-12-17T10:01:00Z",
            decidedBy = "android_client",
        )
        syncRepository.apply(
            listOf(
                Event(
                    seq = 2L,
                    id = "e2",
                    ts = "2026-12-17T10:01:00Z",
                    kind = EventKinds.APPROVAL_RESOLVED,
                    taskId = "t1",
                    data = RafiqJson.encodeToJsonElement(approved).jsonObject,
                ),
            ),
        )

        assertEquals(0, approvalsRepository.observePending().first().size)
        val history = approvalsRepository.observeHistory().first()
        assertEquals(1, history.size)
        assertEquals(ApprovalState.APPROVED, history.first().state)
        assertEquals("build/tmp", history.first().locations.first().path)
    }

    @Test
    fun `chat_message clears its pending copy and the delta buffer`() = runTest {
        // Pending user message waiting for server ack
        val pendingUser = ChatMessage(
            id = "client_tmp_1",
            role = "user",
            text = "How is task 1?",
            createdAt = "2026-12-17T10:00:00Z",
        )
        syncRepository.addPendingChatMessage(pendingUser)
        assertTrue(chatRepository.observeMessages().first().single().pending)

        // Server acknowledges user message with new server id + client_msg_id
        val ackEvent = Event(
            seq = 1L,
            id = "e1",
            ts = "2026-12-17T10:00:01Z",
            kind = EventKinds.CHAT_MESSAGE,
            data = buildJsonObject {
                put("id", "srv_msg_1")
                put("client_msg_id", "client_tmp_1")
                put("role", "user")
                put("text", "How is task 1?")
                put("created_at", "2026-12-17T10:00:01Z")
            },
        )
        syncRepository.apply(listOf(ackEvent))

        val afterAck = chatRepository.observeMessages().first()
        assertEquals(1, afterAck.size)
        assertEquals("srv_msg_1", afterAck.single().message.id)
        assertFalse(afterAck.single().pending)

        // Assistant streams deltas then emits final chat.message
        syncRepository.apply(
            listOf(
                Event(
                    seq = 2L,
                    id = "e2",
                    ts = "2026-12-17T10:00:02Z",
                    kind = EventKinds.CHAT_DELTA,
                    data = buildJsonObject {
                        put("message_id", "srv_msg_2")
                        put("delta", "Task 1 is ")
                    },
                ),
                Event(
                    seq = 3L,
                    id = "e3",
                    ts = "2026-12-17T10:00:03Z",
                    kind = EventKinds.CHAT_DELTA,
                    data = buildJsonObject {
                        put("message_id", "srv_msg_2")
                        put("delta", "compiling.")
                    },
                ),
            ),
        )
        assertEquals("Task 1 is compiling.", chatRepository.streamingDeltas.value["srv_msg_2"])

        val finalAssistant = ChatMessage(
            id = "srv_msg_2",
            role = "assistant",
            text = "Task 1 is compiling.",
            createdAt = "2026-12-17T10:00:04Z",
        )
        syncRepository.apply(
            listOf(
                Event(
                    seq = 4L,
                    id = "e4",
                    ts = "2026-12-17T10:00:04Z",
                    kind = EventKinds.CHAT_MESSAGE,
                    data = RafiqJson.encodeToJsonElement(finalAssistant).jsonObject,
                ),
            ),
        )

        assertFalse(chatRepository.streamingDeltas.value.containsKey("srv_msg_2"))
        val timeline = chatRepository.observeMessages().first()
        assertEquals(2, timeline.size)
        assertEquals("srv_msg_2", timeline[1].message.id)
        assertFalse(timeline[1].pending)
    }

    @Test
    fun `trimming keeps only the newest 2000 events`() = runTest {
        val batch1 = (1L..1500L).map { seq ->
            Event(
                seq = seq,
                id = "evt_$seq",
                ts = "2026-12-17T10:00:00Z",
                kind = "custom.unknown",
                taskId = "t1",
                data = buildJsonObject { put("n", seq) },
            )
        }
        val batch2 = (1501L..2050L).map { seq ->
            Event(
                seq = seq,
                id = "evt_$seq",
                ts = "2026-12-17T10:01:00Z",
                kind = "custom.unknown",
                taskId = "t1",
                data = buildJsonObject { put("n", seq) },
            )
        }

        syncRepository.apply(batch1)
        syncRepository.apply(batch2)

        assertEquals(2000, database.eventDao().count())
        val storedEvents = taskEventsRepository.observeEvents("t1").first()
        assertEquals(2000, storedEvents.size)
        assertEquals(51L, storedEvents.first().seq)
        assertEquals(2050L, storedEvents.last().seq)
    }

    @Test
    fun `refresh syncs backlog and collects live stream updates`() = runTest {
        syncRepository.refresh()

        assertEquals(3, tasksRepository.observeTasks().first().size)
        assertEquals(1, approvalsRepository.observePending().first().size)

        val pending = approvalsRepository.observePending().first().first()
        agentApi.decide(pending.id, Decision.APPROVE, "dec_refresh_1")

        // The live stream collector applies each event asynchronously through Room's
        // transaction executor, so wait for the resulting rows instead of racing them.
        val (stillPending, task) = withContext(Dispatchers.Default) {
            withTimeout(5_000L) {
                val afterDecision = approvalsRepository.observePending().first { it.isEmpty() }
                val updatedTask = tasksRepository.observeTask(pending.taskId)
                    .first { it?.state == TaskState.WORKING }!!
                afterDecision to updatedTask
            }
        }
        assertEquals(0, stillPending.size)
        assertEquals(TaskState.WORKING, task.state)
    }

    @Test
    fun `chat history reload preserves the local brief role`() = runTest {
        val brief = ChatMessage(
            id = "msg_brief_role",
            role = "assistant",
            text = "Good morning.",
            createdAt = "2026-12-19T05:00:00Z",
        )
        syncRepository.apply(
            listOf(
                Event(
                    seq = 1L,
                    id = "evt_brief_role",
                    ts = "2026-12-19T05:00:00Z",
                    kind = EventKinds.BRIEF_POSTED,
                    taskId = null,
                    data = buildJsonObject { put("message", RafiqJson.encodeToJsonElement(brief)) },
                ),
            ),
        )
        assertEquals(ChatRepository.ROLE_BRIEF, chatRepository.observeMessages().first().single().message.role)

        // The server stores the brief as an ordinary assistant chat message; a history reload
        // must not turn the brief card into a normal assistant bubble.
        syncRepository.upsertChatMessages(
            listOf(
                brief.copy(role = "assistant"),
                ChatMessage(
                    id = "msg_normal",
                    role = "assistant",
                    text = "Hello",
                    createdAt = "2026-12-19T05:01:00Z",
                ),
            ),
        )

        val stored = chatRepository.observeMessages().first().associateBy { it.message.id }
        assertEquals(ChatRepository.ROLE_BRIEF, stored.getValue("msg_brief_role").message.role)
        assertEquals("assistant", stored.getValue("msg_normal").message.role)
    }

    @Test
    fun `server notice is exposed until dismissed`() = runTest {
        syncRepository.apply(
            listOf(
                Event(
                    seq = 10L,
                    id = "evt_notice",
                    ts = "2026-12-19T06:00:00Z",
                    kind = EventKinds.SERVER_NOTICE,
                    taskId = null,
                    data = buildJsonObject {
                        put("level", "warn")
                        put("text", "Push for Pixel 9 stopped working.")
                    },
                ),
            ),
        )

        val notice = syncRepository.serverNotices.value.single()
        assertEquals(10L, notice.seq)
        assertEquals("warn", notice.level)
        assertEquals("Push for Pixel 9 stopped working.", notice.text)

        syncRepository.dismissServerNotice(10L)
        assertTrue(syncRepository.serverNotices.value.isEmpty())

        syncRepository.apply(
            listOf(
                Event(
                    seq = 11L,
                    id = "evt_notice_2",
                    ts = "2026-12-19T06:05:00Z",
                    kind = EventKinds.SERVER_NOTICE,
                    taskId = null,
                    data = buildJsonObject { put("text", "Second notice") },
                ),
            ),
        )
        assertEquals(1, syncRepository.serverNotices.value.size)
        syncRepository.clearCacheForReset()
        assertTrue(syncRepository.serverNotices.value.isEmpty())
    }

    @Test
    fun `refresh failure still restarts live collection and rethrows for the caller`() = runTest {
        val failingApi = object : AgentApi by agentApi {
            override suspend fun eventsSince(seq: Long, limit: Int): List<Event> =
                throw IOException("offline")
        }
        val recovering = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = failingApi,
            eventStream = eventStream,
            ioDispatcher = Dispatchers.Unconfined,
        )
        try {
            val failure = runCatching { recovering.refresh() }.exceptionOrNull()
            assertTrue("refresh must surface the failure", failure is IOException)

            val live = sampleTask("live_task", "Live", TaskState.WORKING, "2026-12-17T10:00:00Z")
            backend.emitEvent(
                kind = EventKinds.TASK_CREATED,
                taskId = "live_task",
                data = RafiqJson.encodeToJsonElement(live).jsonObject,
            )

            // The stream collector applies asynchronously through Room's transaction executor.
            val stored = withContext(Dispatchers.Default) {
                withTimeout(5_000L) {
                    tasksRepository.observeTask("live_task").filterNotNull().first()
                }
            }
            assertEquals("Live", stored.title)
        } finally {
            recovering.stop()
        }
    }

    @Test
    fun `foreground sync survives failure and still collects live updates`() = runTest {
        val failingApi = object : AgentApi by agentApi {
            override suspend fun eventsSince(seq: Long, limit: Int): List<Event> =
                throw IOException("offline")
        }
        val recovering = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = failingApi,
            eventStream = eventStream,
            ioDispatcher = Dispatchers.Unconfined,
        )
        try {
            // Foreground failures are swallowed so the screen keeps working; the stream restarts.
            recovering.refreshOrStartStream()

            val live = sampleTask("live_fg_task", "Live foreground", TaskState.WORKING, "2026-12-17T10:00:00Z")
            backend.emitEvent(
                kind = EventKinds.TASK_CREATED,
                taskId = "live_fg_task",
                data = RafiqJson.encodeToJsonElement(live).jsonObject,
            )

            val stored = withContext(Dispatchers.Default) {
                withTimeout(5_000L) {
                    tasksRepository.observeTask("live_fg_task").filterNotNull().first()
                }
            }
            assertEquals("Live foreground", stored.title)
        } finally {
            recovering.stop()
        }
    }

    private fun sampleTask(
        id: String,
        title: String,
        state: TaskState,
        updatedAt: String,
    ) = Task(
        id = id,
        title = title,
        state = state,
        agent = "claude-code",
        repo = "~/projects/rafiq",
        branch = "main",
        createdAt = "2026-12-17T10:00:00Z",
        updatedAt = updatedAt,
    )

    private class FakeSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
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
