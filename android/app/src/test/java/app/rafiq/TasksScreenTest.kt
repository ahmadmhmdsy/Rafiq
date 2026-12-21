package app.rafiq

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.TasksScreen
import app.rafiq.ui.screens.TasksViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.time.temporal.ChronoUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TasksScreenTest {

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

    private fun createViewModel(customApi: AgentApi = api): TasksViewModel =
        TasksViewModel(
            tasksRepository = TasksRepository(database.taskDao()),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            syncRepository = syncRepository,
            agentApi = customApi,
            nowProvider = { fixedNow },
        )

    @Test
    fun `tasks tab renders ordered sections hides empty ones and shows needs_you reason`() {
        val viewModel = createViewModel()
        var clickedTaskId: String? = null

        composeTestRule.setContent {
            RafiqTheme {
                TasksScreen(
                    viewModel = viewModel,
                    onTaskClick = { clickedTaskId = it },
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_card_task_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Needs you, Working, Done are visible; Blocked/Cancelled are hidden
        composeTestRule.onNodeWithTag("tasks_section_needs_you").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_section_working").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_section_blocked_failed").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tasks_section_cancelled").assertDoesNotExist()

        try {
            composeTestRule.onNodeWithTag("task_needs_you_reason_task_2", useUnmergedTree = true)
                .assertIsDisplayed()
            composeTestRule.onNodeWithText("Approval waiting", useUnmergedTree = true)
                .assertIsDisplayed()
        } catch (t: Throwable) {
            throw AssertionError(
                "Tree:\n${composeTestRule.onRoot(useUnmergedTree = true).printToString()}",
                t,
            )
        }

        composeTestRule.onNodeWithTag("tasks_list")
            .performScrollToNode(hasTestTag("task_card_task_3"))
        composeTestRule.onNodeWithTag("tasks_section_done").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_card_task_3").assertIsDisplayed()

        composeTestRule.onNodeWithTag("task_card_task_3").performClick()
        assertEquals("task_3", clickedTaskId)
    }

    @Test
    fun `done section splits 7-day tasks with Show older and cancelled starts collapsed`() {
        runBlocking {
            backend.clearAll()
            backend.upsertTaskAndEmit(
                Task(
                    id = "done_recent",
                    title = "Recent completed task",
                    state = TaskState.DONE,
                    agent = "claude-code",
                    repo = "~/projects/rafiq",
                    createdAt = fixedNow.minus(2, ChronoUnit.DAYS).toString(),
                    updatedAt = fixedNow.minus(1, ChronoUnit.DAYS).toString(),
                ),
                EventKinds.TASK_CREATED,
            )
            backend.upsertTaskAndEmit(
                Task(
                    id = "done_old",
                    title = "Old archived task",
                    state = TaskState.DONE,
                    agent = "dsh",
                    repo = "~/projects/rafiq",
                    createdAt = fixedNow.minus(14, ChronoUnit.DAYS).toString(),
                    updatedAt = fixedNow.minus(10, ChronoUnit.DAYS).toString(),
                ),
                EventKinds.TASK_CREATED,
            )
            backend.upsertTaskAndEmit(
                Task(
                    id = "cancelled_1",
                    title = "Cancelled spike",
                    state = TaskState.CANCELLED,
                    agent = "dsh",
                    repo = "~/projects/rafiq",
                    createdAt = fixedNow.minus(1, ChronoUnit.DAYS).toString(),
                    updatedAt = fixedNow.minus(1, ChronoUnit.DAYS).toString(),
                ),
                EventKinds.TASK_CREATED,
            )
        }

        val viewModel = createViewModel()
        composeTestRule.setContent {
            RafiqTheme {
                TasksScreen(viewModel = viewModel, onTaskClick = {})
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_card_done_recent"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Old done task and cancelled task start collapsed/hidden
        composeTestRule.onNodeWithTag("task_card_done_old").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_card_cancelled_1").assertDoesNotExist()

        composeTestRule.onNodeWithTag("tasks_show_older_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_list")
            .performScrollToNode(hasTestTag("task_card_done_old"))
        composeTestRule.onNodeWithTag("task_card_done_old").assertIsDisplayed()

        composeTestRule.onNodeWithTag("tasks_list")
            .performScrollToNode(hasTestTag("tasks_section_cancelled"))
        composeTestRule.onNodeWithTag("tasks_section_cancelled").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_list")
            .performScrollToNode(hasTestTag("task_card_cancelled_1"))
        composeTestRule.onNodeWithTag("task_card_cancelled_1").assertIsDisplayed()
    }

    @Test
    fun `empty tasks shows requested empty message`() {
        runBlocking {
            backend.clearAll()
        }
        val viewModel = createViewModel()
        composeTestRule.setContent {
            RafiqTheme {
                TasksScreen(viewModel = viewModel, onTaskClick = {})
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("empty_tab_placeholder"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("No tasks yet. Ask in Chat or start one here.")
            .assertIsDisplayed()
    }

    @Test
    fun `new task sheet disables unavailable agent and starts task`() {
        runBlocking {
            backend.clearAll()
        }
        val customApi = object : AgentApi by api {
            override suspend fun agents(): List<AgentInfo> = listOf(
                AgentInfo(id = "claude-code", name = "Claude Code", available = true),
                AgentInfo(id = "codex", name = "Codex CLI", available = false),
            )
        }
        val viewModel = createViewModel(customApi)
        composeTestRule.setContent {
            RafiqTheme {
                TasksScreen(viewModel = viewModel, onTaskClick = {})
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("new_task_fab").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("new_task_agent_codex"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithText("not installed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("new_task_agent_codex").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("new_task_title_input").performScrollTo().performTextInput("Fix login flow")
        composeTestRule.onNodeWithTag("new_task_prompt_input").performScrollTo().performTextInput("Add PKCE validation")
        composeTestRule.onNodeWithTag("new_task_submit_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_card_task_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("Fix login flow").assertIsDisplayed()
        // The server matches repos by id; sending the path gives 400 "Unknown repo".
        val created = runBlocking { api.tasks().first { it.title == "Fix login flow" } }
        assertEquals("repo_1", created.repo)
    }

    private class InMemorySettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings())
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
