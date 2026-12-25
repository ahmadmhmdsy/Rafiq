package app.rafiq

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.DiffFile
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.core.contracts.TaskFileContent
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
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.screens.ApprovalsScreen
import app.rafiq.ui.screens.ApprovalsViewModel
import app.rafiq.ui.screens.TaskDiffScreen
import app.rafiq.ui.screens.TaskDiffViewModel
import app.rafiq.ui.screens.TaskFileViewerScreen
import app.rafiq.ui.screens.TaskFileViewerViewModel
import app.rafiq.ui.screens.TasksScreen
import app.rafiq.ui.screens.TasksViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.IOException

/** Counted texts, error texts and code colors, on the real screens in Arabic and English. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = ArabicScreensTest.ARABIC)
class ArabicScreensTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var view: View
    private val settings = InMemorySettings()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        database.close()
    }

    // --- Counted texts ---

    @Test
    fun `Arabic counts use the right form of the noun`() {
        assertCounts(
            "task_diff_summary_files",
            "لم يتغيّر أي ملف",
            "تغيّر ملف واحد",
            "تغيّر ملفان",
            "تغيّرت 3 ملفات",
            "تغيّر 11 ملفاً",
            "تغيّر 100 ملف",
        )
        assertCounts(
            "tasks_sub_agents_count",
            "لا وكلاء فرعيين",
            "وكيل فرعي واحد",
            "وكيلان فرعيان",
            "3 وكلاء فرعيين",
            "11 وكيلاً فرعياً",
            "100 وكيل فرعي",
        )
        assertCounts(
            "approvals_new_pill",
            "لا موافقات جديدة",
            "موافقة جديدة",
            "موافقتان جديدتان",
            "3 موافقات جديدة",
            "11 موافقة جديدة",
            "100 موافقة جديدة",
        )
        assertCounts(
            "approval_expires_in_min",
            "يُرفض تلقائياً خلال أقل من دقيقة",
            "يُرفض تلقائياً خلال دقيقة",
            "يُرفض تلقائياً خلال دقيقتين",
            "يُرفض تلقائياً خلال 3 دقائق",
            "يُرفض تلقائياً خلال 11 دقيقة",
            "يُرفض تلقائياً خلال 100 دقيقة",
        )
        assertCounts(
            "relative_time_minutes_ago",
            "الآن",
            "منذ دقيقة",
            "منذ دقيقتين",
            "منذ 3 دقائق",
            "منذ 11 دقيقة",
            "منذ 100 دقيقة",
        )
        assertCounts(
            "tasks_summary_needs_you",
            "لا شيء بانتظارك",
            "مهمة تنتظرك",
            "مهمتان تنتظرانك",
            "3 مهام تنتظرك",
            "11 مهمة تنتظرك",
            "100 مهمة تنتظرك",
        )
    }

    @Test
    @Config(qualifiers = ENGLISH)
    fun `English counts tell one from many`() {
        assertCounts(
            "task_diff_summary_files",
            "0 files changed",
            "1 file changed",
            "2 files changed",
            "3 files changed",
            "11 files changed",
            "100 files changed",
        )
        assertCounts(
            "tasks_summary_needs_you",
            "0 need you",
            "1 needs you",
            "2 need you",
            "3 need you",
            "11 need you",
            "100 need you",
        )
    }

    private fun assertCounts(name: String, vararg expected: String) {
        val id = context.resources.getIdentifier(name, "plurals", context.packageName)
        assertTrue("$name has no plural forms", id != 0)
        val actual = listOf(0, 1, 2, 3, 11, 100).map { count ->
            context.resources.getQuantityString(id, count, count).withLatinDigits()
        }
        assertEquals(name, expected.toList(), actual)
    }

    // --- Errors ---

    @Test
    fun `a failed change list says so in Arabic and keeps the detail`() {
        val failing = object : AgentApi by api {
            override suspend fun diff(taskId: String): TaskDiff = throw IOException(DETAIL)
        }
        val viewModel = TaskDiffViewModel("task_1", failing, computeDispatcher = Dispatchers.Unconfined)
        show {
            TaskDiffScreen(
                viewModel = viewModel,
                onBack = {},
                onReply = {},
                onMarkedDone = {},
            )
        }
        awaitError("تعذّر تحميل فروقات المهمة.")
    }

    @Test
    fun `a failed file says so in Arabic and keeps the detail`() {
        val failing = object : AgentApi by api {
            override suspend fun taskFile(taskId: String, path: String): TaskFileContent = throw IOException(DETAIL)
        }
        val viewModel = TaskFileViewerViewModel(
            taskId = "task_1",
            rawPath = "PLAN.md",
            agentApi = failing,
            ioDispatcher = Dispatchers.Unconfined,
            computeDispatcher = Dispatchers.Unconfined,
        )
        show { TaskFileViewerScreen(viewModel = viewModel, onBack = {}) }
        awaitError("تعذّر تحميل معاينة الملف.")
    }

    @Test
    fun `a decision that did not go through says so in Arabic and keeps the detail`() {
        val failing = object : AgentApi by api {
            override suspend fun decide(
                approvalId: String,
                decision: Decision,
                clientDecisionId: String,
            ): Approval = throw IOException(DETAIL)
        }
        val viewModel = approvalsViewModel(failing)
        show { ApprovalsScreen(viewModel = viewModel) }
        viewModel.refresh()
        await("approval_deny_appr_1")
        composeTestRule.onNodeWithTag("approval_deny_appr_1").performClick()
        awaitError("تعذّر إرسال قرارك.")
    }

    private fun awaitError(sentence: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodes(hasText(DETAIL, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(DETAIL, substring = true).assertExists()
        composeTestRule.onNodeWithText(sentence, substring = true).assertExists()
    }

    // --- Code text ---

    @Test
    fun `code text keeps the color it is given`() {
        show {
            LtrMonoText(text = "+12", style = RafiqTheme.tokens.codeTextStyle.copy(color = Color.Magenta))
        }
        val results = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText("+12").fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        assertEquals(Color.Magenta, results.single().layoutInput.style.color)
    }

    // --- Pictures of the screens, in build/reports/screens ---

    @Test
    fun `Tasks, Changes and Approvals draw in Arabic`() = takePictures("ar")

    @Test
    @Config(qualifiers = ENGLISH)
    fun `Tasks, Changes and Approvals draw in English`() = takePictures("en")

    private fun takePictures(language: String) {
        backend.diffs["task_1"] = TaskDiff(
            taskId = "task_1",
            files = listOf(
                DiffFile("server/auth.py", "modified", 2, 1, "@@ -1,2 +1,3 @@\n import jwt\n-old = 1\n+new = 2\n+more = 3"),
                DiffFile("docs/plan.md", "added", 1, 0, "@@ -0,0 +1 @@\n+# Plan"),
            ),
            truncated = false,
        )
        val tasks = TasksViewModel(
            tasksRepository = TasksRepository(database.taskDao()),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            syncRepository = syncRepository(api),
            agentApi = api,
        )
        val approvals = approvalsViewModel(api)
        val changes = TaskDiffViewModel("task_1", api, computeDispatcher = Dispatchers.Unconfined)
        val screen = MutableStateFlow("tasks")
        show {
            when (screen.collectAsState().value) {
                "tasks" -> TasksScreen(viewModel = tasks, onTaskClick = {})
                "approvals" -> ApprovalsScreen(viewModel = approvals)
                else -> TaskDiffScreen(viewModel = changes, onBack = {}, onReply = {}, onMarkedDone = {})
            }
        }
        await("task_card_task_2")
        assertFits("tasks_summary_needs_you_chip")
        assertFits("tasks_summary_working_chip")
        takePicture("tasks-$language")

        screen.value = "approvals"
        await("approval_deny_appr_1")
        takePicture("approvals-$language")

        screen.value = "changes"
        await("task_diff_reply_button")
        takePicture("changes-$language")
    }

    /** On one line, whole, and inside the screen. */
    private fun assertFits(tag: String) {
        composeTestRule.onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
        val text = composeTestRule
            .onNode(
                hasAnyAncestor(hasTestTag(tag)).and(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)),
                useUnmergedTree = true,
            )
            .fetchSemanticsNode()
        val layout = mutableListOf<TextLayoutResult>()
        text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        assertEquals("$tag wraps", 1, layout.single().lineCount)
        assertTrue("$tag is cut", with(layout.single()) { getLineRight(0) - getLineLeft(0) <= size.width + 1 })
        assertTrue("$tag leaves the screen", text.boundsInRoot.left >= 0f && text.boundsInRoot.right <= view.width)
    }

    private fun takePicture(name: String) {
        composeTestRule.waitForIdle()
        composeTestRule.runOnUiThread {
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(picture))
            val folder = File("build/reports/screens").apply { mkdirs() }
            File(folder, "$name.png").outputStream().use {
                assertTrue(picture.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            val colors = (0 until picture.height step 7).map { picture.getPixel(picture.width / 2, it) }.toSet()
            assertTrue("$name is blank", colors.size > 1)
        }
    }

    // --- Helpers ---

    private fun syncRepository(agentApi: AgentApi) = SyncRepository(
        database = database,
        settingsRepository = settings,
        agentApi = agentApi,
        eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun approvalsViewModel(agentApi: AgentApi) = ApprovalsViewModel(
        approvalsRepository = ApprovalsRepository(database.approvalDao()),
        tasksRepository = TasksRepository(database.taskDao()),
        settingsRepository = settings,
        agentApi = agentApi,
        syncRepository = syncRepository(agentApi),
    )

    private fun show(content: @Composable () -> Unit) {
        val arabic = context.resources.configuration.locales[0].language == "ar"
        composeTestRule.setContent {
            view = LocalView.current
            RafiqTheme {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    content()
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun await(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun String.withLatinDigits(): String =
        map { if (it in '\u0660'..'\u0669') '0' + (it - '\u0660') else it }.joinToString("")

    private class InMemorySettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings(confirmBeforeApprove = false))
        override val settings: Flow<AppSettings> = flow.asStateFlow()
        override suspend fun getLastSeq(): Long = flow.value.lastSeq
        override suspend fun setLastSeq(seq: Long) {
            flow.value = flow.value.copy(lastSeq = seq)
        }
        override suspend fun setThemePreset(preset: ThemePreset) = Unit
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = Unit
        override suspend fun setPushMode(mode: PushMode) = Unit
        override suspend fun setUseFakeServer(enabled: Boolean) = Unit
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = Unit
    }

    companion object {
        const val ARABIC = "ar-ldrtl-w411dp-h891dp-xhdpi"
        const val ENGLISH = "en-ldltr-w411dp-h891dp-xhdpi"
        private const val DETAIL = "connect timed out"
    }
}
