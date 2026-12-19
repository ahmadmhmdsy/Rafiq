package app.rafiq

import android.content.Context
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.DiffFile
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.ui.screens.TaskDiffScreen
import app.rafiq.ui.screens.TaskDiffViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TaskDiffScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi

    @Before
    fun setUp() {
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
    }

    @Test
    fun `diff screen shows summary truncated warning statuses and expands 3000-line file lazily`() {
        val long3000LinePatch = buildString {
            append("@@ -1,2 +1,3000 @@\n")
            for (i in 1..3000) {
                append("+val generatedEntry$i = \"entry_$i\"\n")
            }
        }.trimEnd('\n')

        val veryLongPath =
            "internal/very/deeply/nested/module/subpackage/component/ReallyLongImplementationFileName.kt"

        runBlocking {
            backend.clearAll()
            backend.diffs["task_diff_1"] = TaskDiff(
                taskId = "task_diff_1",
                truncated = true,
                files = listOf(
                    DiffFile(
                        path = veryLongPath,
                        status = "added",
                        additions = 3,
                        deletions = 0,
                        patch = "@@ -0,0 +1,2 @@\n+package demo\n+class Foo",
                    ),
                    DiffFile(
                        path = "generated/BigSchema.kt",
                        status = "modified",
                        additions = 3000,
                        deletions = 0,
                        patch = long3000LinePatch,
                    ),
                ),
            )
        }

        val vm = TaskDiffViewModel(
            taskId = "task_diff_1",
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
                    modifier = Modifier.width(340.dp),
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_diff_summary"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithText("2 files changed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_diff_total_additions").assertIsDisplayed()
        composeTestRule.onNodeWithText("Diff too big, showing the first 512 KB").assertIsDisplayed()
        composeTestRule.onNodeWithText("added").assertIsDisplayed()
        composeTestRule.onNodeWithTag("diff_file_path_0", useUnmergedTree = true).assertExists()

        // 3000-line file (> 400 changed lines) starts collapsed with "Show"
        composeTestRule.onNodeWithTag("task_diff_list")
            .performScrollToNode(hasTestTag("diff_file_header_1"))
        composeTestRule.onNodeWithTag("diff_file_show_1", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("+val generatedEntry1 = \"entry_1\"").assertDoesNotExist()

        // Tap expands the 3000-line file and renders lazily (scrolls smoothly to line 2999)
        composeTestRule.onNodeWithTag("diff_file_header_1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("diff_file_show_1", useUnmergedTree = true).assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_diff_list")
            .performScrollToNode(hasText("+val generatedEntry1 = \"entry_1\""))
        composeTestRule.onNodeWithText("+val generatedEntry1 = \"entry_1\"").assertIsDisplayed()

        composeTestRule.onNodeWithTag("task_diff_list")
            .performScrollToNode(hasText("+val generatedEntry2999 = \"entry_2999\""))
        composeTestRule.onNodeWithText("+val generatedEntry2999 = \"entry_2999\"").assertIsDisplayed()
    }

    @Test
    fun `diff view stays LTR in Arabic locale and supports Reply and Mark done buttons`() {
        runBlocking {
            backend.clearAll()
            backend.upsertTaskAndEmit(
                Task(
                    id = "task_diff_2",
                    title = "تحقق من التعديلات",
                    state = TaskState.NEEDS_YOU,
                    agent = "claude-code",
                    createdAt = "2026-12-17T09:00:00Z",
                    updatedAt = "2026-12-17T09:10:00Z",
                ),
            )
            backend.diffs["task_diff_2"] = TaskDiff(
                taskId = "task_diff_2",
                truncated = false,
                files = listOf(
                    DiffFile(
                        path = "src/Main.kt",
                        status = "modified",
                        additions = 1,
                        deletions = 1,
                        patch = "@@ -4,2 +4,2 @@\n-val x = 1\n+val x = " + "z".repeat(400),
                    ),
                ),
            )
        }

        var replied = false
        var markedDone = false
        val vm = TaskDiffViewModel(
            taskId = "task_diff_2",
            agentApi = api,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    TaskDiffScreen(
                        viewModel = vm,
                        onBack = {},
                        onReply = { replied = true },
                        onMarkedDone = { markedDone = true },
                    )
                }
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_diff_list"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Verify the diff list node layout direction is Ltr despite outer Rtl
        composeTestRule.onNode(
            hasTestTag("task_diff_list").and(
                SemanticsMatcher("diff view uses LTR layout direction") { node ->
                    node.layoutInfo.layoutDirection == LayoutDirection.Ltr
                },
            ),
        ).assertExists()

        // Tap Reply button
        composeTestRule.onNodeWithTag("task_diff_reply_button").performClick()
        assertTrue(replied)

        // Tap Mark done button -> updates task state via AgentApi.markDone and triggers callback
        composeTestRule.onNodeWithTag("task_diff_mark_done_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            markedDone
        }
        runBlocking {
            assertEquals(TaskState.DONE, api.task("task_diff_2").state)
        }
    }
}
