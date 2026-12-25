package app.rafiq

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TaskEventsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.TaskStopReason
import app.rafiq.domain.ThemePreset
import app.rafiq.domain.asReasonPreview
import app.rafiq.domain.parseStopReason
import app.rafiq.domain.stopReason
import app.rafiq.domain.text
import app.rafiq.ui.screens.TaskDetailScreen
import app.rafiq.ui.screens.TaskDetailViewModel
import app.rafiq.ui.screens.TaskFilter
import app.rafiq.ui.screens.TasksScreen
import app.rafiq.ui.screens.TasksViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException

/** 091-05: a stopped (blocked) or failed task says why, and has a way on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StoppedTaskTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var app: Application
    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var sync: SyncRepository
    private val sent = mutableListOf<String>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(app as Context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
        sync = SyncRepository(
            database = database,
            settingsRepository = InMemorySettings(),
            agentApi = api,
            eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
        )
        runBlocking { backend.clearAll() }
    }

    @After
    fun tearDown() {
        sync.stop()
        database.close()
    }

    // --- the task page ---

    @Test
    fun `stopped task shows its reason and all four buttons`() {
        var openedDiff: String? = null
        showDetail(blocked(), onOpenDiff = { openedDiff = it })

        compose.onNodeWithText("The server restarted while the agent was working.").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_continue_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_reply_action_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_cancel_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_reply_input").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_view_changes_button").assertIsDisplayed().performClick()
        assertEquals("tsk_1", openedDiff)
    }

    @Test
    fun `failed task shows its summary as the reason and the same buttons`() {
        showDetail(failed("The agent reported an error: rate limit"))

        compose.onNodeWithText("The agent reported an error: rate limit").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_continue_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_reply_action_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_view_changes_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_cancel_button").assertIsDisplayed()
    }

    @Test
    fun `continue sends the message with the task's title and the task works again`() {
        showDetail(blocked())
        compose.onNodeWithTag("task_detail_reply_input").performTextInput("half a thought")

        compose.onNodeWithTag("task_detail_continue_button").performClick()
        waitGone("task_detail_continue_button")

        assertEquals(
            listOf(
                "Continue where you stopped. Check the current state of the files first." +
                    "\n\nThe task: Fix login",
            ),
            sent,
        )
        assertEquals(TaskState.WORKING, runBlocking { api.task("tsk_1") }.state)
        // The reply being typed was not sent and not lost.
        assertEquals("half a thought", detailViewModel.uiState.value.replyDraft)
    }

    @Test
    fun `a failed task continues too`() {
        showDetail(failed("boom"))
        compose.onNodeWithTag("task_detail_continue_button").performClick()
        waitGone("task_detail_continue_button")
        assertEquals(TaskState.WORKING, runBlocking { api.task("tsk_1") }.state)
    }

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl")
    fun `continue sends the Arabic message in Arabic`() {
        showDetail(blocked())
        compose.onNodeWithTag("task_detail_continue_button").performClick()
        waitGone("task_detail_continue_button")
        assertEquals(
            listOf("تابع من حيث توقفت. افحص الحالة الحالية للملفات أولاً.\n\nالمهمة: Fix login"),
            sent,
        )
    }

    @Test
    fun `continue that can't reach the server says so and stays`() {
        val offline = object : AgentApi by api {
            override suspend fun sendToTask(taskId: String, text: String): Unit =
                throw IOException("No network")
        }
        showDetail(blocked(), agentApi = offline)
        compose.onNodeWithTag("task_detail_continue_button").performClick()
        ShadowLooper.idleMainLooper()
        compose.waitForIdle()
        compose.onNodeWithText("Could not send the reply.\nNo network").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_continue_button").assertIsDisplayed()
        assertEquals("", detailViewModel.uiState.value.replyDraft)
    }

    @Test
    fun `a task that never got its branch offers only cancel`() {
        // The server answers "This task has no worktree." to any message here.
        showDetail(
            blocked(reason = "Could not create the git worktree: git worktree failed: exit code 128")
                .copy(branch = null),
        )
        compose.onNodeWithTag("task_detail_never_started").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_cancel_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_continue_button").assertDoesNotExist()
        compose.onNodeWithTag("task_detail_reply_action_button").assertDoesNotExist()
        compose.onNodeWithTag("task_detail_view_changes_button").assertDoesNotExist()
        compose.onNodeWithTag("task_detail_reply_input").assertDoesNotExist()
    }

    @Test
    fun `cancelling a stopped task doesn't talk about a running agent`() {
        showDetail(blocked())
        compose.onNodeWithTag("task_detail_cancel_button").performClick()
        compose.onNodeWithText(
            "The agent has already stopped. The task moves to Cancelled and can't be continued.",
        ).assertIsDisplayed()
        compose.onNodeWithTag("task_detail_cancel_confirm").performClick()
        waitGone("task_detail_cancel_button")
        assertEquals(TaskState.CANCELLED, runBlocking { api.task("tsk_1") }.state)
    }

    // --- the list ---

    @Test
    fun `stopped and failed tasks are in needs you, in its count and below open requests`() {
        put(
            blocked().copy(id = "stopped", updatedAt = "2026-12-24T12:00:00Z"),
            failed("boom").copy(id = "failed", updatedAt = "2026-12-24T11:00:00Z"),
            blocked().copy(
                id = "asks",
                state = TaskState.NEEDS_YOU,
                needsYouReason = "review",
                updatedAt = "2026-12-24T10:00:00Z",
            ),
        )
        val viewModel = showTasks("asks")

        assertEquals(listOf("asks", "stopped", "failed"), viewModel.uiState.value.needsYou.map { it.id })
        compose.onNodeWithText("3 need you").assertIsDisplayed()

        viewModel.selectFilter(TaskFilter.NEEDS_YOU)
        ShadowLooper.idleMainLooper()
        compose.waitForIdle()
        assertEquals(listOf("asks", "stopped", "failed"), viewModel.uiState.value.needsYou.map { it.id })
    }

    @Test
    fun `a stopped sub-agent counts for its parent`() {
        val parent = blocked().copy(id = "parent", state = TaskState.WORKING, needsYouReason = null)
        val node = TasksViewModel.groupTasksIntoTree(
            listOf(
                parent,
                blocked().copy(id = "child_1", parentTaskId = "parent"),
                failed("boom").copy(id = "child_2", parentTaskId = "parent"),
            ),
        ).single()
        assertEquals(2, node.needsYouChildCount)
    }

    // --- the same reason in all three places ---

    @Test
    fun `failed reason shows on the page, the card and the alert`() {
        val task = failed("The agent reported an error: rate limit")
        assertReasonEverywhere(task, "The agent reported an error: rate limit")
    }

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl")
    fun `server restart in Arabic`() =
        assertReasonEverywhere(blocked(), "أُعيد تشغيل الخادم بينما كان الوكيل يعمل.")

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl")
    fun `agent stopped in Arabic`() = assertReasonEverywhere(
        blocked("The agent stopped unexpectedly (exit code 3)."),
        "توقف الوكيل بشكل غير متوقع (رمز الخروج \u20663\u2069).",
    )

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl")
    fun `agent not found in Arabic`() = assertReasonEverywhere(
        blocked("Agent command not found: C:\\Tools\\dsh.exe"),
        "لم يُعثر على أمر الوكيل على الحاسوب: \u2066C:\\Tools\\dsh.exe\u2069",
    )

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl")
    fun `any other reason stays as the server sent it in Arabic`() =
        assertReasonEverywhere(blocked("The task's worktree is missing."), "The task's worktree is missing.")

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl")
    fun `the rarer known reasons are in Arabic too`() {
        assertEquals(
            "توقف الوكيل بشكل غير متوقع.",
            parseStopReason("The agent stopped unexpectedly (exit code None).").text(app),
        )
        assertEquals(
            "لم يعد الوكيل \u2066dsh\u2069 موجوداً في ملف config.yaml على الخادم.",
            parseStopReason("Agent 'dsh' is no longer in config.yaml.").text(app),
        )
        assertEquals("لم يذكر الخادم السبب.", parseStopReason(null).text(app))
    }

    @Test
    fun `known reasons read well in English`() {
        assertEquals(
            "The agent stopped unexpectedly (exit code 3).",
            parseStopReason("The agent stopped unexpectedly (exit code 3).").text(app),
        )
        assertEquals(
            "The agent stopped unexpectedly.",
            parseStopReason("The agent stopped unexpectedly (exit code None).").text(app),
        )
        assertEquals(
            "The agent's command was not found on the PC: dsh",
            parseStopReason("Agent command not found: dsh").text(app),
        )
        assertEquals("The server gave no reason.", parseStopReason("  ").text(app))
    }

    @Test
    fun `only stopped and failed tasks have a reason, never an old report`() {
        assertNull(blocked().copy(state = TaskState.NEEDS_YOU).stopReason())
        assertNull(failed("Report").copy(state = TaskState.DONE).stopReason())
        assertEquals(
            TaskStopReason.Known(R.string.task_reason_unknown),
            blocked().copy(needsYouReason = null, summary = "I changed three files.").stopReason(),
        )
    }

    @Test
    fun `a long reason is one short line on the card and in the alert`() {
        val preview = ("git worktree failed:\n  fatal: " + "x".repeat(500)).asReasonPreview()
        assertTrue(preview.startsWith("git worktree failed: fatal: xxx"))
        assertEquals(160, preview.length)
        assertTrue(preview.endsWith("…"))
    }

    // --- helpers ---

    private lateinit var detailViewModel: TaskDetailViewModel

    private fun blocked(reason: String = "Server restarted while the agent was working.") = Task(
        id = "tsk_1",
        title = "Fix login",
        state = TaskState.BLOCKED,
        agent = "dsh",
        repo = "rafiq",
        branch = "rafiq/tsk_1",
        createdAt = "2026-12-24T09:00:00Z",
        updatedAt = "2026-12-24T09:30:00Z",
        needsYouReason = reason,
    )

    private fun failed(summary: String) =
        blocked().copy(state = TaskState.FAILED, needsYouReason = null, summary = summary)

    private fun put(vararg tasks: Task) = runBlocking {
        tasks.forEach { backend.upsertTaskAndEmit(it, EventKinds.TASK_CREATED) }
        sync.refresh()
    }

    private fun createDetailViewModel(agentApi: AgentApi? = null) {
        val recording = object : AgentApi by api {
            override suspend fun sendToTask(taskId: String, text: String) {
                sent += text
                api.sendToTask(taskId, text)
            }
        }
        detailViewModel = TaskDetailViewModel(
            taskId = "tsk_1",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = agentApi ?: recording,
            syncRepository = sync,
            computeDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun showDetail(task: Task, agentApi: AgentApi? = null, onOpenDiff: (String) -> Unit = {}) {
        put(task)
        createDetailViewModel(agentApi)
        compose.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = detailViewModel,
                    onBack = {},
                    onOpenDiff = onOpenDiff,
                    onOpenApprovals = {},
                )
            }
        }
        waitFor("task_detail_blocked_reason")
    }

    private fun createTasksViewModel() = TasksViewModel(
        tasksRepository = TasksRepository(database.taskDao()),
        approvalsRepository = ApprovalsRepository(database.approvalDao()),
        syncRepository = sync,
        agentApi = api,
    )

    private fun showTasks(firstId: String): TasksViewModel {
        val viewModel = createTasksViewModel()
        compose.setContent { RafiqTheme { TasksScreen(viewModel = viewModel, onTaskClick = {}) } }
        waitFor("task_card_$firstId")
        return viewModel
    }

    /** The page and the card are drawn one after the other, because a test has one window. */
    private fun assertReasonEverywhere(task: Task, expected: String) {
        val showPage = mutableStateOf(false)
        put(task)
        createDetailViewModel()
        val list = createTasksViewModel()
        compose.setContent {
            RafiqTheme {
                if (showPage.value) {
                    TaskDetailScreen(
                        viewModel = detailViewModel,
                        onBack = {},
                        onOpenDiff = {},
                        onOpenApprovals = {},
                    )
                } else {
                    TasksScreen(viewModel = list, onTaskClick = {})
                }
            }
        }
        waitFor("task_card_${task.id}")
        compose.onNodeWithTag("tasks_list").performScrollToNode(hasTestTag("task_card_${task.id}"))
        compose.onNodeWithTag("task_stop_reason_${task.id}", useUnmergedTree = true)
            .assertTextEquals(expected)

        showPage.value = true
        waitFor("task_detail_blocked_reason")
        compose.onNodeWithText(expected).assertIsDisplayed()

        assertEquals("${task.title}\n$expected", alertText(task))
    }

    private fun alertText(task: Task): String {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val event = Event(
            seq = 900,
            id = "evt_900",
            ts = task.updatedAt,
            kind = EventKinds.TASK_UPDATED,
            taskId = task.id,
            data = buildJsonObject { put("task", RafiqJson.encodeToJsonElement(task)) },
        )
        val posted = runBlocking { RafiqNotifier(app, RafiqLog()).notifyForEvents(listOf(event)) }
        val manager = app.getSystemService(NotificationManager::class.java)
        return shadowOf(manager).getNotification(posted.single())
            .extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    }

    private fun waitFor(tag: String) = compose.waitUntil(timeoutMillis = 5_000L) {
        ShadowLooper.idleMainLooper()
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitGone(tag: String) = compose.waitUntil(timeoutMillis = 5_000L) {
        ShadowLooper.idleMainLooper()
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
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
