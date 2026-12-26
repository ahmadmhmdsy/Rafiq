package app.rafiq

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.ai.AnthropicLlmClient
import app.rafiq.data.ai.AppToolRegistry
import app.rafiq.data.ai.OpenAiCompatLlmClient
import app.rafiq.data.ai.RoutingLlmClient
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.local.ScheduledTaskStatus
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.data.schedule.TaskScheduler
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderPreset
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.AiResponse
import app.rafiq.domain.ai.AiRole
import app.rafiq.domain.ai.AiToolCall
import app.rafiq.domain.ai.AiToolDefinition
import app.rafiq.domain.ai.AiToolRisk
import app.rafiq.domain.ai.ChatMode
import app.rafiq.domain.ai.LlmClient
import app.rafiq.domain.ai.LlmProviderKind
import app.rafiq.ui.screens.AiProviderSettingsScreen
import app.rafiq.ui.screens.AiProviderSettingsViewModel
import app.rafiq.ui.screens.AssistantViewModel
import app.rafiq.ui.screens.ChatScreen
import app.rafiq.ui.screens.ChatViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ByokAssistantTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var syncRepository: SyncRepository
    private lateinit var settings: InMemorySettings
    private lateinit var scheduler: FakeTaskScheduler
    private lateinit var providerStore: InMemoryAiProviderStore
    private lateinit var toolRegistry: AppToolRegistry
    private var server: MockWebServer? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        settings = InMemorySettings()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
        val stream = FakeEventStream(backend, Dispatchers.Unconfined)
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = stream,
            ioDispatcher = Dispatchers.Unconfined,
        )
        scheduler = FakeTaskScheduler()
        providerStore = InMemoryAiProviderStore()
        toolRegistry = AppToolRegistry(
            agentApi = api,
            syncRepository = syncRepository,
            taskScheduler = scheduler,
            idGenerator = { "dec_1" },
        )
    }

    @After
    fun tearDown() {
        server?.shutdown()
        server = null
        syncRepository.stop()
        database.close()
    }

    @Test
    fun `OpenAiCompatLlmClient sends bearer auth tools parses tool_calls and maps errors`() = runBlocking {
        val mockServer = MockWebServer().also {
            it.start()
            server = it
        }
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "finish_reason": "tool_calls",
                          "message": {
                            "role": "assistant",
                            "content": null,
                            "tool_calls": [
                              {
                                "id": "call_abc",
                                "type": "function",
                                "function": {
                                  "name": "list_tasks",
                                  "arguments": "{\"state\":\"needs_you\"}"
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"message":"Invalid API key"}}"""),
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("""{"error":{"message":"Forbidden model"}}"""),
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"error":{"message":"Too many requests"}}"""),
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"OK"}}]}"""),
        )

        val client = OpenAiCompatLlmClient(isDebug = true, ioDispatcher = Dispatchers.Unconfined)
        val config = AiProviderConfig(
            providerKind = LlmProviderKind.OPENAI_COMPAT,
            presetId = AiProviderPreset.OPENCODE_GO.id,
            baseUrl = "http://127.0.0.1:${mockServer.port}/v1",
            model = "kimi-k3",
            apiKey = "sk-test-123",
        )
        val res = client.complete(
            config = config,
            systemPrompt = "You are RafiqSham",
            messages = listOf(AiMessage(role = AiRole.USER, content = "Show tasks")),
            tools = listOf(toolRegistry.definitions.first { it.name == "list_tasks" }),
        )

        val recorded = mockServer.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer sk-test-123", recorded.getHeader("Authorization"))
        val reqJson = RafiqJson.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("kimi-k3", reqJson["model"]?.jsonPrimitive?.content)
        assertEquals(1, reqJson["tools"]?.jsonArray?.size)

        assertEquals("tool_calls", res.stopReason)
        assertEquals(1, res.toolCalls.size)
        assertEquals("call_abc", res.toolCalls[0].id)
        assertEquals("list_tasks", res.toolCalls[0].name)

        // Error mappings
        assertAiErrorCode(401, "unauthorized") { client.complete(config, "", listOf(AiMessage(AiRole.USER, "hi"))) }
        assertAiErrorCode(403, "forbidden") { client.complete(config, "", listOf(AiMessage(AiRole.USER, "hi"))) }
        assertAiErrorCode(429, "rate_limited") { client.complete(config, "", listOf(AiMessage(AiRole.USER, "hi"))) }

        val testResult = client.testConnection(config)
        assertTrue(testResult.isSuccess)
        assertEquals("OK", testResult.getOrNull())
    }

    @Test
    fun `AnthropicLlmClient sends headers input_schema groups tool results and parses tool_use`() = runBlocking {
        val mockServer = MockWebServer().also {
            it.start()
            server = it
        }
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "stop_reason": "tool_use",
                      "content": [
                        {"type": "text", "text": "Checking tasks."},
                        {"type": "tool_use", "id": "toolu_1", "name": "cancel_task", "input": {"task_id": "t_1"}}
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val client = AnthropicLlmClient(isDebug = true, ioDispatcher = Dispatchers.Unconfined)
        val config = AiProviderConfig(
            providerKind = LlmProviderKind.ANTHROPIC,
            presetId = AiProviderPreset.ANTHROPIC.id,
            baseUrl = "http://127.0.0.1:${mockServer.port}",
            model = "claude-sonnet-4-20250514",
            apiKey = "sk-ant-999",
        )
        val messages = listOf(
            AiMessage(role = AiRole.USER, content = "Status?"),
            AiMessage(
                role = AiRole.ASSISTANT,
                content = null,
                toolCalls = listOf(
                    AiToolCall("toolu_a", "list_tasks", "{}"),
                    AiToolCall("toolu_b", "list_agents", "{}"),
                ),
            ),
            AiMessage(role = AiRole.TOOL, content = "[]", toolCallId = "toolu_a", toolName = "list_tasks"),
            AiMessage(role = AiRole.TOOL, content = "[]", toolCallId = "toolu_b", toolName = "list_agents"),
        )
        val res = client.complete(
            config = config,
            systemPrompt = "System prompt",
            messages = messages,
            tools = listOf(toolRegistry.definitions.first { it.name == "list_tasks" }),
        )

        val recorded = mockServer.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/messages", recorded.path)
        assertEquals("sk-ant-999", recorded.getHeader("x-api-key"))
        assertEquals(AnthropicLlmClient.ANTHROPIC_VERSION, recorded.getHeader("anthropic-version"))

        val reqJson = RafiqJson.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val sentTools = reqJson["tools"]!!.jsonArray
        assertNotNull(sentTools[0].jsonObject["input_schema"])
        val sentMessages = reqJson["messages"]!!.jsonArray
        // user + assistant + single grouped user turn containing 2 tool_result blocks
        assertEquals(3, sentMessages.size)
        val groupedTurn = sentMessages[2].jsonObject
        assertEquals("user", groupedTurn["role"]?.jsonPrimitive?.content)
        val blocks = groupedTurn["content"]!!.jsonArray
        assertEquals(2, blocks.size)
        assertEquals("tool_result", blocks[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("toolu_a", blocks[0].jsonObject["tool_use_id"]?.jsonPrimitive?.content)
        assertEquals("toolu_b", blocks[1].jsonObject["tool_use_id"]?.jsonPrimitive?.content)

        assertEquals("Checking tasks.", res.text)
        assertEquals(1, res.toolCalls.size)
        assertEquals("toolu_1", res.toolCalls[0].id)
        assertEquals("cancel_task", res.toolCalls[0].name)
        assertTrue(res.toolCalls[0].argumentsJson.contains("t_1"))
    }

    @Test
    fun `RoutingLlmClient enforces HTTPS in release allows local HTTP in debug and rejects blank model`() = runBlocking {
        val stubClient = StubLlmClient()
        val releaseRouter = RoutingLlmClient(stubClient, stubClient, isDebug = false)
        val debugRouter = RoutingLlmClient(stubClient, stubClient, isDebug = true)

        val ollamaConfig = AiProviderConfig(
            providerKind = LlmProviderKind.OPENAI_COMPAT,
            presetId = AiProviderPreset.OLLAMA.id,
            baseUrl = "http://10.0.2.2:11434/v1",
            model = "llama3.2",
        )

        try {
            releaseRouter.complete(ollamaConfig, "", emptyList())
            fail("Expected cleartext_blocked in release")
        } catch (e: AiException) {
            assertEquals("cleartext_blocked", e.code)
        }

        val debugRes = debugRouter.complete(ollamaConfig, "", emptyList())
        assertEquals("stub ok", debugRes.text)

        try {
            debugRouter.complete(ollamaConfig.copy(model = "   "), "", emptyList())
            fail("Expected invalid_model for blank model")
        } catch (e: AiException) {
            assertEquals("invalid_model", e.code)
        }
    }

    @Test
    fun `AppToolRegistry classifies risks validates paths and schedules tasks`() = runBlocking {
        assertEquals(AiToolRisk.READ_ONLY, toolRegistry.riskOf("list_tasks"))
        assertEquals(AiToolRisk.CONFIRM_ACTION, toolRegistry.riskOf("cancel_task"))
        assertEquals(AiToolRisk.CONFIRM_ACTION, toolRegistry.riskOf("schedule_task"))
        assertEquals(AiToolRisk.CONFIRM_APPROVAL, toolRegistry.riskOf("decide_approval"))

        backend.clearAll()
        backend.upsertTaskAndEmit(
            Task(
                id = "t1",
                title = "Fix login",
                state = TaskState.WORKING,
                agent = "dsh",
                createdAt = "2026-12-18T09:00:00Z",
                updatedAt = "2026-12-18T09:00:00Z",
            ),
            EventKinds.TASK_CREATED,
        )

        val tasksJson = toolRegistry.execute(AiToolCall("c1", "list_tasks", "{}"))
        assertTrue(tasksJson.contains("Fix login"))

        val agentsJson = toolRegistry.execute(AiToolCall("c2", "list_agents", "{}"))
        assertTrue(agentsJson.contains("dsh"))

        try {
            toolRegistry.execute(AiToolCall("c3", "read_task_file", """{"task_id":"t1","path":"../secret.txt"}"""))
            fail("Expected path traversal rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Invalid"))
        }

        val schedOut = toolRegistry.execute(
            AiToolCall(
                "c4",
                "schedule_task",
                """{"title":"Morning audit","prompt":"Check tests","agent":"dsh","repo":"~/app","run_at_iso":"2026-12-20T09:00:00Z"}""",
            ),
        )
        assertTrue(schedOut.contains("this_phone"))
        assertEquals(1, scheduler.items.size)
        val createdId = scheduler.items.first().id

        val cancelOut = toolRegistry.execute(
            AiToolCall("c5", "cancel_scheduled_task", """{"schedule_id":"$createdId"}"""),
        )
        assertTrue(cancelOut.contains(ScheduledTaskStatus.CANCELLED))
        assertEquals(ScheduledTaskStatus.CANCELLED, scheduler.items.first().status)
    }

    @Test
    fun `AssistantViewModel auto-runs read tools pauses on mutations and confirms or cancels`() = runBlocking {
        backend.clearAll()
        backend.upsertTaskAndEmit(
            Task(
                id = "t_run",
                title = "Run suite",
                state = TaskState.WORKING,
                agent = "dsh",
                createdAt = "2026-12-18T09:00:00Z",
                updatedAt = "2026-12-18T09:00:00Z",
            ),
            EventKinds.TASK_CREATED,
        )
        val config = AiProviderConfig(
            providerKind = LlmProviderKind.OPENAI_COMPAT,
            presetId = AiProviderPreset.OPENAI.id,
            baseUrl = "https://api.openai.com/v1",
            model = "gpt-4o-mini",
            apiKey = "sk-key",
        )
        providerStore.save(config)

        val queuedResponses = ArrayDeque(
            listOf(
                AiResponse(text = null, toolCalls = listOf(AiToolCall("r1", "list_tasks", "{}"))),
                AiResponse(text = null, toolCalls = listOf(AiToolCall("m1", "cancel_task", """{"task_id":"t_run"}"""))),
                AiResponse(text = "Cancelled t_run."),
            ),
        )
        val fakeLlm = object : LlmClient {
            override suspend fun complete(
                config: AiProviderConfig,
                systemPrompt: String,
                messages: List<AiMessage>,
                tools: List<AiToolDefinition>,
            ): AiResponse = queuedResponses.removeFirst()

            override suspend fun testConnection(config: AiProviderConfig): Result<String> = Result.success("OK")
        }

        val vm = AssistantViewModel(
            dao = database.assistantMessageDao(),
            providerStore = providerStore,
            settingsRepository = settings,
            llmClient = fakeLlm,
            toolRegistry = toolRegistry,
            nowProvider = { Instant.parse("2026-12-19T08:00:00Z") },
        )

        val collectJob = launch(Dispatchers.Unconfined) { vm.uiState.collect {} }
        try {
            composeTestRule.waitUntil(timeoutMillis = 3_000L) {
                ShadowLooper.idleMainLooper()
                vm.uiState.value.isProviderConfigured
            }

        vm.onDraftChange("List and cancel t_run")
        vm.sendMessage()

        composeTestRule.waitUntil(timeoutMillis = 3_000L) {
            ShadowLooper.idleMainLooper()
            !vm.uiState.value.isRunning &&
                runBlocking { database.assistantMessageDao().getToolByCallId("m1") != null }
        }

        // Read-only tool executed automatically; mutating tool paused without calling cancelTask
        val readRow = database.assistantMessageDao().getToolByCallId("r1")
        assertEquals(AssistantToolStatus.DONE, readRow?.toolStatus)
        val mutateRow = database.assistantMessageDao().getToolByCallId("m1")
        assertEquals(AssistantToolStatus.AWAITING_CONFIRMATION, mutateRow?.toolStatus)
        assertEquals(TaskState.WORKING, api.task("t_run").state)

        // Confirm action now executes cancel_task and completes loop
        vm.confirmToolAction(mutateRow!!.id)
        composeTestRule.waitUntil(timeoutMillis = 3_000L) {
            ShadowLooper.idleMainLooper()
            !vm.uiState.value.isRunning &&
                runBlocking {
                    database.assistantMessageDao().getAll().any { it.text == "Cancelled t_run." }
                }
        }
        assertEquals(AssistantToolStatus.CONFIRMED, database.assistantMessageDao().getToolByCallId("m1")?.toolStatus)
        assertEquals(TaskState.CANCELLED, api.task("t_run").state)

        // Also verify cancelToolAction path marks CANCELLED without calling cancelTask
        backend.upsertTaskAndEmit(
            Task(
                id = "t_keep",
                title = "Keep running",
                state = TaskState.WORKING,
                agent = "dsh",
                createdAt = "2026-12-18T09:00:00Z",
                updatedAt = "2026-12-18T09:00:00Z",
            ),
            EventKinds.TASK_CREATED,
        )
        queuedResponses.add(
            AiResponse(text = null, toolCalls = listOf(AiToolCall("m2", "cancel_task", """{"task_id":"t_keep"}"""))),
        )
        queuedResponses.add(AiResponse(text = "Okay, kept it running."))
        vm.onDraftChange("Actually cancel t_keep")
        vm.sendMessage()
        composeTestRule.waitUntil(timeoutMillis = 3_000L) {
            ShadowLooper.idleMainLooper()
            !vm.uiState.value.isRunning &&
                runBlocking { database.assistantMessageDao().getToolByCallId("m2") != null }
        }
        val cancelRow = database.assistantMessageDao().getToolByCallId("m2")!!
        vm.cancelToolAction(cancelRow.id)
        composeTestRule.waitUntil(timeoutMillis = 3_000L) {
            ShadowLooper.idleMainLooper()
            !vm.uiState.value.isRunning &&
                runBlocking {
                    database.assistantMessageDao().getToolByCallId("m2")?.toolStatus == AssistantToolStatus.CANCELLED
                }
        }
            assertEquals(TaskState.WORKING, api.task("t_keep").state)
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun `Room migration 2 to 3 preserves v2 tasks and creates assistant and schedule tables`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_2_3_${System.nanoTime()}.db"
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `tasks` (" +
                            "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `state` TEXT NOT NULL, " +
                            "`agent` TEXT NOT NULL, `repo` TEXT, `branch` TEXT, " +
                            "`createdAt` TEXT NOT NULL, `updatedAt` TEXT NOT NULL, " +
                            "`needsYouReason` TEXT, `summary` TEXT, `costUsd` REAL NOT NULL, " +
                            "`lastEventSeq` INTEGER NOT NULL, `parentTaskId` TEXT, `agentRole` TEXT, " +
                            "PRIMARY KEY(`id`))",
                    )
                    db.execSQL(
                        "INSERT INTO `tasks` (`id`, `title`, `state`, `agent`, `repo`, `branch`, " +
                            "`createdAt`, `updatedAt`, `needsYouReason`, `summary`, `costUsd`, " +
                            "`lastEventSeq`, `parentTaskId`, `agentRole`) " +
                            "VALUES ('child_1', 'Sub-agent task', 'done', 'dsh', '~/repo', 'main', " +
                            "'2026-12-18T00:00:00Z', '2026-12-18T01:00:00Z', NULL, 'ok', 0.1, 3, 'p1', 'architect')",
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            RafiqDatabase.MIGRATION_2_3.migrate(db)

            db.query("SELECT id, parentTaskId, agentRole FROM tasks WHERE id = 'child_1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("child_1", c.getString(0))
                assertEquals("p1", c.getString(1))
                assertEquals("architect", c.getString(2))
            }

            assertTrue(tableExists(db, "assistant_messages"))
            assertTrue(tableExists(db, "scheduled_tasks"))
            assertTrue(indexExists(db, "assistant_messages", "index_assistant_messages_createdAtEpochMs"))
            assertTrue(indexExists(db, "assistant_messages", "index_assistant_messages_toolCallId"))
            assertTrue(indexExists(db, "scheduled_tasks", "index_scheduled_tasks_status_runAtEpochMs"))
        } finally {
            db.close()
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `ChatScreen switches to Assistant mode shows starters and confirmation cards`() {
        runBlocking {
            providerStore.save(
            AiProviderConfig(
                providerKind = LlmProviderKind.OPENAI_COMPAT,
                presetId = AiProviderPreset.OPENAI.id,
                baseUrl = "https://api.openai.com/v1",
                model = "gpt-4o-mini",
                apiKey = "sk-ui-test",
            ),
        )
        val chatVm = ChatViewModel(
            chatRepository = ChatRepository(database.chatMessageDao(), syncRepository),
            tasksRepository = TasksRepository(database.taskDao()),
            agentApi = api,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
            nowProvider = { Instant.parse("2026-12-19T08:00:00Z") },
        )
        val assistantVm = AssistantViewModel(
            dao = database.assistantMessageDao(),
            providerStore = providerStore,
            settingsRepository = settings,
            llmClient = StubLlmClient(),
            toolRegistry = toolRegistry,
        )

        composeTestRule.setContent {
            RafiqTheme {
                ChatScreen(
                    viewModel = chatVm,
                    onOpenTask = {},
                    assistantViewModel = assistantVm,
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_mode_switcher"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("chat_mode_assistant").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("assistant_chat_body"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("assistant_starter_0").assertIsDisplayed()

        // Seed a pending mutating confirmation card
        database.assistantMessageDao().upsert(
            AssistantMessageEntity(
                id = "card_1",
                role = AssistantMessageRole.TOOL,
                toolCallId = "call_1",
                toolName = "cancel_task",
                toolArgsJson = """{"task_id":"t_42"}""",
                toolStatus = AssistantToolStatus.AWAITING_CONFIRMATION,
                toolRisk = AiToolRisk.CONFIRM_ACTION.name,
                createdAtEpochMs = 1_000L,
            ),
        )
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("assistant_confirm_card_card_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("assistant_action_confirm_card_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("assistant_action_cancel_card_1").assertIsDisplayed()
        }
    }

    @Test
    fun `AiProviderSettingsScreen presets fill OpenCode Go and Anthropic base URLs`() {
        val vm = AiProviderSettingsViewModel(
            store = providerStore,
            llmClient = StubLlmClient(),
            taskScheduler = scheduler,
        )

        composeTestRule.setContent {
            RafiqTheme {
                AiProviderSettingsScreen(
                    viewModel = vm,
                    onBack = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ai_preset_opencode_go").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("https://opencode.ai/inference/go/openai/v1").assertIsDisplayed()

        composeTestRule.onNodeWithTag("ai_preset_anthropic").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("https://api.anthropic.com").assertIsDisplayed()
    }

    private suspend fun assertAiErrorCode(expectedHttp: Int, expectedCode: String, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected AiException($expectedCode) for HTTP $expectedHttp")
        } catch (e: AiException) {
            assertEquals(expectedCode, e.code)
            assertEquals(expectedHttp, e.httpStatus)
        }
    }

    private fun tableExists(db: SupportSQLiteDatabase, name: String): Boolean =
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$name'").use { it.moveToFirst() }

    private fun indexExists(db: SupportSQLiteDatabase, table: String, indexName: String): Boolean =
        db.query("PRAGMA index_list('$table')").use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == indexName) return true
            }
            false
        }

    private class StubLlmClient : LlmClient {
        override suspend fun complete(
            config: AiProviderConfig,
            systemPrompt: String,
            messages: List<AiMessage>,
            tools: List<AiToolDefinition>,
        ): AiResponse = AiResponse(text = "stub ok")

        override suspend fun testConnection(config: AiProviderConfig): Result<String> = Result.success("stub ok")
    }

    private class InMemoryAiProviderStore : AiProviderStore {
        private val flow = MutableStateFlow<AiProviderConfig?>(null)
        override val configFlow: Flow<AiProviderConfig?> = flow.asStateFlow()
        override suspend fun load(): AiProviderConfig? = flow.value
        override suspend fun save(config: AiProviderConfig) {
            flow.value = config
        }
        override suspend fun setDefaultChatMode(mode: ChatMode) {
            flow.value = flow.value?.copy(defaultChatMode = mode)
        }
        override suspend fun clear() {
            flow.value = null
        }
    }

    private class FakeTaskScheduler : TaskScheduler {
        val items = mutableListOf<ScheduledTaskEntity>()
        private val flow = MutableStateFlow<List<ScheduledTaskEntity>>(emptyList())

        override fun observeAll(): Flow<List<ScheduledTaskEntity>> = flow.asStateFlow()
        override suspend fun listAll(): List<ScheduledTaskEntity> = items.toList()

        override suspend fun schedule(
            title: String,
            prompt: String,
            agent: String,
            repo: String,
            runAtEpochMs: Long,
        ): ScheduledTaskEntity {
            val entity = ScheduledTaskEntity(
                id = "sched_${items.size + 1}",
                title = title,
                prompt = prompt,
                agent = agent,
                repo = repo,
                runAtEpochMs = runAtEpochMs,
                status = ScheduledTaskStatus.SCHEDULED,
                createdAtEpochMs = 1_000L,
            )
            items.add(entity)
            flow.value = items.toList()
            return entity
        }

        override suspend fun cancel(id: String): ScheduledTaskEntity? {
            val idx = items.indexOfFirst { it.id == id }
            if (idx < 0) return null
            val updated = items[idx].copy(status = ScheduledTaskStatus.CANCELLED)
            items[idx] = updated
            flow.value = items.toList()
            return updated
        }
    }

    private class InMemorySettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings(confirmBeforeApprove = false))
        override val settings: Flow<AppSettings> = flow.asStateFlow()
        override suspend fun getLastSeq(): Long = flow.value.lastSeq
        override suspend fun setLastSeq(seq: Long) {
            flow.value = flow.value.copy(lastSeq = seq)
        }
        override suspend fun setThemePreset(preset: ThemePreset) {
            flow.value = flow.value.copy(themePreset = preset)
        }
        override suspend fun syncLanguageFromSystem(language: AppLanguage) {
            flow.value = flow.value.copy(language = language)
        }
        override suspend fun setPushMode(mode: PushMode) {
            flow.value = flow.value.copy(pushMode = mode)
        }
        override suspend fun setUseFakeServer(enabled: Boolean) {
            flow.value = flow.value.copy(useFakeServer = enabled)
        }
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) {
            flow.value = flow.value.copy(confirmBeforeApprove = confirm)
        }
    }
}
