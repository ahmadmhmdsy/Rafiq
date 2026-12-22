package app.rafiq

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.RafiqCrashHandler
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.push.NoPushController
import app.rafiq.data.push.PushDelivery
import app.rafiq.data.push.PushDeliveryControl
import app.rafiq.data.push.PushService
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.AboutScreen
import app.rafiq.ui.screens.FriendlyErrorScreen
import app.rafiq.ui.screens.SettingsScreen
import app.rafiq.ui.screens.SettingsViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class SettingsAndAboutTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var fakeApi: FakeAgentApi
    private lateinit var settings: TestSettingsRepository
    private lateinit var sessionStore: TestSessionStore
    private lateinit var sessionMonitor: SessionMonitor
    private lateinit var syncRepository: SyncRepository

    private val currentSession = Session(
        baseUrl = "http://127.0.0.1:7432",
        serverId = "srv_1",
        serverName = "home-box",
        deviceId = "dev_this",
        token = "tok_secret_123",
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        fakeApi = FakeAgentApi(backend, Dispatchers.Unconfined)
        settings = TestSettingsRepository()
        sessionStore = TestSessionStore(currentSession)
        sessionMonitor = SessionMonitor(sessionStore)
        runBlocking { sessionMonitor.load() }
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = fakeApi,
            eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `devices card marks this phone and revokes another device only after confirmation`() {
        val revokedIds = mutableListOf<String>()
        val devices = listOf(
            Device(
                id = "dev_this",
                name = "My Pixel",
                platform = "android",
                createdAt = "2026-12-10T10:00:00Z",
                lastSeenAt = "2026-12-18T12:00:00Z",
            ),
            Device(
                id = "dev_other",
                name = "Old Tablet",
                platform = "android",
                createdAt = "2026-11-01T10:00:00Z",
                lastSeenAt = "2026-12-01T08:00:00Z",
            ),
        )
        val stubApi = object : AgentApi by fakeApi {
            override suspend fun devices(): List<Device> = devices
            override suspend fun revokeDevice(id: String) {
                revokedIds.add(id)
            }
            override suspend fun costs(days: Int): List<CostDay> = emptyList()
        }

        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            sessionMonitor = sessionMonitor,
            syncRepository = syncRepository,
            agentApi = stubApi,
            pushController = NoPushController(),
        )

        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        ShadowLooper.idleMainLooper()

        composeTestRule.onNodeWithTag("settings_device_this_phone_dev_this")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_device_revoke_dev_this").assertDoesNotExist()

        composeTestRule.onNodeWithTag("settings_device_revoke_dev_other")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        // Cancel keeps the device and does not revoke.
        composeTestRule.onNodeWithTag("settings_device_revoke_dismiss").performClick()
        composeTestRule.waitForIdle()
        assertTrue(revokedIds.isEmpty())

        // Confirm calls revokeDevice and removes row.
        composeTestRule.onNodeWithTag("settings_device_revoke_dev_other")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("settings_device_revoke_confirm").performClick()
        composeTestRule.waitForIdle()
        ShadowLooper.idleMainLooper()

        assertEquals(listOf("dev_other"), revokedIds)
        composeTestRule.onNodeWithTag("settings_device_row_dev_other").assertDoesNotExist()
    }

    @Test
    fun `notifications choices call pushController use and show helper copy`() {
        val usedModes = mutableListOf<PushMode>()
        val trackingPush = object : PushController {
            private val _state = MutableStateFlow<PushState>(PushState.Off)
            override val state: StateFlow<PushState> = _state.asStateFlow()
            override suspend fun use(mode: PushMode) {
                usedModes.add(mode)
                _state.value = PushState.Off
            }
        }
        val stubApi = object : AgentApi by fakeApi {
            override suspend fun devices(): List<Device> = emptyList()
            override suspend fun costs(days: Int): List<CostDay> = emptyList()
        }

        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            sessionMonitor = sessionMonitor,
            syncRepository = syncRepository,
            agentApi = stubApi,
            pushController = trackingPush,
        )

        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Alerts arrive right away. The delivery service cannot read them.")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Alerts come from your own bot; set it up on the server").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("The app checks for news when you open it").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_push_option_ntfy_status", useUnmergedTree = true).assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_push_option_ntfy").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_push_option_telegram").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_push_option_none").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(PushMode.NTFY, PushMode.TELEGRAM, PushMode.NONE), usedModes)
    }

    @Test
    fun `settings names the delivery service and can switch it`() {
        val google = PushService("app.rafiq", "Google", isGoogle = true)
        val ntfy = PushService("io.heckel.ntfy", "ntfy", isGoogle = false)
        val control = object : PushDeliveryControl {
            override val delivery = MutableStateFlow(PushDelivery(google, listOf(google, ntfy)))
            override suspend fun refreshDelivery() = Unit
            override suspend fun useService(serviceId: String) {
                delivery.value = delivery.value.copy(current = delivery.value.available.first { it.id == serviceId })
            }
        }
        runBlocking { settings.setPushMode(PushMode.NTFY) }
        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            sessionMonitor = sessionMonitor,
            syncRepository = syncRepository,
            pushDelivery = control,
        )
        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Delivered by Google").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_push_service_use_io.heckel.ntfy").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Delivered by ntfy").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Use Google instead").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `costs card displays last 7 days bars and total usd`() {
        val sampleCosts = listOf(
            CostDay("2026-12-12", 0.10),
            CostDay("2026-12-13", 0.25),
            CostDay("2026-12-14", 0.00),
            CostDay("2026-12-15", 0.50),
            CostDay("2026-12-16", 0.15),
            CostDay("2026-12-17", 0.30),
            CostDay("2026-12-18", 0.45),
        )
        val stubApi = object : AgentApi by fakeApi {
            override suspend fun devices(): List<Device> = emptyList()
            override suspend fun costs(days: Int): List<CostDay> {
                assertEquals(7, days)
                return sampleCosts
            }
        }

        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            sessionMonitor = sessionMonitor,
            syncRepository = syncRepository,
            agentApi = stubApi,
            pushController = NoPushController(),
        )

        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        ShadowLooper.idleMainLooper()

        composeTestRule.onNodeWithTag("settings_costs_total").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("$1.75").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_costs_row_2026-12-15").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_costs_row_2026-12-18").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `about screen shows version license github link and libraries in rtl`() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                RafiqTheme {
                    AboutScreen(onBack = {})
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Version ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("about_github_link").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Apache License, Version 2.0").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("about_libraries_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("OkHttp").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `friendly error screen renders and triggers restart and copy callbacks`() {
        var restarted = false
        var copied = false

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                RafiqTheme {
                    FriendlyErrorScreen(
                        details = "IllegalStateException: test crash",
                        onRestart = { restarted = true },
                        onCopyDetails = { copied = true },
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("friendly_error_restart_button").performClick()
        composeTestRule.onNodeWithTag("friendly_error_copy_button").performClick()

        assertTrue(restarted)
        assertTrue(copied)
    }

    @Test
    fun `crash handler redacts bearer and token values from details`() {
        val error = IllegalStateException("Auth failed: Bearer secret_abc123 token=xyz_987")
        val summary = RafiqCrashHandler.formatSanitizedSummary(error)

        assertFalse(summary.contains("secret_abc123"))
        assertFalse(summary.contains("xyz_987"))
        assertTrue(summary.contains("[redacted]"))
    }

    @Test
    fun `settings screen renders cleanly in rtl`() {
        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            sessionMonitor = sessionMonitor,
            syncRepository = syncRepository,
            agentApi = fakeApi,
            pushController = NoPushController(),
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                RafiqTheme {
                    SettingsScreen(
                        viewModel = viewModel,
                        onPairAgain = {},
                        onServerForgotten = {},
                        onOpenAbout = {},
                        onOpenFakeScenarios = {},
                        onOpenDiagnostics = {},
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_pair_again_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_forget_server_button").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodes(hasTestTag("settings_notifications_card"))
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    private class TestSessionStore(initial: Session?) : SessionStore {
        private var current: Session? = initial
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }
        override suspend fun clear() {
            current = null
        }
    }

    private class TestSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = state.asStateFlow()
        override suspend fun getLastSeq(): Long = state.value.lastSeq
        override suspend fun setLastSeq(seq: Long) = state.update { it.copy(lastSeq = seq) }
        override suspend fun setThemePreset(preset: ThemePreset) = state.update { it.copy(themePreset = preset) }
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = state.update { it.copy(language = language) }
        override suspend fun setPushMode(mode: PushMode) = state.update { it.copy(pushMode = mode) }
        override suspend fun setUseFakeServer(enabled: Boolean) = state.update { it.copy(useFakeServer = enabled) }
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = state.update { it.copy(confirmBeforeApprove = confirm) }
    }
}
