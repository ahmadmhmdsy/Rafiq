package app.rafiq

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.rafiq.data.RafiqLog
import app.rafiq.data.push.NotificationPermission
import app.rafiq.ui.components.NotificationPermissionController
import app.rafiq.ui.components.NotificationPermissionUiState
import app.rafiq.ui.components.notificationPermissionUiState
import app.rafiq.ui.screens.NotificationPermissionCard
import app.rafiq.ui.theme.RafiqTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationPermissionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager
    private lateinit var log: RafiqLog

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        shadowOf(notificationManager).setNotificationsEnabled(true)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.getSharedPreferences("rafiq_notification_permission", Context.MODE_PRIVATE).edit().clear().commit()
        log = RafiqLog()
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        app.getSharedPreferences("rafiq_notification_permission", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `state is can ask before the first prompt and needs settings after a denial`() {
        assertEquals(
            NotificationPermissionUiState.CAN_ASK,
            notificationPermissionUiState(app, null, wasAsked = false),
        )
        assertEquals(
            NotificationPermissionUiState.NEEDS_SETTINGS,
            notificationPermissionUiState(app, null, wasAsked = true),
        )
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(
            NotificationPermissionUiState.NEEDS_SETTINGS,
            notificationPermissionUiState(activity, activity, wasAsked = true),
        )
    }

    @Test
    fun `state needs settings when permission is granted but app notifications are disabled`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notificationManager).setNotificationsEnabled(false)
        assertEquals(
            NotificationPermissionUiState.NEEDS_SETTINGS,
            notificationPermissionUiState(app, null, wasAsked = true),
        )
    }

    @Test
    fun `state is granted with permission and notifications enabled`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(
            NotificationPermissionUiState.GRANTED,
            notificationPermissionUiState(app, null, wasAsked = false),
        )
    }

    @Test
    fun `request after pairing asks at most once and records the source`() {
        var launches = 0
        val controller = NotificationPermissionController(
            context = app,
            activity = null,
            log = log,
            launchRequest = { launches += 1 },
        )

        controller.requestAfterPairing()
        controller.requestAfterPairing()

        assertEquals(1, launches)
        assertTrue(NotificationPermission.wasAsked(app))
        assertEquals(
            1,
            log.lastLines().count { it.contains("notification_permission_requested source=after_pairing") },
        )
    }

    @Test
    fun `request after pairing does not mark asked when permission is already granted`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var launches = 0
        val controller = NotificationPermissionController(app, null, log) { launches += 1 }

        controller.requestAfterPairing()

        assertEquals(0, launches)
        assertFalse(NotificationPermission.wasAsked(app))
        assertEquals(NotificationPermissionUiState.GRANTED, controller.state)
        assertTrue(log.lastLines().isEmpty())
    }

    @Test
    fun `request after pairing when only settings can help marks asked without launching a dialog`() {
        NotificationPermission.markAsked(app)
        var launches = 0
        val controller = NotificationPermissionController(app, null, log) { launches += 1 }

        controller.requestAfterPairing()

        assertEquals(0, launches)
        assertEquals(NotificationPermissionUiState.NEEDS_SETTINGS, controller.state)
        assertTrue(log.lastLines().isEmpty())
    }

    @Test
    fun `request from settings logs the source and marks asked`() {
        var launches = 0
        val controller = NotificationPermissionController(app, null, log) { launches += 1 }

        controller.request()

        assertEquals(1, launches)
        assertTrue(NotificationPermission.wasAsked(app))
        assertEquals(
            1,
            log.lastLines().count { it.contains("notification_permission_requested source=settings") },
        )
    }

    @Test
    fun `request from settings opens system settings when Android will not show a dialog`() {
        NotificationPermission.markAsked(app)
        var launches = 0
        val controller = NotificationPermissionController(app, null, log) { launches += 1 }

        controller.request()

        assertEquals(0, launches)
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.action)
        assertEquals(app.packageName, started.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertTrue(log.lastLines().any { it.contains("notification_permission_open_settings") })
    }

    @Test
    fun `request result logs granted and refresh reads the new permission`() {
        val controller = NotificationPermissionController(app, null, log) { }
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        controller.onRequestResult(granted = true)

        assertEquals(NotificationPermissionUiState.GRANTED, controller.state)
        assertTrue(log.lastLines().any { it.contains("notification_permission_result granted=true") })
    }

    @Test
    fun `permission card shows granted state without an action`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val controller = NotificationPermissionController(app, null, log) { }

        composeTestRule.setContent {
            RafiqTheme { NotificationPermissionCard(controller) }
        }

        composeTestRule.onNodeWithTag("settings_notification_permission_granted").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_permission_allow").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_notification_permission_open_settings").assertDoesNotExist()
    }

    @Test
    fun `permission card allow button requests the runtime permission`() {
        var launches = 0
        val controller = NotificationPermissionController(app, null, log) { launches += 1 }

        composeTestRule.setContent {
            RafiqTheme { NotificationPermissionCard(controller) }
        }

        composeTestRule.onNodeWithTag("settings_notification_permission_off").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_permission_allow").performClick()

        assertEquals(1, launches)
        assertTrue(NotificationPermission.wasAsked(app))
    }

    @Test
    fun `permission card opens settings when the runtime prompt is exhausted`() {
        NotificationPermission.markAsked(app)
        var launches = 0
        val controller = NotificationPermissionController(app, null, log) { launches += 1 }

        composeTestRule.setContent {
            RafiqTheme { NotificationPermissionCard(controller) }
        }

        composeTestRule.onNodeWithTag("settings_notification_permission_off").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_permission_open_settings").performClick()

        assertEquals(0, launches)
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.action)
    }
}
