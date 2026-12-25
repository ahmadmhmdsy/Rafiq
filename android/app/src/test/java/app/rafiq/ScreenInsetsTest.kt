package app.rafiq

import android.Manifest
import android.app.Application
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.domain.SessionMonitor
import app.rafiq.ui.RafiqApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The whole app under a status bar, a navigation bar and a keyboard. One dp is one pixel here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-mdpi")
class ScreenInsetsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var view: View

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>() as RafiqApplication
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // The real store needs the phone's own key store, which a test on a computer doesn't have.
        SessionMonitor::class.java.getDeclaredField("delegate").apply {
            isAccessible = true
            set(app.container.sessionMonitor, PairedStore)
        }
        runBlocking {
            app.container.settingsRepository.setUseFakeServer(true)
            // The settings outlive a test, the database doesn't: read the sample from its start.
            app.container.settingsRepository.setLastSeq(0L)
        }
        composeTestRule.setContent {
            view = LocalView.current
            RafiqApp(container = app.container)
        }
        await("nav_tab_tasks")
    }

    @Test
    fun `an inner screen leaves room for the status bar once`() {
        await("task_card_task_2")
        composeTestRule.onNodeWithTag("task_card_task_2").performClick()
        await("task_detail_back_button")
        showBars(keyboard = 0)

        // The test has no network, so the offline strip can stand between the bar and the screen.
        val strip = composeTestRule.onAllNodes(hasTestTag("offline_banner")).fetchSemanticsNodes().firstOrNull()
        val start = strip?.boundsInRoot?.bottom ?: STATUS_BAR.toFloat()
        val back = bounds("task_detail_back_button")
        assertTrue("under the status bar: $back, starts at $start", back.top >= start && start >= STATUS_BAR)
        assertTrue("status bar counted twice: $back, starts at $start", back.bottom <= start + TOP_BAR)
    }

    @Test
    fun `the reply field on the task page sits right on the keyboard`() {
        await("task_card_task_2")
        composeTestRule.onNodeWithTag("task_card_task_2").performClick()
        await("task_detail_reply_input")
        showBars(keyboard = KEYBOARD)

        assertSitsOnKeyboard(bounds("task_detail_reply_input"))
    }

    @Test
    fun `the message field in chat sits right on the keyboard`() {
        composeTestRule.onNodeWithTag("nav_tab_chat").performClick()
        await("chat_input")
        showBars(keyboard = KEYBOARD)

        assertSitsOnKeyboard(bounds("chat_input"))
    }

    private fun assertSitsOnKeyboard(field: Rect) {
        val keyboardTop = view.height - KEYBOARD
        assertTrue("behind the keyboard: $field, keyboard at $keyboardTop", field.bottom <= keyboardTop)
        assertTrue("a gap above the keyboard: $field, keyboard at $keyboardTop", field.bottom >= keyboardTop - 40)
    }

    private fun showBars(keyboard: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, STATUS_BAR, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, NAVIGATION_BAR))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
            .setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0)
            .build()
        composeTestRule.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, insets) }
        composeTestRule.waitForIdle()
    }

    private fun bounds(tag: String): Rect =
        composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun await(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()
    }

    private object PairedStore : SessionStore {
        private var session: Session? = Session(
            baseUrl = "https://rafiq.home.arpa",
            serverId = "srv_fake",
            serverName = "home",
            deviceId = "dev_1",
            token = "tok_test",
        )

        override suspend fun load(): Session? = session
        override suspend fun save(session: Session) {
            this.session = session
        }

        override suspend fun clear() {
            session = null
        }
    }

    private companion object {
        const val STATUS_BAR = 100
        const val NAVIGATION_BAR = 48
        const val KEYBOARD = 300
        const val TOP_BAR = 64
    }
}
