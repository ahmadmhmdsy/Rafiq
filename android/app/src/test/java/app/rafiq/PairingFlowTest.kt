package app.rafiq

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PairResponse
import app.rafiq.core.contracts.PairingLink
import app.rafiq.core.contracts.PairingScanner
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.UnauthorizedReportingAgentApi
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.pairing.UnavailablePairingScanner
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.PairingLinkParser
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.UnauthorizedBanner
import app.rafiq.ui.screens.PairingError
import app.rafiq.ui.screens.PairingScreen
import app.rafiq.ui.screens.PairingViewModel
import app.rafiq.ui.screens.SettingsScreen
import app.rafiq.ui.screens.SettingsViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PairingFlowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var settings: InMemorySettings
    private lateinit var sessionMonitor: SessionMonitor
    private lateinit var log: RafiqLog
    private lateinit var backend: FakeBackendState
    private lateinit var rawFakeApi: FakeAgentApi
    private lateinit var api: AgentApi
    private lateinit var stream: FakeEventStream
    private lateinit var syncRepository: SyncRepository
    private lateinit var tasksRepository: TasksRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = InMemorySettings()
        sessionMonitor = SessionMonitor(InMemorySessionStore())
        log = RafiqLog()
        backend = FakeBackendState()
        rawFakeApi = FakeAgentApi(backend, Dispatchers.Unconfined, log)
        api = UnauthorizedReportingAgentApi(rawFakeApi) {
            sessionMonitor.reportUnauthorized()
        }
        stream = FakeEventStream(backend, Dispatchers.Unconfined, log)
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = stream,
            log = log,
            ioDispatcher = Dispatchers.Unconfined,
        )
        tasksRepository = TasksRepository(database.taskDao())
    }

    @After
    fun tearDown() {
        syncRepository.stop()
        database.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pairing succeeds with TESTCODE and srv_fake saves session and syncs tasks`() = runTest {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val vm = PairingViewModel(
                parser = PairingLinkParser(isDebug = true),
                pairingScanner = UnavailablePairingScanner(),
                agentApi = api,
                sessionStore = sessionMonitor,
                syncRepository = syncRepository,
                settingsRepository = settings,
                deviceNameProvider = { "Pixel 9 Test" },
            )

            var navigatedToTasks = false
            val collectJob = launch {
                vm.pairedEvents.first()
                navigatedToTasks = true
            }

            vm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=TESTCODE&s=srv_fake")
            vm.pair()
            collectJob.join()

            assertTrue(navigatedToTasks)
            assertNull(vm.uiState.value.error)

            val savedSession = sessionMonitor.load()
            assertNotNull(savedSession)
            assertEquals("http://10.0.2.2:7432", savedSession?.baseUrl)
            assertEquals("srv_fake", savedSession?.serverId)
            assertEquals("dev-workstation", savedSession?.serverName)
            assertTrue(savedSession!!.token.isNotBlank())
            assertEquals(3, tasksRepository.observeTasks().first().size)
            assertFalse(log.lastLines(300).any { it.contains(savedSession.token) })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pairing maps all plain-word error cases`() = runTest {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
        // 1. Invalid link
        val invalidVm = createViewModel(api)
        invalidVm.onLinkChange("https://not-a-rafiq-link")
        invalidVm.pair()
        assertEquals(PairingError.INVALID_LINK, invalidVm.uiState.value.error)

        // 2. Wrong code on fake server -> code used or expired
        val badCodeVm = createViewModel(api)
        badCodeVm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=WRONGCODE&s=srv_fake")
        badCodeVm.pair()
        assertEquals(PairingError.CODE_USED_OR_EXPIRED, badCodeVm.uiState.value.error)
        assertFalse(sessionMonitor.isUnauthorized.value)

        // 3. Wrong server id from health
        val wrongServerVm = createViewModel(api)
        wrongServerVm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=TESTCODE&s=srv_other")
        wrongServerVm.pair()
        assertEquals(PairingError.WRONG_SERVER, wrongServerVm.uiState.value.error)

        // 4. Server unreachable (IOException)
        val unreachableApi = object : AgentApi by api {
            override suspend fun health(baseUrl: String): String {
                throw IOException("Connection refused")
            }
        }
        val unreachableVm = createViewModel(unreachableApi)
        unreachableVm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=TESTCODE&s=srv_fake")
        unreachableVm.pair()
        assertEquals(PairingError.UNREACHABLE, unreachableVm.uiState.value.error)

        // 5. Too many tries (429)
        val rateLimitedApi = object : AgentApi by api {
            override suspend fun pair(link: PairingLink, deviceName: String) =
                throw ApiException("rate_limited", "Slow down", 429)
        }
        val rateLimitedVm = createViewModel(rateLimitedApi)
        rateLimitedVm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=TESTCODE&s=srv_fake")
        rateLimitedVm.pair()
        assertEquals(PairingError.TOO_MANY_TRIES, rateLimitedVm.uiState.value.error)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `real link disables fake mode and keeps pairing when the first sync fails`() = runTest {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            assertTrue(settings.settings.first().useFakeServer)
            val stub = object : AgentApi by api {
                override suspend fun health(baseUrl: String): String = "srv_real"

                override suspend fun pair(link: PairingLink, deviceName: String): PairResponse {
                    assertEquals("http://192.168.1.50:7432", link.baseUrl)
                    assertEquals("REALCODE", link.code)
                    return PairResponse(
                        deviceId = "dev_real",
                        token = "tok_real_secret",
                        serverId = "srv_real",
                        serverName = "Home Box",
                    )
                }

                override suspend fun eventsSince(seq: Long, limit: Int): List<Event> =
                    throw IOException("server offline")
            }
            val vm = createViewModel(stub)
            var paired = false
            val collectJob = launch {
                vm.pairedEvents.first()
                paired = true
            }

            vm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F192.168.1.50%3A7432&c=REALCODE&s=srv_real")
            vm.pair()
            collectJob.join()

            assertTrue(paired)
            assertNull(vm.uiState.value.error)
            assertFalse(settings.settings.first().useFakeServer)
            val saved = sessionMonitor.load()
            assertNotNull(saved)
            assertEquals("srv_real", saved?.serverId)
            assertEquals("http://192.168.1.50:7432", saved?.baseUrl)
            assertEquals("tok_real_secret", saved?.token)
            assertFalse(log.lastLines(300).any { it.contains("tok_real_secret") })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `failed real pairing restores fake mode and keeps no session`() = runTest {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val stub = object : AgentApi by api {
                override suspend fun health(baseUrl: String): String = throw IOException("unreachable")
            }
            val vm = createViewModel(stub)
            vm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F192.168.1.50%3A7432&c=REALCODE&s=srv_real")
            vm.pair()

            assertEquals(PairingError.UNREACHABLE, vm.uiState.value.error)
            assertTrue(settings.settings.first().useFakeServer)
            assertNull(sessionMonitor.load())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `pairing screen hides scan qr when unavailable and shows when available`() {
        val vmUnavailable = createViewModel(api, UnavailablePairingScanner())
        composeTestRule.setContent {
            RafiqTheme {
                PairingScreen(
                    viewModel = vmUnavailable,
                    canNavigateBack = false,
                    onBack = {},
                    onPaired = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("pairing_command_hint").assertIsDisplayed()
        composeTestRule.onNodeWithTag("pairing_scan_qr_button").assertDoesNotExist()

        composeTestRule.onNodeWithTag("pairing_link_input").performTextReplacement("bad-link")
        composeTestRule.onNodeWithTag("pairing_pair_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Link not valid").assertIsDisplayed()
    }

    @Test
    fun `pairing screen shows scan qr button when scanner is available`() {
        val fakeScanner = object : PairingScanner {
            override val available: Boolean = true
            override suspend fun scan(): String =
                "rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=TESTCODE&s=srv_fake"
        }
        val vmAvailable = createViewModel(api, fakeScanner)
        var paired = false
        composeTestRule.setContent {
            RafiqTheme {
                PairingScreen(
                    viewModel = vmAvailable,
                    canNavigateBack = true,
                    onBack = {},
                    onPaired = { paired = true },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("pairing_scan_qr_button").assertIsDisplayed().performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            paired
        }
        assertTrue(
            "Expected paired=true, state=${vmAvailable.uiState.value}, logs=${log.lastLines(20)}",
            paired,
        )
    }

    @Test
    fun `pairing screen shows fill test link button only when useFakeServer is true and pairs`() = runTest {
        var paired = false
        val vm = createViewModel(api, UnavailablePairingScanner())
        composeTestRule.setContent {
            RafiqTheme {
                PairingScreen(
                    viewModel = vm,
                    canNavigateBack = false,
                    onBack = {},
                    onPaired = { paired = true },
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("pairing_fill_test_link_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("pairing_pair_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            paired
        }
        assertTrue(paired)

        settings.setUseFakeServer(false)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("pairing_fill_test_link_button").assertDoesNotExist()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pairing clears cached data from the previous server before syncing`() = runTest {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val staleTask = Task(
                id = "stale_task",
                title = "Old server task",
                state = TaskState.WORKING,
                agent = "claude-code",
                repo = "~/old-project",
                branch = "main",
                createdAt = "2026-12-18T10:00:00Z",
                updatedAt = "2026-12-18T10:00:00Z",
            )
            syncRepository.apply(
                listOf(
                    Event(
                        seq = 9L,
                        id = "evt_stale",
                        ts = "2026-12-18T10:00:00Z",
                        kind = EventKinds.TASK_CREATED,
                        taskId = "stale_task",
                        data = RafiqJson.encodeToJsonElement(staleTask).jsonObject,
                    ),
                ),
            )
            assertEquals(9L, settings.getLastSeq())
            assertEquals(1, tasksRepository.observeTasks().first().size)

            val vm = createViewModel(api)
            var paired = false
            val collectJob = launch {
                vm.pairedEvents.first()
                paired = true
            }

            vm.onLinkChange("rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=TESTCODE&s=srv_fake")
            vm.pair()
            collectJob.join()

            assertTrue(paired)
            assertNull(vm.uiState.value.error)
            assertEquals("srv_fake", sessionMonitor.load()?.serverId)
            val tasks = tasksRepository.observeTasks().first()
            assertEquals(3, tasks.size)
            assertTrue(tasks.none { it.id == "stale_task" })
            assertTrue(settings.getLastSeq() > 0L)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `settings server displays session and forget clears session room and lastSeq`() = runTest {
        sessionMonitor.save(
            Session(
                baseUrl = "http://10.0.2.2:7432",
                serverId = "srv_fake",
                serverName = "dev-workstation",
                deviceId = "dev_android_1",
                token = "tok_secret_xyz",
            ),
        )
        syncRepository.refresh()
        assertTrue(tasksRepository.observeTasks().first().isNotEmpty())
        assertTrue(settings.getLastSeq() > 0L)

        var pushForgotten = false
        val pushController = object : PushController {
            override val state: StateFlow<PushState> = MutableStateFlow<PushState>(PushState.Off)
            override suspend fun use(mode: PushMode) = Unit
            override suspend fun forgetServer() {
                pushForgotten = true
            }
        }
        val settingsVm = SettingsViewModel(
            settingsRepository = settings,
            sessionMonitor = sessionMonitor,
            syncRepository = syncRepository,
            pushController = pushController,
            agentApi = api,
        )
        var forgotten = false

        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = settingsVm,
                    onPairAgain = {},
                    onServerForgotten = { forgotten = true },
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("dev-workstation").assertIsDisplayed()
        composeTestRule.onNodeWithText("http://10.0.2.2:7432").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_server_device_id").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_forget_server_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_forget_server_dismiss").performClick()
        composeTestRule.waitForIdle()
        org.junit.Assert.assertFalse(forgotten)

        composeTestRule.onNodeWithTag("settings_forget_server_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_forget_server_confirm").performClick()
        composeTestRule.waitForIdle()

        assertTrue(forgotten)
        assertTrue(pushForgotten)
        assertNull(sessionMonitor.load())
        assertEquals(0L, settings.getLastSeq())
        assertEquals(0, database.taskDao().observeCount().first())
        assertEquals(0, database.approvalDao().observeCount().first())
        assertEquals(0, database.eventDao().count())
    }

    @Test
    fun `unauthorized api exception triggers global unauthorized banner state`() = runTest {
        backend.isRevoked = true
        var caught: ApiException? = null
        try {
            api.tasks()
        } catch (e: ApiException) {
            caught = e
        }
        assertEquals("unauthorized", caught?.code)
        assertTrue(sessionMonitor.isUnauthorized.value)

        var clickedPairAgain = false
        composeTestRule.setContent {
            RafiqTheme {
                UnauthorizedBanner(onPairAgain = { clickedPairAgain = true })
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("This phone was removed from the server").assertIsDisplayed()
        composeTestRule.onNodeWithTag("unauthorized_pair_again_button").performClick()
        assertTrue(clickedPairAgain)
    }

    private fun createViewModel(
        agentApi: AgentApi,
        scanner: PairingScanner = UnavailablePairingScanner(),
    ): PairingViewModel = PairingViewModel(
        parser = PairingLinkParser(isDebug = true),
        pairingScanner = scanner,
        agentApi = agentApi,
        sessionStore = sessionMonitor,
        syncRepository = syncRepository,
        settingsRepository = settings,
        deviceNameProvider = { "Pixel 9 Test" },
    )

    private class InMemorySessionStore : SessionStore {
        private var current: Session? = null
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }
        override suspend fun clear() {
            current = null
        }
    }

    private class InMemorySettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings())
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
