package app.rafiq

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import app.rafiq.data.repository.TaskEventsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.TaskDetailScreen
import app.rafiq.ui.screens.TaskDetailViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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

/** 091-06: the task page offers "View changes" in every state once the task has a branch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TaskChangesTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var sync: SyncRepository
    private var openedDiff: String? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
        sync = SyncRepository(
            database = database,
            settingsRepository = FixedSettings(),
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

    @Test
    fun `a done task opens its changes and can still be answered`() {
        show(task(TaskState.DONE))
        compose.onNodeWithTag("task_detail_reply_input").assertIsDisplayed()
        assertOpensChanges()
    }

    @Test
    fun `a cancelled task opens its changes and has no reply field`() {
        show(task(TaskState.CANCELLED))
        // The server refuses any message to it.
        compose.onNodeWithTag("task_detail_reply_input").assertDoesNotExist()
        assertOpensChanges()
    }

    @Test
    fun `a failed task opens its changes`() {
        show(task(TaskState.FAILED).copy(summary = "boom"))
        assertOpensChanges()
    }

    @Test
    fun `a stopped task opens its changes`() {
        show(task(TaskState.BLOCKED).copy(needsYouReason = "The agent stopped."))
        assertOpensChanges()
    }

    @Test
    fun `a working task opens its changes and can still be cancelled`() {
        show(task(TaskState.WORKING))
        compose.onNodeWithTag("task_detail_cancel_button").assertIsDisplayed()
        assertOpensChanges()
    }

    @Test
    fun `a task queued for the first time offers only cancel`() {
        show(task(TaskState.WORKING), task(TaskState.WORKING).copy(summary = "Queued"))
        compose.onNodeWithTag("task_detail_cancel_button").assertIsDisplayed()
        compose.onNodeWithTag("task_detail_view_changes_button").assertDoesNotExist()
    }

    @Test
    fun `a task queued again after some work opens its changes`() {
        show(
            task(TaskState.WORKING),
            task(TaskState.NEEDS_YOU),
            task(TaskState.WORKING).copy(summary = "Queued"),
        )
        waitFor("task_detail_view_changes_button")
        assertOpensChanges()
    }

    @Test
    fun `a task that never got its branch has no changes to open`() {
        show(task(TaskState.CANCELLED).copy(branch = null))
        compose.onNodeWithTag("task_detail_view_changes_button").assertDoesNotExist()
    }

    private fun assertOpensChanges() {
        compose.onNodeWithTag("task_detail_view_changes_button").assertIsDisplayed().performClick()
        assertEquals("tsk_1", openedDiff)
    }

    private fun task(state: TaskState) = Task(
        id = "tsk_1",
        title = "Fix login",
        state = state,
        agent = "dsh",
        repo = "rafiq",
        branch = "rafiq/tsk_1",
        createdAt = "2026-12-24T09:00:00Z",
        updatedAt = "2026-12-24T09:30:00Z",
    )

    /** [steps] is the task's history as the server sent it; the last one is how it stands now. */
    private fun show(vararg steps: Task) {
        runBlocking {
            steps.forEachIndexed { index, step ->
                backend.upsertTaskAndEmit(
                    step,
                    if (index == 0) EventKinds.TASK_CREATED else EventKinds.TASK_UPDATED,
                )
            }
            sync.refresh()
        }
        val viewModel = TaskDetailViewModel(
            taskId = "tsk_1",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = api,
            syncRepository = sync,
            computeDispatcher = Dispatchers.Unconfined,
        )
        compose.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = viewModel,
                    onBack = {},
                    onOpenDiff = { openedDiff = it },
                    onOpenApprovals = {},
                )
            }
        }
        waitFor("task_detail_timeline")
    }

    private fun waitFor(tag: String) {
        compose.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private class FixedSettings : SettingsRepository {
        private var lastSeq = 0L
        override val settings: Flow<AppSettings> = flowOf(AppSettings())
        override suspend fun getLastSeq(): Long = lastSeq
        override suspend fun setLastSeq(seq: Long) {
            lastSeq = seq
        }
        override suspend fun setThemePreset(preset: ThemePreset) = Unit
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = Unit
        override suspend fun setPushMode(mode: PushMode) = Unit
        override suspend fun setUseFakeServer(enabled: Boolean) = Unit
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = Unit
    }
}
