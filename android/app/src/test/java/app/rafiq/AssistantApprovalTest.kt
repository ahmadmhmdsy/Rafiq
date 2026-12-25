package app.rafiq

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.PushMode
import app.rafiq.data.SyncRepository
import app.rafiq.data.ai.AppToolRegistry
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.TasksRepository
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
import app.rafiq.ui.components.DeviceAuthResult
import app.rafiq.ui.components.DeviceLockAuthenticator
import app.rafiq.ui.components.LocalDeviceLockAuthenticator
import app.rafiq.ui.screens.AssistantViewModel
import app.rafiq.ui.screens.ChatScreen
import app.rafiq.ui.screens.ChatViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The assistant may only propose. The user decides on the approval itself, as it is right now. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AssistantApprovalTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val shownAt: Instant = Instant.parse("2026-12-25T08:00:00Z")
    private var now: Instant = shownAt
    private var clock = 1_000L
    private val backend = FakeBackendState()
    private val settings = TestSettings()
    private val llm = RecordingLlm()
    private val decisions = mutableListOf<Decision>()
    private var isServerReachable = true
    private lateinit var database: RafiqDatabase
    private lateinit var syncRepository: SyncRepository
    private lateinit var api: AgentApi
    private var assistant: AssistantViewModel? = null

    private val approval = Approval(
        id = "apr_1",
        taskId = "t1",
        agent = "claude-code",
        title = "Clean the build folder",
        kind = ApprovalKind.EXECUTE,
        rawInput = "rm -rf ./build",
        locations = listOf(Location("src/Main.kt", 12)),
        state = ApprovalState.PENDING,
        createdAt = shownAt.minus(1, ChronoUnit.MINUTES).toString(),
        expiresAt = shownAt.plus(20, ChronoUnit.MINUTES).toString(),
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runBlocking { backend.clearAll() }
        val fake = FakeAgentApi(backend, Dispatchers.Unconfined)
        api = object : AgentApi by fake {
            override suspend fun approvals(pendingOnly: Boolean): List<Approval> {
                if (!isServerReachable) throw IOException("no route to host")
                return fake.approvals(pendingOnly)
            }

            override suspend fun decide(
                approvalId: String,
                decision: Decision,
                clientDecisionId: String,
            ): Approval {
                decisions += decision
                return fake.decide(approvalId, decision, clientDecisionId)
            }
        }
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @After
    fun tearDown() {
        // A view model that still works on a closed database would end the whole test run.
        assistant?.viewModelScope?.cancel()
        syncRepository.stop()
        database.close()
    }

    @Test
    fun `the card holds the command and approving sends one decision`() {
        serverHas(approval)
        llm.replies += AiResponse(text = "Approved it.")
        propose("apr_1", "approve")
        openChat()

        waitForTag("approval_approve_apr_1")
        composeTestRule.onNodeWithText("rm -rf ./build").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Clean the build folder").assertExists()
        composeTestRule.onNodeWithText("src/Main.kt:12").assertExists()
        composeTestRule.onNodeWithTag("approval_countdown_apr_1").assertExists()
        composeTestRule.onNodeWithText("The assistant suggests: Approve").assertExists()

        tap("approval_approve_apr_1")
        waitUntil { llm.requests.size == 1 }

        assertEquals(listOf(Decision.APPROVE), decisions)
        assertEquals(AssistantToolStatus.CONFIRMED, cardStatus())
        assertTrue(llm.toolResult().contains("approved"))
        waitForTag("approval_status_apr_1")
        assertNoButtons()
    }

    @Test
    fun `the user can deny what the assistant wants to approve`() {
        serverHas(approval)
        llm.replies += AiResponse(text = "Denied.")
        propose("apr_1", "approve")
        openChat()

        waitForTag("approval_deny_apr_1")
        tap("approval_deny_apr_1")
        waitUntil { llm.requests.size == 1 }
        assertEquals(listOf(Decision.DENY), decisions)
    }

    @Test
    fun `an approval that the assistant asks for in the chat is loaded too`() {
        serverHas(approval)
        llm.replies += AiResponse(text = null, toolCalls = listOf(call("apr_1", "deny")))
        val vm = openChat()
        vm.onDraftChange("Deny the build one")
        composeTestRule.runOnIdle { vm.sendMessage() }

        waitForText("rm -rf ./build")
        composeTestRule.onNodeWithText("The assistant suggests: Deny").assertExists()
        assertTrue(decisions.isEmpty())
    }

    @Test
    fun `a wrong id can't be confirmed`() {
        serverHas(approval)
        llm.replies += AiResponse(text = "Sorry, wrong one.")
        propose("apr_nope", "approve")
        openChat()

        waitForTag("assistant_approval_close_card")
        composeTestRule.onNodeWithTag("assistant_approval_notice_card").assertExists()
        assertNoButtons()

        tap("assistant_approval_close_card")
        waitUntil { llm.requests.size == 1 }
        assertTrue(decisions.isEmpty())
        assertTrue(llm.toolResult().contains("no approval with this id"))
    }

    @Test
    fun `an approval that was already decided shows who decided and no buttons`() {
        serverHas(approval.copy(state = ApprovalState.DENIED, decidedBy = "telegram"))
        propose("apr_1", "approve")
        openChat()

        waitForTag("approval_status_apr_1")
        composeTestRule.onNodeWithText("By telegram").assertExists()
        assertNoButtons()
    }

    @Test
    fun `expiry between showing and pressing stops it`() {
        serverHas(approval)
        propose("apr_1", "approve")
        openChat()
        waitForTag("approval_approve_apr_1")

        serverHas(approval.copy(state = ApprovalState.EXPIRED))
        tap("approval_approve_apr_1")

        waitForTag("approval_status_apr_1")
        assertNoButtons()
        assertTrue(decisions.isEmpty())
        assertEquals(AssistantToolStatus.AWAITING_CONFIRMATION, cardStatus())
    }

    @Test
    fun `the time can run out on the phone before the server says so`() {
        serverHas(approval)
        propose("apr_1", "approve")
        openChat()
        waitForTag("approval_approve_apr_1")

        now = shownAt.plus(21, ChronoUnit.MINUTES)
        tap("approval_approve_apr_1")

        waitForTag("approval_status_apr_1")
        assertNoButtons()
        assertTrue(decisions.isEmpty())
    }

    @Test
    fun `a request that changed is shown again before it can be approved`() {
        serverHas(approval)
        llm.replies += AiResponse(text = "Approved it.")
        propose("apr_1", "approve")
        openChat()
        waitForTag("approval_approve_apr_1")

        serverHas(approval.copy(rawInput = "rm -rf ~/"))
        tap("approval_approve_apr_1")

        waitForText("rm -rf ~/")
        composeTestRule.onNodeWithTag("approval_error_apr_1").assertExists()
        assertTrue(decisions.isEmpty())

        tap("approval_approve_apr_1")
        waitUntil { llm.requests.size == 1 }
        assertEquals(listOf(Decision.APPROVE), decisions)
    }

    @Test
    fun `nothing is sent when the server can't be asked`() {
        serverHas(approval)
        propose("apr_1", "approve")
        openChat()
        waitForTag("approval_approve_apr_1")

        isServerReachable = false
        tap("approval_approve_apr_1")

        waitForTag("approval_error_apr_1")
        assertTrue(decisions.isEmpty())
        assertEquals(AssistantToolStatus.AWAITING_CONFIRMATION, cardStatus())
    }

    @Test
    fun `an approval that couldn't be loaded has no buttons until it is loaded`() {
        serverHas(approval)
        isServerReachable = false
        propose("apr_1", "approve")
        openChat()
        waitForTag("assistant_approval_retry_card")
        assertNoButtons()

        isServerReachable = true
        tap("assistant_approval_retry_card")
        waitForText("rm -rf ./build")
        composeTestRule.onNodeWithTag("approval_approve_apr_1").assertExists()
    }

    @Test
    fun `the lock screen prompt names the act and a cancelled prompt sends nothing`() {
        settings.setConfirm(true)
        serverHas(approval)
        propose("apr_1", "approve")
        val prompts = mutableListOf<String>()
        openChat(
            object : DeviceLockAuthenticator {
                override suspend fun authenticate(
                    activity: FragmentActivity?,
                    title: String,
                    subtitle: String,
                ): DeviceAuthResult {
                    prompts += subtitle
                    return DeviceAuthResult.Cancelled
                }
            },
        )
        waitForTag("approval_approve_apr_1")
        tap("approval_approve_apr_1")

        waitUntil { prompts.isNotEmpty() }
        assertTrue(prompts.single(), prompts.single().contains("Clean the build folder"))
        assertTrue(prompts.single(), !prompts.single().contains("decide_approval"))
        assertTrue(decisions.isEmpty())
    }

    @Test
    fun `a command with a hidden part is asked about twice here too`() {
        serverHas(approval.copy(rawInput = "start\n[Rafiq cut 6000 characters here]\nend"))
        llm.replies += AiResponse(text = "Approved it.")
        propose("apr_1", "approve")
        openChat()
        waitForTag("approval_approve_apr_1")

        tap("approval_approve_apr_1")
        composeTestRule.onNodeWithTag("approval_hidden_approve_apr_1").assertExists()
        assertTrue(decisions.isEmpty())

        composeTestRule.onNodeWithTag("approval_hidden_approve_apr_1").performClick()
        waitUntil { llm.requests.size == 1 }
        assertEquals(listOf(Decision.APPROVE), decisions)
    }

    @Test
    fun `a long value on another confirm card can be opened in full`() {
        val prompt = (1..12).joinToString("\\n") { "Step $it" }
        seedCard("start_task", """{"title":"Short","prompt":"$prompt"}""", AiToolRisk.CONFIRM_ACTION)
        openChat()

        waitForTag("assistant_value_show_all_card_prompt")
        composeTestRule.onNodeWithTag("assistant_value_show_all_card_title").assertDoesNotExist()
        tap("assistant_value_show_all_card_prompt")
        composeTestRule.onNodeWithTag("assistant_value_show_all_card_prompt").assertTextEquals("Show less")
    }

    // Helpers

    private fun openChat(
        authenticator: DeviceLockAuthenticator = object : DeviceLockAuthenticator {
            override suspend fun authenticate(activity: FragmentActivity?, title: String, subtitle: String) =
                DeviceAuthResult.Authenticated
        },
    ): AssistantViewModel {
        val chat = ChatViewModel(
            chatRepository = ChatRepository(database.chatMessageDao(), syncRepository),
            tasksRepository = TasksRepository(database.taskDao()),
            agentApi = api,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
            nowProvider = { now },
        )
        val vm = AssistantViewModel(
            dao = database.assistantMessageDao(),
            providerStore = FixedProvider,
            settingsRepository = settings,
            llmClient = llm,
            toolRegistry = AppToolRegistry(api, syncRepository, NoScheduler),
            nowProvider = { now },
        )
        assistant = vm
        composeTestRule.setContent {
            RafiqTheme {
                CompositionLocalProvider(LocalDeviceLockAuthenticator provides authenticator) {
                    ChatScreen(viewModel = chat, onOpenTask = {}, assistantViewModel = vm)
                }
            }
        }
        waitForTag("chat_mode_assistant")
        composeTestRule.onNodeWithTag("chat_mode_assistant").performClick()
        waitForTag("assistant_chat_body")
        return vm
    }

    /** Changes the server only. The phone hears nothing until it asks. */
    private fun serverHas(value: Approval) {
        backend.approvals.clear()
        backend.approvals += value
    }

    private fun call(approvalId: String, decision: String) =
        AiToolCall("c1", "decide_approval", """{"approval_id":"$approvalId","decision":"$decision"}""")

    private fun propose(approvalId: String, decision: String) =
        seedCard("decide_approval", call(approvalId, decision).argumentsJson, AiToolRisk.CONFIRM_APPROVAL)

    private fun seedCard(tool: String, args: String, risk: AiToolRisk) = runBlocking {
        val dao = database.assistantMessageDao()
        dao.upsert(
            AssistantMessageEntity(
                id = "user",
                role = AssistantMessageRole.USER,
                text = "Go on",
                createdAtEpochMs = clock++,
            ),
        )
        dao.upsert(
            AssistantMessageEntity(
                id = "calls",
                role = AssistantMessageRole.ASSISTANT,
                toolArgsJson = RafiqJson.encodeToString(listOf(AiToolCall("c1", tool, args))),
                createdAtEpochMs = clock++,
            ),
        )
        dao.upsert(
            AssistantMessageEntity(
                id = "card",
                role = AssistantMessageRole.TOOL,
                toolCallId = "c1",
                toolName = tool,
                toolArgsJson = args,
                toolStatus = AssistantToolStatus.AWAITING_CONFIRMATION,
                toolRisk = risk.name,
                createdAtEpochMs = clock++,
            ),
        )
    }

    private fun cardStatus() = runBlocking { database.assistantMessageDao().getById("card")?.toolStatus }

    private fun tap(tag: String) {
        composeTestRule.onNodeWithTag(tag).performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    private fun assertNoButtons() {
        listOf("assistant_action_confirm_card", "approval_approve_apr_1", "approval_deny_apr_1").forEach { tag ->
            composeTestRule.onNodeWithTag(tag).assertDoesNotExist()
        }
    }

    private fun waitForTag(tag: String) = waitUntil {
        composeTestRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForText(text: String) = waitUntil {
        composeTestRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitUntil(condition: () -> Boolean) {
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private class RecordingLlm : LlmClient {
        val replies = ArrayDeque<AiResponse>()
        val requests = mutableListOf<List<AiMessage>>()

        fun toolResult(): String = requests.last().single { it.role == AiRole.TOOL }.content.orEmpty()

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

    private class TestSettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings(confirmBeforeApprove = false))
        override val settings: Flow<AppSettings> = flow

        fun setConfirm(confirm: Boolean) {
            flow.value = flow.value.copy(confirmBeforeApprove = confirm)
        }

        override suspend fun getLastSeq(): Long = flow.value.lastSeq
        override suspend fun setLastSeq(seq: Long) {
            flow.value = flow.value.copy(lastSeq = seq)
        }
        override suspend fun setThemePreset(preset: ThemePreset) = Unit
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = Unit
        override suspend fun setPushMode(mode: PushMode) = Unit
        override suspend fun setUseFakeServer(enabled: Boolean) = Unit
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = setConfirm(confirm)
    }
}
