package app.rafiq

import android.content.Context
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.ChatScreen
import app.rafiq.ui.screens.ChatViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var syncRepository: SyncRepository
    private val fixedNow: Instant = Instant.parse("2026-12-17T10:00:00Z")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
        val stream = FakeEventStream(backend, Dispatchers.Unconfined)
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = InMemorySettings(),
            agentApi = api,
            eventStream = stream,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @After
    fun tearDown() {
        syncRepository.stop()
        database.close()
    }

    private fun createViewModel(customApi: AgentApi = api): ChatViewModel =
        ChatViewModel(
            chatRepository = ChatRepository(database.chatMessageDao(), syncRepository),
            tasksRepository = TasksRepository(database.taskDao()),
            agentApi = customApi,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
            nowProvider = { fixedNow },
        )

    @Test
    fun `chat opens at newest message and loads older page on scroll up with chatHistory before`() {
        runBlocking {
            backend.clearAll()
            for (i in 1..55) {
                backend.chatMessages.add(
                    ChatMessage(
                        id = "msg_$i",
                        role = if (i % 2 == 0) "assistant" else "user",
                        text = "Historical message number $i",
                        createdAt = fixedNow.minus((100 - i).toLong(), ChronoUnit.MINUTES).toString(),
                    ),
                )
            }
        }

        val recordedBefores = mutableListOf<String?>()
        val trackingApi = object : AgentApi by api {
            override suspend fun chatHistory(before: String?, limit: Int): List<ChatMessage> {
                recordedBefores.add(before)
                return api.chatHistory(before, limit)
            }
        }

        val vm = createViewModel(trackingApi)
        composeTestRule.setContent {
            RafiqTheme {
                ChatScreen(viewModel = vm, onOpenTask = {})
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_message_msg_55"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Newest message is visible at the bottom initially
        composeTestRule.onNodeWithText("Historical message number 55").assertIsDisplayed()
        assertEquals(listOf<String?>(null), recordedBefores)

        // Scrolling up to the top triggers chatHistory(before = "msg_6")
        composeTestRule.onNodeWithTag("chat_message_list").performScrollToIndex(0)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            recordedBefores.size >= 2
        }
        assertEquals("msg_6", recordedBefores[1])

        composeTestRule.onNodeWithTag("chat_message_list").performScrollToIndex(0)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_message_msg_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("Historical message number 1").assertIsDisplayed()
    }

    @Test
    fun `send shows pending UUID immediately fails with tap to retry and retries with same UUID`() {
        runBlocking {
            backend.clearAll()
        }

        val gateFirstAttempt = CompletableDeferred<Unit>()
        var failFirstAttempt = true
        val capturedClientIds = mutableListOf<String>()

        val customApi = object : AgentApi by api {
            override suspend fun chat(text: String, clientMsgId: String): String {
                capturedClientIds.add(clientMsgId)
                if (capturedClientIds.size == 1) {
                    gateFirstAttempt.await()
                }
                if (failFirstAttempt) {
                    throw ApiException("network_error", "Connection timed out", 504)
                }
                return "srv_msg_ok"
            }
        }

        val vm = createViewModel(customApi)
        composeTestRule.setContent {
            RafiqTheme {
                ChatScreen(viewModel = vm, onOpenTask = {})
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("chat_input").performTextInput("Check API logs\nline 2")
        composeTestRule.onNodeWithTag("chat_send_button").performClick()

        // Appears immediately as pending with a valid UUID client_msg_id
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            capturedClientIds.size == 1 &&
                composeTestRule
                    .onAllNodes(hasTestTag("chat_pending_${capturedClientIds.first()}"))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        val sentUuid = capturedClientIds.first()
        assertNotNull(UUID.fromString(sentUuid))
        composeTestRule.onNodeWithText("Sending…").assertIsDisplayed()

        // Fail first attempt -> shows "Not sent, tap to retry"
        gateFirstAttempt.complete(Unit)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_retry_$sentUuid"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("Not sent, tap to retry").assertIsDisplayed()

        // Tap retry -> uses exact same UUID and succeeds
        failFirstAttempt = false
        composeTestRule.onNodeWithTag("chat_retry_$sentUuid").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_message_srv_msg_ok"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(listOf(sentUuid, sentUuid), capturedClientIds)
        composeTestRule.onNodeWithText("Not sent, tap to retry").assertDoesNotExist()
        composeTestRule.onNodeWithTag("chat_pending_$sentUuid").assertDoesNotExist()
    }

    @Test
    fun `streaming reply shows cursor from deltas then is replaced by final message with Started task chip and brief card`() {
        runBlocking {
            backend.clearAll()
            backend.upsertTaskAndEmit(
                Task(
                    id = "task_42",
                    title = "Add Prometheus metrics",
                    state = TaskState.WORKING,
                    agent = "claude-code",
                    createdAt = fixedNow.minus(5, ChronoUnit.MINUTES).toString(),
                    updatedAt = fixedNow.toString(),
                ),
            )
            backend.emitEvent(
                kind = EventKinds.BRIEF_POSTED,
                taskId = null,
                data = buildJsonObject {
                    put("markdown", "- **1** task running cleanly\n- **0** errors")
                    put("date", "2026-12-17")
                },
            )
            syncRepository.refresh()
        }

        var openedTaskId: String? = null
        val vm = createViewModel()

        composeTestRule.setContent {
            RafiqTheme {
                ChatScreen(
                    viewModel = vm,
                    onOpenTask = { openedTaskId = it },
                )
            }
        }

        // Brief card renders with "Morning list" and date
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_brief_card_brief_evt_2"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("Morning list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_brief_date_brief_evt_2").assertIsDisplayed()

        // Emit streaming chat deltas
        runBlocking {
            backend.emitEvent(
                kind = EventKinds.CHAT_DELTA,
                taskId = null,
                data = buildJsonObject {
                    put("message_id", "reply_stream_1")
                    put("delta", "Inspecting repo ")
                },
            )
            backend.emitEvent(
                kind = EventKinds.CHAT_DELTA,
                taskId = null,
                data = buildJsonObject {
                    put("message_id", "reply_stream_1")
                    put("delta", "now...")
                },
            )
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_streaming_cursor_reply_stream_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("Inspecting repo now...").assertIsDisplayed()

        // Emit final chat.message with task_id -> replaces streaming bubble and renders "Started task: <title>"
        runBlocking {
            backend.addChatAndEmit(
                ChatMessage(
                    id = "reply_stream_1",
                    role = "assistant",
                    text = "تم بدء المهمة: `# Add Prometheus metrics`",
                    createdAt = fixedNow.plusSeconds(10).toString(),
                    taskId = "task_42",
                ),
            )
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("chat_task_chip_reply_stream_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("chat_streaming_reply_stream_1").assertDoesNotExist()
        composeTestRule.onNodeWithText("Started task: Add Prometheus metrics").assertIsDisplayed()

        // Arabic message body picks RTL direction from first strong character
        assertTrue(
            composeTestRule.onAllNodes(
                SemanticsMatcher("At least one RTL node from Arabic reply") { node ->
                    node.layoutInfo.layoutDirection == LayoutDirection.Rtl
                },
            ).fetchSemanticsNodes().isNotEmpty(),
        )

        // Clicking Started task chip opens the task
        composeTestRule.onNodeWithTag("chat_task_chip_reply_stream_1").performClick()
        assertEquals("task_42", openedTaskId)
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
