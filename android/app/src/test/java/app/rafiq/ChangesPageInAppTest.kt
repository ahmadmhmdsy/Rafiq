package app.rafiq

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.di.AppContainer
import app.rafiq.domain.SessionMonitor
import app.rafiq.ui.RafiqApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant

/** 091-06: from a task to its changes and back, in the whole app with the debug fake server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class ChangesPageInAppTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<RafiqApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        container = app.container
        // Robolectric has no Android Keystore, so the stored session is replaced by a paired one.
        SessionMonitor::class.java.getDeclaredField("delegate").apply {
            isAccessible = true
            set(container.sessionMonitor, PairedSession)
        }
        runBlocking {
            container.settingsRepository.setUseFakeServer(true)
            container.settingsRepository.setLastSeq(0L)
            container.fakeBackend.clearAll()
        }
    }

    @After
    fun tearDown() {
        container.syncRepository.stop()
        runBlocking {
            container.settingsRepository.setUseFakeServer(false)
            container.settingsRepository.setLastSeq(0L)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `on a tablet Reply on the changes puts the cursor in the reply field`() {
        openChanges(TaskState.NEEDS_YOU)
        compose.onNodeWithTag("task_diff_reply_button").performClick()
        waitFor("task_detail_reply_input")
        compose.onNodeWithTag("task_detail_reply_input").assertIsFocused()
        // Still the two-pane page.
        compose.onNodeWithTag("task_card_tsk_1").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `on a tablet Reply works for a done task`() {
        openChanges(TaskState.DONE)
        compose.onNodeWithTag("task_diff_reply_button").performClick()
        waitFor("task_detail_reply_input")
        compose.onNodeWithTag("task_detail_reply_input").assertIsFocused()
    }

    @Test
    fun `on a phone Reply on the changes puts the cursor in the reply field`() {
        openChanges(TaskState.NEEDS_YOU)
        compose.onNodeWithTag("task_diff_reply_button").performClick()
        waitFor("task_detail_reply_input")
        compose.onNodeWithTag("task_detail_reply_input").assertIsFocused()
    }

    @Test
    fun `Reply to a working task opens its reply field with the cursor in it`() {
        openChanges(TaskState.WORKING)
        compose.onNodeWithTag("task_diff_reply_button").performClick()
        waitFor("task_detail_reply_input")
        compose.onNodeWithTag("task_detail_reply_input").assertIsFocused()
    }

    @Test
    fun `the changes of a waiting task offer Reply and Mark done`() {
        openChanges(TaskState.NEEDS_YOU)
        compose.onNodeWithTag("task_diff_reply_button").assertIsDisplayed()
        compose.onNodeWithTag("task_diff_mark_done_button").assertIsDisplayed()
    }

    @Test
    fun `the changes of a done task offer only Reply`() {
        openChanges(TaskState.DONE)
        waitGone("task_diff_mark_done_button")
        compose.onNodeWithTag("task_diff_reply_button").assertIsDisplayed()
    }

    @Test
    fun `the changes of a working task offer only Reply`() {
        openChanges(TaskState.WORKING)
        waitGone("task_diff_mark_done_button")
        compose.onNodeWithTag("task_diff_reply_button").assertIsDisplayed()
    }

    @Test
    fun `the changes of a cancelled task can only be read`() {
        openChanges(TaskState.CANCELLED)
        waitGone("task_diff_mark_done_button")
        waitGone("task_diff_reply_button")
    }

    private fun openChanges(state: TaskState) {
        runBlocking {
            container.fakeBackend.upsertTaskAndEmit(
                Task(
                    id = "tsk_1",
                    title = "Fix login",
                    state = state,
                    agent = "dsh",
                    repo = "rafiq",
                    branch = "rafiq/tsk_1",
                    createdAt = "2026-12-24T09:00:00Z",
                    updatedAt = Instant.now().toString(),
                ),
            )
            container.syncRepository.refresh()
        }
        compose.setContent { RafiqApp(container = container) }
        if (state == TaskState.CANCELLED) {
            // Cancelled tasks are folded away at the end of the list.
            waitFor("tasks_section_cancelled")
            compose.onNodeWithTag("tasks_section_cancelled").performClick()
        }
        waitFor("task_card_tsk_1")
        compose.onNodeWithTag("task_card_tsk_1").performClick()
        waitFor("task_detail_view_changes_button")
        compose.onNodeWithTag("task_detail_view_changes_button").performClick()
        waitFor("task_diff_screen")
        // The task's page has left the screen.
        waitGone("task_detail_screen")
    }

    private fun waitFor(tag: String) = waitUntilShown(tag, shown = true)

    private fun waitGone(tag: String) = waitUntilShown(tag, shown = false)

    private fun waitUntilShown(tag: String, shown: Boolean) {
        compose.waitUntil(timeoutMillis = 10_000L) {
            ShadowLooper.idleMainLooper()
            compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() == shown
        }
        compose.waitForIdle()
    }

    private object PairedSession : SessionStore {
        private val session = Session(
            baseUrl = "http://127.0.0.1:7432",
            serverId = "srv_fake",
            serverName = "dev-workstation",
            deviceId = "dev_android_1",
            token = "tok_test",
        )

        override suspend fun load(): Session = session
        override suspend fun save(session: Session) = Unit
        override suspend fun clear() = Unit
    }
}
