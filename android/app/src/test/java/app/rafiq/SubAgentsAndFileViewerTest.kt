package app.rafiq

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.ArtifactKind
import app.rafiq.core.contracts.DiffFile
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.fake.FakeScenario
import app.rafiq.data.fake.FakeScenarioRunner
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.TaskFileUtils
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.TaskDiffScreen
import app.rafiq.ui.screens.TaskDiffViewModel
import app.rafiq.ui.screens.TaskFileViewerScreen
import app.rafiq.ui.screens.TaskFileViewerViewModel
import app.rafiq.ui.screens.TaskTimelineMapper
import app.rafiq.ui.screens.TasksScreen
import app.rafiq.ui.screens.TasksViewModel
import app.rafiq.ui.screens.TimelineItem
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
class SubAgentsAndFileViewerTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var syncRepository: SyncRepository
    private lateinit var settings: InMemorySettings
    private val fixedNow: Instant = Instant.parse("2026-12-18T10:00:00Z")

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
    }

    @After
    fun tearDown() {
        syncRepository.stop()
        database.close()
    }

    @Test
    fun `TaskFileUtils validates safe paths and classifies kinds safely`() {
        assertEquals("docs/PLAN.md", TaskFileUtils.validateSafeRelativePath("docs/PLAN.md"))
        assertEquals("src/auth/AuthService.kt", TaskFileUtils.validateSafeRelativePath(" src/auth/AuthService.kt "))
        assertNull(TaskFileUtils.validateSafeRelativePath(""))
        assertNull(TaskFileUtils.validateSafeRelativePath("/etc/passwd"))
        assertNull(TaskFileUtils.validateSafeRelativePath("../secret.txt"))
        assertNull(TaskFileUtils.validateSafeRelativePath("docs/../../secret.txt"))
        assertNull(TaskFileUtils.validateSafeRelativePath("docs\\secret.txt"))
        assertNull(TaskFileUtils.validateSafeRelativePath("docs/foo\u0000.md"))
        assertNull(TaskFileUtils.validateSafeRelativePath("https://example.com/a.md"))
        assertNull(TaskFileUtils.validateSafeRelativePath("docs/./a.md"))

        assertEquals(ArtifactKind.MARKDOWN, TaskFileUtils.inferKind("docs/SPEC.md"))
        assertEquals(ArtifactKind.CODE, TaskFileUtils.inferKind("src/Main.kt"))
        assertEquals(ArtifactKind.IMAGE, TaskFileUtils.inferKind("docs/auth-flow.png"))
        assertEquals(ArtifactKind.BINARY, TaskFileUtils.inferKind("build/app.apk"))

        assertTrue(TaskFileUtils.isRenderableRasterImage("docs/auth-flow.png", "image/png"))
        assertFalse(TaskFileUtils.isRenderableRasterImage("docs/diagram.svg", "image/svg+xml"))
        assertFalse(TaskFileUtils.isRenderableRasterImage("docs/diagram.png", "image/svg+xml"))
    }

    @Test
    fun `TaskTimelineMapper maps task_artifact and rejects traversal paths`() {
        val valid = Event(
            seq = 1,
            id = "ev_1",
            ts = "2026-12-18T10:00:00Z",
            kind = EventKinds.TASK_ARTIFACT,
            taskId = "ma_parent",
            data = buildJsonObject {
                put("path", "docs/PLAN.md")
                put("title", "Architecture plan")
                put("kind", "markdown")
                put("mime_type", "text/markdown")
                put("size_bytes", 1024L)
                put("agent", "architect")
            },
        )
        val malicious = Event(
            seq = 2,
            id = "ev_2",
            ts = "2026-12-18T10:00:01Z",
            kind = EventKinds.TASK_ARTIFACT,
            taskId = "ma_parent",
            data = buildJsonObject {
                put("path", "../etc/passwd")
                put("kind", "code")
            },
        )

        val items = TaskTimelineMapper.map(
            events = listOf(valid, malicious),
            approvalsById = emptyMap(),
            pendingReplies = emptyList(),
        )

        assertEquals(1, items.size)
        val chip = items.single() as TimelineItem.ArtifactChip
        assertEquals("docs/PLAN.md", chip.path)
        assertEquals("Architecture plan", chip.title)
        assertEquals(ArtifactKind.MARKDOWN, chip.kind)
        assertEquals("architect", chip.agent)
    }

    @Test
    fun `groupTasksIntoTree nests children preserves orphans and counts waiting children`() {
        val parent = Task(
            id = "parent",
            title = "Refactor Auth Flow",
            state = TaskState.WORKING,
            agent = "claude-code",
            createdAt = "2026-12-18T09:00:00Z",
            updatedAt = "2026-12-18T09:30:00Z",
        )
        val childDone = Task(
            id = "child_1",
            title = "Design token refresh",
            state = TaskState.DONE,
            agent = "claude-code",
            createdAt = "2026-12-18T09:05:00Z",
            updatedAt = "2026-12-18T09:20:00Z",
            parentTaskId = "parent",
            agentRole = "architect",
        )
        val childNeedsYou = Task(
            id = "child_2",
            title = "Fix clock skew test",
            state = TaskState.NEEDS_YOU,
            agent = "dsh",
            createdAt = "2026-12-18T09:10:00Z",
            updatedAt = "2026-12-18T09:25:00Z",
            parentTaskId = "parent",
            agentRole = "test-runner",
        )
        val orphan = Task(
            id = "orphan",
            title = "Orphan child",
            state = TaskState.WORKING,
            agent = "dsh",
            createdAt = "2026-12-18T09:15:00Z",
            updatedAt = "2026-12-18T09:15:00Z",
            parentTaskId = "missing_parent",
            agentRole = "worker",
        )

        val tree = TasksViewModel.groupTasksIntoTree(listOf(parent, childDone, childNeedsYou, orphan))

        assertEquals(2, tree.size)
        val parentNode = tree.first { it.parent.id == "parent" }
        assertEquals(listOf("child_1", "child_2"), parentNode.children.map { it.id })
        assertEquals(1, parentNode.needsYouChildCount)
        assertEquals(0, parentNode.activeChildCount)

        val orphanNode = tree.first { it.parent.id == "orphan" }
        assertTrue(orphanNode.children.isEmpty())
    }

    @Test
    fun `Room migration 1 to 2 preserves existing tasks and adds sub-agent columns and index`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_${System.nanoTime()}.db"
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `tasks` (" +
                            "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `state` TEXT NOT NULL, " +
                            "`agent` TEXT NOT NULL, `repo` TEXT, `branch` TEXT, " +
                            "`createdAt` TEXT NOT NULL, `updatedAt` TEXT NOT NULL, " +
                            "`needsYouReason` TEXT, `summary` TEXT, `costUsd` REAL NOT NULL, " +
                            "`lastEventSeq` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_tasks_state_updatedAt` " +
                            "ON `tasks` (`state`, `updatedAt`)",
                    )
                    db.execSQL(
                        "INSERT INTO `tasks` (`id`, `title`, `state`, `agent`, `repo`, `branch`, " +
                            "`createdAt`, `updatedAt`, `needsYouReason`, `summary`, `costUsd`, `lastEventSeq`) " +
                            "VALUES ('t1', 'Existing Task', 'working', 'dsh', '~/repo', 'main', " +
                            "'2026-12-17T00:00:00Z', '2026-12-17T01:00:00Z', NULL, 'ok', 0.25, 7)",
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            RafiqDatabase.MIGRATION_1_2.migrate(db)

            db.query("SELECT id, title, parentTaskId, agentRole FROM tasks WHERE id = 't1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("t1", cursor.getString(0))
                assertEquals("Existing Task", cursor.getString(1))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
            }

            var hasParentIndex = false
            db.query("PRAGMA index_list('tasks')").use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == "index_tasks_parentTaskId") {
                        hasParentIndex = true
                    }
                }
            }
            assertTrue("Expected index_tasks_parentTaskId after migration", hasParentIndex)
        } finally {
            db.close()
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `MULTI_AGENT_ARTIFACTS scenario seeds parent sub-agents artifacts and valid PNG`() = runBlocking {
        val runner = FakeScenarioRunner(
            backend = backend,
            syncRepository = syncRepository,
            settingsRepository = settings,
            log = RafiqLog(),
            dispatcher = Dispatchers.Unconfined,
            stepDelayMs = 0L,
        )

        runner.run(FakeScenario.MULTI_AGENT_ARTIFACTS)

        val tasks = api.tasks()
        assertNotNull(tasks.firstOrNull { it.id == "ma_parent" })
        val children = tasks.filter { it.parentTaskId == "ma_parent" }
        assertEquals(2, children.size)
        assertTrue(children.any { it.agentRole == "architect" && it.state == TaskState.DONE })
        assertTrue(children.any { it.agentRole == "test-runner" && it.state == TaskState.NEEDS_YOU })

        val artifacts = api.taskArtifacts("ma_parent")
        val paths = artifacts.map { it.path }.toSet()
        assertTrue(paths.contains("docs/PLAN.md"))
        assertTrue(paths.contains("docs/SPEC.md"))
        assertTrue(paths.contains("docs/auth-flow.png"))
        assertTrue(paths.contains("src/auth/AuthService.kt"))

        val spec = api.taskFile("ma_parent", "docs/SPEC.md")
        assertEquals(ArtifactKind.MARKDOWN, spec.kind)
        assertNotNull(spec.content)
        assertTrue(spec.content!!.contains("المصادقة"))

        val pngBytes = api.taskFileBytes("ma_parent", "docs/auth-flow.png")
        assertTrue(pngBytes.size > 100)
        // PNG magic signature: 89 50 4E 47
        assertEquals(0x89.toByte(), pngBytes[0])
        assertEquals(0x50.toByte(), pngBytes[1])
        assertEquals(0x4E.toByte(), pngBytes[2])
        assertEquals(0x47.toByte(), pngBytes[3])
    }

    @Test
    fun `TasksScreen shows collapsed sub-agent attention pill and expands children`() {
        runBlocking {
            backend.clearAll()
            backend.upsertTaskAndEmit(
                Task(
                    id = "ma_parent",
                    title = "Refactor Auth Flow",
                    state = TaskState.WORKING,
                    agent = "claude-code",
                    createdAt = "2026-12-18T09:00:00Z",
                    updatedAt = "2026-12-18T09:30:00Z",
                ),
                EventKinds.TASK_CREATED,
            )
            backend.upsertTaskAndEmit(
                Task(
                    id = "ma_tests",
                    title = "Add auth unit tests",
                    state = TaskState.NEEDS_YOU,
                    agent = "dsh",
                    createdAt = "2026-12-18T09:10:00Z",
                    updatedAt = "2026-12-18T09:25:00Z",
                    parentTaskId = "ma_parent",
                    agentRole = "test-runner",
                ),
                EventKinds.TASK_CREATED,
            )
        }

        val viewModel = TasksViewModel(
            tasksRepository = TasksRepository(database.taskDao()),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            syncRepository = syncRepository,
            agentApi = api,
            nowProvider = { fixedNow },
        )
        var clickedId: String? = null

        composeTestRule.setContent {
            RafiqTheme {
                TasksScreen(
                    viewModel = viewModel,
                    onTaskClick = { clickedId = it },
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_sub_agents_toggle_ma_parent"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("task_sub_agents_attention_ma_parent", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_child_card_ma_tests").assertDoesNotExist()

        composeTestRule.onNodeWithTag("task_sub_agents_toggle_ma_parent").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_child_card_ma_tests"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_child_card_ma_tests").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_child_card_ma_tests").performClick()
        assertEquals("ma_tests", clickedId)
    }

    @Test
    fun `TaskFileViewerScreen toggles markdown Rendered and Raw and copies`() {
        runBlocking {
            backend.clearAll()
            backend.textFiles["t1" to "docs/SPEC.md"] = "# Auth Spec\n\nتحديث نظام المصادقة"
        }

        val vm = TaskFileViewerViewModel(
            taskId = "t1",
            rawPath = "docs/SPEC.md",
            agentApi = api,
            ioDispatcher = Dispatchers.Unconfined,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                TaskFileViewerScreen(viewModel = vm, onBack = {})
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("file_viewer_markdown_rendered"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("file_viewer_markdown_rendered").assertIsDisplayed()
        composeTestRule.onNodeWithTag("file_viewer_mode_raw").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("file_viewer_markdown_raw").assertIsDisplayed()
        composeTestRule.onNodeWithTag("file_viewer_copy_button").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `TaskFileViewerScreen keeps code viewer LTR under outer RTL and handles SVG and invalid path`() {
        runBlocking {
            backend.clearAll()
            backend.textFiles["t1" to "src/Auth.kt"] = "class Auth {\n    fun verify() = true\n}"
        }

        val codeVm = TaskFileViewerViewModel(
            taskId = "t1",
            rawPath = "src/Auth.kt",
            agentApi = api,
            ioDispatcher = Dispatchers.Unconfined,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    TaskFileViewerScreen(viewModel = codeVm, onBack = {})
                }
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("file_viewer_code_list"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNode(
            hasTestTag("file_viewer_code_list").and(
                SemanticsMatcher("code viewer stays LTR") { node ->
                    node.layoutInfo.layoutDirection == LayoutDirection.Ltr
                },
            ),
        ).assertExists()

        val svgVm = TaskFileViewerViewModel(
            taskId = "t1",
            rawPath = "docs/diagram.svg",
            agentApi = api,
            ioDispatcher = Dispatchers.Unconfined,
            computeDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(
            app.rafiq.ui.screens.FileFallbackReason.SVG,
            (svgVm.uiState.value.content as app.rafiq.ui.screens.FileViewerContentState.Fallback).reason,
        )

        val invalidVm = TaskFileViewerViewModel(
            taskId = "t1",
            rawPath = "../secret.txt",
            agentApi = api,
            ioDispatcher = Dispatchers.Unconfined,
            computeDispatcher = Dispatchers.Unconfined,
        )
        val err = invalidVm.uiState.value.content as app.rafiq.ui.screens.FileViewerContentState.Error
        assertTrue(err.invalidPath)
    }

    @Test
    fun `TaskDiffScreen shows preview button only for non-deleted files`() {
        runBlocking {
            backend.clearAll()
            backend.diffs["t_diff"] = TaskDiff(
                taskId = "t_diff",
                files = listOf(
                    DiffFile(
                        path = "src/Keep.kt",
                        status = "modified",
                        additions = 1,
                        deletions = 0,
                        patch = "@@ -1,1 +1,2 @@\n package a\n+val x = 1",
                    ),
                    DiffFile(
                        path = "src/Removed.kt",
                        status = "deleted",
                        additions = 0,
                        deletions = 1,
                        patch = "@@ -1,1 +0,0 @@\n-val gone = 1",
                    ),
                ),
            )
        }

        var previewedPath: String? = null
        val vm = TaskDiffViewModel(
            taskId = "t_diff",
            agentApi = api,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                TaskDiffScreen(
                    viewModel = vm,
                    onBack = {},
                    onReply = {},
                    onMarkedDone = {},
                    onPreviewFile = { previewedPath = it },
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("diff_file_preview_0"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("diff_file_preview_0").performClick()
        assertEquals("src/Keep.kt", previewedPath)
        composeTestRule.onNodeWithTag("diff_file_preview_1").assertDoesNotExist()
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
