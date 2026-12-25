package app.rafiq

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.ai.AppToolRegistry
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.AssistantMessageDao
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.schedule.TaskScheduler
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.AiResponse
import app.rafiq.domain.ai.AiRole
import app.rafiq.domain.ai.AiToolCall
import app.rafiq.domain.ai.AiToolDefinition
import app.rafiq.domain.ai.AiToolRisk
import app.rafiq.domain.ai.ChatMode
import app.rafiq.domain.ai.LlmClient
import app.rafiq.ui.screens.AssistantViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant

/**
 * OpenAI and Anthropic refuse a conversation where a tool call has no result, on every retry too.
 * Each test here leaves a call open in one way and then checks what the provider is sent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AssistantStuckTest {

    private lateinit var database: RafiqDatabase
    private lateinit var dao: AssistantMessageDao
    private lateinit var api: FakeAgentApi
    private lateinit var syncRepository: SyncRepository
    private val llm = RecordingLlm()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var clock = 1_000_000L
    private var ids = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.assistantMessageDao()
        val backend = FakeBackendState()
        runBlocking {
            backend.clearAll()
            listOf("t1", "t2").forEach { id ->
                backend.upsertTaskAndEmit(
                    Task(
                        id = id,
                        title = "Task $id",
                        state = TaskState.WORKING,
                        agent = "dsh",
                        createdAt = "2026-12-18T09:00:00Z",
                        updatedAt = "2026-12-18T09:00:00Z",
                    ),
                    EventKinds.TASK_CREATED,
                )
            }
        }
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = FixedSettings,
            agentApi = api,
            eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        syncRepository.stop()
        database.close()
    }

    @Test
    fun `typing while a card waits answers the open call`() {
        llm.replies += asks(cancelTask("c1", "t1"))
        llm.replies += AiResponse(text = "Sure.")
        val vm = viewModel()

        vm.say("Cancel t1")
        waitUntil("the card") { idle(vm) && status("c1") == AssistantToolStatus.AWAITING_CONFIRMATION }
        vm.say("Wait, what is t1?")
        waitUntil("the answer") { idle(vm) && llm.requests.size == 2 }

        assertEquals("The user did not confirm this.", llm.resultOf("c1"))
        assertEveryRequestIsValid()
        assertEquals(AssistantToolStatus.CANCELLED, status("c1"))
        assertEquals(TaskState.WORKING, runBlocking { api.task("t1").state })
    }

    @Test
    fun `with two cards the assistant goes on only when both are decided`() {
        llm.replies += asks(cancelTask("c1", "t1"), cancelTask("c2", "t2"))
        llm.replies += AiResponse(text = "One cancelled, one kept.")
        val vm = viewModel()

        vm.say("Cancel both")
        waitUntil("both cards") { idle(vm) && status("c2") == AssistantToolStatus.AWAITING_CONFIRMATION }
        vm.confirmToolAction(rowId("c1"))
        waitUntil("the first decision") { idle(vm) && status("c1") == AssistantToolStatus.CONFIRMED }

        assertEquals("asked again before the second card was decided", 1, llm.requests.size)
        assertEquals(AssistantToolStatus.AWAITING_CONFIRMATION, status("c2"))

        vm.cancelToolAction(rowId("c2"))
        waitUntil("the answer") { idle(vm) && llm.requests.size == 2 }

        assertTrue(llm.resultOf("c2").contains("cancelled_by_user"))
        assertEveryRequestIsValid()
        assertEquals(TaskState.CANCELLED, runBlocking { api.task("t1").state })
        assertEquals(TaskState.WORKING, runBlocking { api.task("t2").state })
    }

    @Test
    fun `Stop during a confirmed action says that it may already have happened`() {
        llm.replies += asks(cancelTask("c1", "t1"))
        llm.replies += AiResponse(text = "Checking.")
        val started = CompletableDeferred<Unit>()
        val slowApi = object : AgentApi by api {
            override suspend fun cancelTask(taskId: String): Task {
                started.complete(Unit)
                return CompletableDeferred<Task>().await()
            }
        }
        val vm = viewModel(slowApi)

        vm.say("Cancel t1")
        waitUntil("the card") { idle(vm) && status("c1") == AssistantToolStatus.AWAITING_CONFIRMATION }
        vm.confirmToolAction(rowId("c1"))
        waitUntil("the action") { started.isCompleted }
        vm.stopGeneration()
        waitUntil("the row to close") { idle(vm) && status("c1") != AssistantToolStatus.RUNNING }

        vm.say("Did it work?")
        waitUntil("the answer") { idle(vm) && llm.requests.size == 2 }
        assertTrue(llm.resultOf("c1"), llm.resultOf("c1").contains("may already have happened"))
        assertEveryRequestIsValid()
    }

    @Test
    fun `Stop during a read tool leaves nothing open`() {
        // The second call never gets a row of its own, because the first one is still running.
        llm.replies += asks(AiToolCall("r1", "list_tasks", "{}"), cancelTask("c1", "t1"))
        llm.replies += AiResponse(text = "Hello again.")
        val started = CompletableDeferred<Unit>()
        val slowApi = object : AgentApi by api {
            override suspend fun tasks(state: TaskState?): List<Task> {
                started.complete(Unit)
                return CompletableDeferred<List<Task>>().await()
            }
        }
        val vm = viewModel(slowApi)

        vm.say("Show my tasks")
        waitUntil("the tool") { started.isCompleted }
        vm.stopGeneration()
        waitUntil("the row to close") { idle(vm) && status("r1") != AssistantToolStatus.RUNNING }

        vm.say("Hello")
        waitUntil("the answer") { idle(vm) && llm.requests.size == 2 }
        assertEveryRequestIsValid()
    }

    @Test
    fun `a tool that was running when the app was killed is closed at the next start`() {
        seedUser("Cancel t1")
        seedCalls(cancelTask("c1", "t1"))
        seedTool("c1", AssistantToolStatus.RUNNING)
        llm.replies += AiResponse(text = "Let me check.")

        val vm = viewModel()
        waitUntil("the row to close") { status("c1") != AssistantToolStatus.RUNNING }
        vm.say("Are you there?")
        waitUntil("the answer") { idle(vm) && llm.requests.size == 1 }

        assertTrue(llm.resultOf("c1"), llm.resultOf("c1").contains("may already have happened"))
        assertEveryRequestIsValid()
    }

    @Test
    fun `a call that got no row before the app was killed still has a result`() {
        seedUser("Cancel t1")
        seedCalls(cancelTask("c1", "t1"))
        llm.replies += AiResponse(text = "Let me check.")

        val vm = viewModel()
        vm.say("Are you there?")
        waitUntil("the answer") { idle(vm) && llm.requests.size == 1 }
        assertEveryRequestIsValid()
    }

    @Test
    fun `a card that waited through a restart can still be confirmed`() {
        seedUser("Cancel t1")
        seedCalls(cancelTask("c1", "t1"))
        seedTool("c1", AssistantToolStatus.AWAITING_CONFIRMATION)
        llm.replies += AiResponse(text = "Cancelled.")

        val vm = viewModel()
        vm.confirmToolAction(rowId("c1"))
        waitUntil("the answer") { idle(vm) && llm.requests.size == 1 }

        assertEquals(TaskState.CANCELLED, runBlocking { api.task("t1").state })
        assertEveryRequestIsValid()
    }

    @Test
    fun `sixty rows of history are cut at a user message`() {
        repeat(12) { turn ->
            seedUser("Question $turn")
            seedCalls(AiToolCall("a$turn", "list_tasks", "{}"), AiToolCall("b$turn", "list_agents", "{}"))
            seedTool("a$turn", AssistantToolStatus.DONE)
            seedTool("b$turn", AssistantToolStatus.DONE)
            seed(AssistantMessageRole.ASSISTANT, text = "Answer $turn")
        }
        assertEquals(60, runBlocking { dao.getAll().size })
        llm.replies += AiResponse(text = "Done.")

        val vm = viewModel()
        vm.say("And now?")
        waitUntil("the answer") { idle(vm) && llm.requests.size == 1 }

        assertEveryRequestIsValid()
        assertTrue("old rows were not cut", llm.requests.last().size < 61)
        assertEquals("And now?", llm.requests.last().last().content)
    }

    @Test
    fun `clearing the thread during a tool leaves no rows`() {
        llm.replies += asks(AiToolCall("r1", "list_tasks", "{}"))
        val started = CompletableDeferred<Unit>()
        val slowApi = object : AgentApi by api {
            override suspend fun tasks(state: TaskState?): List<Task> {
                started.complete(Unit)
                return CompletableDeferred<List<Task>>().await()
            }
        }
        val vm = viewModel(slowApi)
        vm.say("Show my tasks")
        waitUntil("the tool") { started.isCompleted }
        vm.clearThread()
        waitUntil("an empty thread") { idle(vm) && runBlocking { dao.getAll().isEmpty() } }
    }

    // Helpers

    private fun viewModel(agentApi: AgentApi = api): AssistantViewModel {
        val vm = AssistantViewModel(
            dao = dao,
            providerStore = FixedProvider,
            settingsRepository = FixedSettings,
            llmClient = llm,
            toolRegistry = AppToolRegistry(agentApi, syncRepository, NoScheduler),
            nowProvider = { Instant.ofEpochMilli(clock++) },
            idGenerator = { "id${ids++}" },
        )
        scope.launch { vm.uiState.collect {} }
        waitUntil("the provider") { vm.uiState.value.isProviderConfigured }
        return vm
    }

    private fun AssistantViewModel.say(text: String) {
        onDraftChange(text)
        sendMessage()
    }

    private fun idle(vm: AssistantViewModel) = !vm.uiState.value.isRunning

    private fun row(callId: String) = runBlocking { dao.getToolByCallId(callId) }

    private fun status(callId: String) = row(callId)?.toolStatus

    private fun rowId(callId: String) = row(callId)!!.id

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            if (condition()) return
            Thread.sleep(5)
        }
        throw AssertionError("Timed out waiting for $what")
    }

    private fun seed(
        role: String,
        text: String? = null,
        callId: String? = null,
        args: String? = null,
        status: String? = null,
    ) = runBlocking {
        dao.upsert(
            AssistantMessageEntity(
                id = "seed${ids++}",
                role = role,
                text = text,
                toolCallId = callId,
                toolName = callId?.let { "cancel_task" },
                toolArgsJson = args,
                toolStatus = status,
                toolRisk = callId?.let { AiToolRisk.CONFIRM_ACTION.name },
                createdAtEpochMs = clock++,
            ),
        )
    }

    private fun seedUser(text: String) = seed(AssistantMessageRole.USER, text = text)

    private fun seedCalls(vararg calls: AiToolCall) =
        seed(AssistantMessageRole.ASSISTANT, args = RafiqJson.encodeToString(calls.toList()))

    private fun seedTool(callId: String, status: String) = seed(
        role = AssistantMessageRole.TOOL,
        text = if (status == AssistantToolStatus.DONE) "[]" else null,
        callId = callId,
        args = """{"task_id":"t1"}""",
        status = status,
    )

    private fun cancelTask(callId: String, taskId: String) =
        AiToolCall(callId, "cancel_task", """{"task_id":"$taskId"}""")

    private fun asks(vararg calls: AiToolCall) = AiResponse(text = null, toolCalls = calls.toList())

    /** The rule that both providers enforce: every call is answered at once, and nothing else is. */
    private fun assertEveryRequestIsValid() {
        llm.requests.forEachIndexed { index, messages ->
            assertEquals("request $index must start with the user", AiRole.USER, messages.first().role)
            var open = emptyList<String?>()
            messages.forEach { message ->
                if (message.role == AiRole.TOOL) {
                    assertTrue(
                        "request $index has a result without a call: ${message.toolCallId}",
                        message.toolCallId in open,
                    )
                    open = open - message.toolCallId
                } else {
                    assertTrue("request $index has calls without a result: $open", open.isEmpty())
                    open = message.toolCalls.map { it.id }
                }
            }
            assertTrue("request $index ends with calls without a result: $open", open.isEmpty())
        }
    }

    private class RecordingLlm : LlmClient {
        val replies = ArrayDeque<AiResponse>()
        val requests = mutableListOf<List<AiMessage>>()

        fun resultOf(callId: String): String =
            requests.last().single { it.role == AiRole.TOOL && it.toolCallId == callId }.content.orEmpty()

        override suspend fun complete(
            config: AiProviderConfig,
            systemPrompt: String,
            messages: List<AiMessage>,
            tools: List<AiToolDefinition>,
        ): AiResponse {
            requests += messages
            return replies.removeFirst()
        }

        override suspend fun testConnection(config: AiProviderConfig) = Result.success("OK")
    }

    private object FixedProvider : AiProviderStore {
        private val config = AiProviderConfig(model = "some-model", apiKey = "test-key")
        override val configFlow: Flow<AiProviderConfig?> = flowOf(config)
        override suspend fun load() = config
        override suspend fun save(config: AiProviderConfig) = Unit
        override suspend fun setDefaultChatMode(mode: ChatMode) = Unit
        override suspend fun clear() = Unit
    }

    private object NoScheduler : TaskScheduler {
        override fun observeAll(): Flow<List<ScheduledTaskEntity>> = flowOf(emptyList())
        override suspend fun listAll(): List<ScheduledTaskEntity> = emptyList()
        override suspend fun schedule(title: String, prompt: String, agent: String, repo: String, runAtEpochMs: Long) =
            error("not used")
        override suspend fun cancel(id: String): ScheduledTaskEntity? = null
    }

    private object FixedSettings : SettingsRepository {
        override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings(confirmBeforeApprove = false))
        override suspend fun getLastSeq(): Long = 0L
        override suspend fun setLastSeq(seq: Long) = Unit
        override suspend fun setThemePreset(preset: ThemePreset) = Unit
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = Unit
        override suspend fun setPushMode(mode: PushMode) = Unit
        override suspend fun setUseFakeServer(enabled: Boolean) = Unit
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = Unit
    }
}
