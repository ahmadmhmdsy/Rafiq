package app.rafiq

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.LayoutDirection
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
import app.rafiq.ui.screens.TaskFilter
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
    fun `offline pull to refresh says so but opening the screen offline does not`() {
        var online = false
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = InMemorySettings(),
            agentApi = api,
            eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
            isOnline = { online },
        )
        // One event keeps the list (and not the empty screen) on display.
        runBlocking { syncRepository.apply(api.eventsSince(0L)) }
        val viewModel = createViewModel()
        val message = "You are offline. Refresh again when the network returns."
        composeTestRule.setContent {
            RafiqTheme { TasksScreen(viewModel = viewModel, onTaskClick = {}) }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodes(hasTestTag("task_card_task_1")).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(message).assertDoesNotExist()

        viewModel.refresh()
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(message).assertIsDisplayed()

        online = true
        viewModel.refresh()
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(message).assertDoesNotExist()
    }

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


    private suspend fun seedQueuedAndRunning(): Instant {
        val base = Instant.now()
        backend.clearAll()
        backend.upsertTaskAndEmit(
            Task(
                id = "running_1",
                title = "Running migration",
                state = TaskState.WORKING,
                summary = "Applying migration 004",
                agent = "claude-code",
                repo = "~/projects/rafiq",
                createdAt = base.minusSeconds(90).toString(),
                updatedAt = base.minusSeconds(30).toString(),
            ),
            EventKinds.TASK_CREATED,
        )
        backend.upsertTaskAndEmit(
            Task(
                id = "queued_1",
                title = "Queued cleanup",
                state = TaskState.WORKING,
                summary = "Queued",
                agent = "dsh",
                repo = "~/projects/rafiq",
                createdAt = base.minusSeconds(300).toString(),
                updatedAt = base.minusSeconds(70).toString(),
            ),
            EventKinds.TASK_CREATED,
        )
        return base
    }

    @Test
    fun `queued task renders in its own section without timer or pulse`() {
        runBlocking { seedQueuedAndRunning() }
        val viewModel = createViewModel()
        composeTestRule.setContent {
            RafiqTheme {
                TasksScreen(viewModel = viewModel, onTaskClick = {})
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_card_running_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("tasks_summary_strip").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 working").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 queued").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_section_working").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_card_running_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_state_pulse_running_1", useUnmergedTree = true)
            .assertExists()
        composeTestRule.onNodeWithTag("task_time_running_1", useUnmergedTree = true)
            .assertTextContains(":", substring = true)

        composeTestRule.onNodeWithTag("tasks_list")
            .performScrollToNode(hasTestTag("task_card_queued_1"))
        composeTestRule.onNodeWithTag("tasks_section_queued").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_card_queued_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_card_queued_1")
            .assertTextContains("Queued")
        composeTestRule.onNodeWithTag("task_state_queued_icon_queued_1", useUnmergedTree = true)
            .assertExists()
        composeTestRule.onNodeWithTag("task_state_pulse_queued_1", useUnmergedTree = true)
            .assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_time_queued_1", useUnmergedTree = true)
            .assertTextEquals("1m ago")
    }

    @Test
    fun `working filter includes queued tasks and running count excludes them`() {
        runBlocking { seedQueuedAndRunning() }
        val viewModel = createViewModel()
        composeTestRule.setContent {
            RafiqTheme {
                TasksScreen(viewModel = viewModel, onTaskClick = {})
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_card_running_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.queued.any { it.id == "queued_1" }
        }

        assertEquals(listOf("running_1"), viewModel.uiState.value.working.map { it.id })
        assertEquals(listOf("queued_1"), viewModel.uiState.value.queued.map { it.id })

        viewModel.selectFilter(TaskFilter.WORKING)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.selectedFilter == TaskFilter.WORKING &&
                viewModel.uiState.value.queued.any { it.id == "queued_1" }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_card_running_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(listOf("running_1"), viewModel.uiState.value.working.map { it.id })
        assertEquals(listOf("queued_1"), viewModel.uiState.value.queued.map { it.id })

        composeTestRule.onNodeWithTag("tasks_list")
            .performScrollToNode(hasTestTag("task_card_queued_1"))
        composeTestRule.onNodeWithTag("tasks_section_queued").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_card_queued_1").assertIsDisplayed()
    }

    @Test
    fun `queued section disappears when the task transitions`() {
        val now = Instant.now()
        runBlocking {
            backend.clearAll()
            backend.upsertTaskAndEmit(
                Task(
                    id = "queued_1",
                    title = "Queued cleanup",
                    state = TaskState.WORKING,
                    summary = "Queued",
                    agent = "dsh",
                    repo = "~/projects/rafiq",
                    createdAt = now.minusSeconds(60).toString(),
                    updatedAt = now.minusSeconds(30).toString(),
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
                .onAllNodes(hasTestTag("task_card_queued_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("tasks_section_queued").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_section_working").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tasks_summary_queued_chip", useUnmergedTree = true)
            .assertExists()

        runBlocking {
            backend.upsertTaskAndEmit(
                Task(
                    id = "queued_1",
                    title = "Queued cleanup",
                    state = TaskState.DONE,
                    summary = "Completed after wait",
                    agent = "dsh",
                    repo = "~/projects/rafiq",
                    createdAt = now.minusSeconds(60).toString(),
                    updatedAt = Instant.now().toString(),
                ),
                EventKinds.TASK_UPDATED,
            )
            viewModel.refresh()
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("tasks_section_queued"))
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeTestRule.onNodeWithTag("tasks_section_queued").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tasks_summary_strip").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tasks_list")
            .performScrollToNode(hasTestTag("task_card_queued_1"))
        composeTestRule.onNodeWithTag("tasks_section_done").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_card_queued_1").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl")
    fun `queued task renders in Arabic and RTL`() {
        runBlocking {
            val now = Instant.now()
            backend.clearAll()
            backend.upsertTaskAndEmit(
                Task(
                    id = "queued_ar",
                    title = "تنظيف قائمة الانتظار",
                    state = TaskState.WORKING,
                    summary = "Queued",
                    agent = "dsh",
                    repo = "~/projects/rafiq",
                    createdAt = now.minusSeconds(60).toString(),
                    updatedAt = now.minusSeconds(30).toString(),
                ),
                EventKinds.TASK_CREATED,
            )
        }
        val viewModel = createViewModel()
        composeTestRule.setContent {
            RafiqTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    TasksScreen(viewModel = viewModel, onTaskClick = {})
                }
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_card_queued_ar"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("tasks_section_queued").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithText("قيد الانتظار").fetchSemanticsNodes().isNotEmpty(),
        )
        composeTestRule.onNode(
            hasTestTag("task_card_queued_ar").and(
                SemanticsMatcher("queued card uses RTL layout direction") { node ->
                    node.layoutInfo.layoutDirection == LayoutDirection.Rtl
                },
            ),
        ).assertExists()
    }


    @Test
    fun `new task sheet explains why start is disabled until title and prompt are present`() {
        runBlocking { backend.clearAll() }
        val viewModel = createViewModel()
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
                .onAllNodes(hasTestTag("new_task_title_input"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("new_task_submit_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("new_task_start_hint").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Add a title and prompt to start").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("new_task_title_input").performScrollTo()
            .performTextInput("Fix login flow")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("new_task_start_hint").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("new_task_submit_button").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("new_task_prompt_input").performScrollTo()
            .performTextInput("Add PKCE validation")
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("new_task_start_hint"))
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeTestRule.onNodeWithTag("new_task_submit_button").assertIsEnabled()
    }

    @Test
    fun `new task sheet shows field errors for blank touched title and prompt`() {
        runBlocking { backend.clearAll() }
        val viewModel = createViewModel()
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
                .onAllNodes(hasTestTag("new_task_title_input"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("new_task_title_error", useUnmergedTree = true).assertDoesNotExist()
        composeTestRule.onNodeWithTag("new_task_prompt_error", useUnmergedTree = true).assertDoesNotExist()

        composeTestRule.onNodeWithTag("new_task_title_input").performScrollTo()
            .performTextInput("x")
        composeTestRule.onNodeWithTag("new_task_title_input").performTextClearance()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("new_task_title_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("new_task_prompt_error", useUnmergedTree = true).assertDoesNotExist()

        composeTestRule.onNodeWithTag("new_task_prompt_input").performScrollTo()
            .performTextInput("y")
        composeTestRule.onNodeWithTag("new_task_prompt_input").performTextClearance()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("new_task_prompt_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("new_task_submit_button").performScrollTo().assertIsNotEnabled()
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
