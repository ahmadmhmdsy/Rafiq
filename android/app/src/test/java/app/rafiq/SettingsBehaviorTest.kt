package app.rafiq

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.EventEntity
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.TaskEntity
import app.rafiq.data.push.NotificationPermission
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.ChatMode
import app.rafiq.ui.screens.ForgetServerDialog
import app.rafiq.ui.screens.SettingsScreen
import app.rafiq.ui.screens.SettingsUiState
import app.rafiq.ui.screens.SettingsViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsBehaviorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager
    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var fakeApi: FakeAgentApi
    private lateinit var sessionStore: RecordingSessionStore
    private lateinit var sessionMonitor: SessionMonitor
    private lateinit var settings: RecordingSettings
    private lateinit var syncRepository: SyncRepository
    private lateinit var stub: StubApi
    private lateinit var push: RecordingPush
    private lateinit var aiStore: RecordingAiStore
    private lateinit var log: RafiqLog
    private val events = mutableListOf<String>()
    private val collectJobs = mutableListOf<Job>()

    private val currentSession = Session(
        baseUrl = "http://127.0.0.1:7432",
        serverId = "srv_1",
        serverName = "home-box",
        deviceId = "dev_this",
        token = "tok_secret_123",
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        shadowOf(notificationManager).setNotificationsEnabled(true)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.getSharedPreferences("rafiq_notification_permission", Context.MODE_PRIVATE).edit().clear().commit()

        database = Room.inMemoryDatabaseBuilder(app, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        fakeApi = FakeAgentApi(backend, Dispatchers.Unconfined)
        settings = RecordingSettings(onCacheReset = { events.add("cache") })
        sessionStore = RecordingSessionStore(currentSession, onClear = { events.add("session") })
        sessionMonitor = SessionMonitor(sessionStore)
        runBlocking { sessionMonitor.load() }
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = fakeApi,
            eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
        )
        stub = StubApi(fakeApi)
        push = RecordingPush(onForget = { events.add("push") })
        aiStore = RecordingAiStore(onClear = { events.add("ai") })
        log = RafiqLog()
    }

    @After
    fun tearDown() {
        collectJobs.forEach { it.cancel() }
        syncRepository.stop()
        database.close()
        notificationManager.cancelAll()
        app.getSharedPreferences("rafiq_notification_permission", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun createViewModel(): SettingsViewModel = SettingsViewModel(
        settingsRepository = settings,
        sessionMonitor = sessionMonitor,
        syncRepository = syncRepository,
        agentApi = stub,
        pushController = push,
        aiProviderStore = aiStore,
        cancelNotifications = { events.add("notifications") },
        clearScheduledTasks = { events.add("schedules") },
        clearAssistantMessages = { events.add("assistant") },
        log = log,
    )

    private fun subscribe(viewModel: SettingsViewModel): Job =
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            .launch { viewModel.uiState.collect {} }
            .also { collectJobs.add(it) }

    private fun awaitState(
        viewModel: SettingsViewModel,
        timeoutMs: Long = 4_000,
        condition: (SettingsUiState) -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (condition(viewModel.uiState.value)) return
            Thread.sleep(10)
        }
        ShadowLooper.idleMainLooper()
        assertTrue(
            "Timed out waiting for state; last=" + viewModel.uiState.value,
            condition(viewModel.uiState.value),
        )
    }

    private fun seedCache() {
        runBlocking {
            database.taskDao().upsert(
                TaskEntity(
                    id = "tsk_cached",
                    title = "Cached task",
                    state = TaskState.WORKING,
                    agent = "dsh",
                    createdAt = "2026-12-19T09:00:00Z",
                    updatedAt = "2026-12-19T10:00:00Z",
                ),
            )
            database.eventDao().insertAll(
                listOf(
                    EventEntity(
                        seq = 1,
                        id = "evt_1",
                        ts = "2026-12-19T10:00:00Z",
                        kind = "task.updated",
                        taskId = "tsk_cached",
                        dataJson = "{}",
                    ),
                ),
            )
        }
    }

    private fun assertCacheCleared() {
        runBlocking {
            assertNull(database.taskDao().getById("tsk_cached"))
            assertEquals(0, database.eventDao().count())
            assertEquals(0L, settings.settings.first().lastSeq)
        }
    }

    @Test
    fun `costs load once single flight and refresh after completion`() {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        stub.costsHandler = {
            calls += 1
            if (calls == 1) gate.await()
            listOf(CostDay("2026-12-18", if (calls == 1) 0.10 else 0.55))
        }
        val viewModel = createViewModel()
        subscribe(viewModel)

        awaitState(viewModel) { it.isLoadingCosts }
        assertEquals(1, calls)
        assertEquals(listOf(7), stub.costsCalls)

        viewModel.refreshCosts()
        viewModel.refreshCosts()
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls)

        gate.complete(Unit)
        awaitState(viewModel) { !it.isLoadingCosts && it.costs.isNotEmpty() }
        assertEquals(0.10, viewModel.uiState.value.totalCostUsd, 0.0001)

        viewModel.refreshCosts()
        awaitState(viewModel) { !it.isLoadingCosts && it.totalCostUsd == 0.55 }
        assertEquals(2, calls)
        assertEquals(listOf(7, 7), stub.costsCalls)
    }

    @Test
    fun `costs error clears loading and retry loads the dashboard`() {
        var calls = 0
        stub.costsHandler = {
            calls += 1
            if (calls == 1) throw ApiException("server_error", "boom", 500)
            listOf(CostDay("2026-12-18", 0.35))
        }
        val viewModel = createViewModel()
        subscribe(viewModel)

        awaitState(viewModel) { it.costsError != null && !it.isLoadingCosts }
        val failed = viewModel.uiState.value
        assertTrue(failed.costsError!!.contains("boom"))
        assertFalse(failed.isLoadingCosts)

        viewModel.refreshCosts()
        awaitState(viewModel) { !it.isLoadingCosts && it.costs.isNotEmpty() }
        val loaded = viewModel.uiState.value
        assertNull(loaded.costsError)
        assertEquals(0.35, loaded.totalCostUsd, 0.0001)
        assertEquals(2, calls)
    }

    @Test
    fun `forget server revokes first then clears everything on the phone`() {
        seedCache()
        stub.revokeHandler = { id ->
            assertEquals("dev_this", id)
            assertEquals("Session must still exist while revoking", currentSession, sessionMonitor.session.value)
            events.add("revoke")
        }
        val viewModel = createViewModel()
        subscribe(viewModel)
        var forgotten = 0

        viewModel.forgetServer { forgotten += 1 }
        awaitState(viewModel) { forgotten == 1 && !it.isForgetting && it.session == null }

        assertEquals(listOf("dev_this"), stub.revokedIds)
        assertEquals(
            listOf("revoke", "schedules", "push", "cache", "session", "ai", "assistant", "notifications"),
            events,
        )
        assertCacheCleared()
        assertNull(sessionMonitor.session.value)
        assertNull(sessionStore.current)
        assertEquals(1, push.forgetCalls)
        assertEquals(1, aiStore.clearCalls)
        assertTrue(
            log.lastLines().any {
                it.contains(" I/SettingsViewModel: forget_server_outcome remote=revoked local=cleared")
            },
        )
        assertFalse(log.lastLines().any { it.contains("forget_server_remote_failed") })
        assertFalse(log.lastLines().any { it.contains("tok_secret_123") })
    }

    @Test
    fun `forget server treats 401 and 404 as already gone and still clears local data`() {
        stub.revokeHandler = { throw ApiException("unauthorized", "revoked", 401) }
        val viewModel = createViewModel()
        subscribe(viewModel)

        for (status in listOf(401, 404)) {
            events.clear()
            var forgotten = 0
            stub.revokeHandler = { throw ApiException("error_" + status, "gone", status) }
            viewModel.forgetServer { forgotten += 1 }
            awaitState(viewModel) { forgotten == 1 && !it.isForgetting && it.session == null }

            assertEquals(listOf("schedules", "push", "cache", "session", "ai", "assistant", "notifications"), events)
            assertTrue(
                log.lastLines().any {
                    it.contains("forget_server_outcome remote=already_gone local=cleared")
                },
            )
            assertFalse(log.lastLines().any { it.contains("tok_secret_123") })
            if (status == 401) {
                runBlocking { sessionMonitor.save(currentSession) }
                awaitState(viewModel) { it.session != null && !it.isForgetting }
            }
        }
        assertEquals(2, stub.revokedIds.size)
    }

    @Test
    fun `forget failure keeps the session and classifies network and server errors`() {
        seedCache()
        stub.revokeHandler = { throw IOException("offline") }
        val viewModel = createViewModel()
        subscribe(viewModel)
        var forgotten = 0

        viewModel.forgetServer { forgotten += 1 }
        awaitState(viewModel) { it.forgetRemoteError == "network" && !it.isForgetting }

        assertEquals(0, forgotten)
        assertNotNull(sessionMonitor.session.value)
        assertTrue(events.isEmpty())
        assertEquals(currentSession, sessionStore.current)
        assertEquals(0, push.forgetCalls)
        assertEquals(0, aiStore.clearCalls)
        assertNotNull(runBlocking { database.taskDao().getById("tsk_cached") })
        assertTrue(
            log.lastLines().any {
                it.contains(" W/SettingsViewModel: forget_server_remote_failed remote=unreachable error=network")
            },
        )

        viewModel.clearForgetError()
        awaitState(viewModel) { it.forgetRemoteError == null }

        stub.revokeHandler = { throw ApiException("server_error", "boom", 500) }
        viewModel.forgetServer { forgotten += 1 }
        awaitState(viewModel) { it.forgetRemoteError == "server_error" && !it.isForgetting }

        assertEquals(0, forgotten)
        assertNotNull(sessionMonitor.session.value)
        assertTrue(events.isEmpty())
        assertNotNull(runBlocking { database.taskDao().getById("tsk_cached") })
        assertTrue(
            log.lastLines().any {
                it.contains("forget_server_remote_failed remote=unreachable error=server_error")
            },
        )
        assertFalse(log.lastLines().any { it.contains("tok_secret_123") })
    }

    @Test
    fun `forget locally after an unreachable server clears data and logs a warning`() {
        seedCache()
        stub.revokeHandler = { throw IOException("offline") }
        val viewModel = createViewModel()
        subscribe(viewModel)
        var forgotten = 0
        viewModel.forgetServer { forgotten += 1 }
        awaitState(viewModel) { it.forgetRemoteError == "network" && !it.isForgetting }
        events.clear()

        viewModel.forgetServerLocally { forgotten += 1 }
        awaitState(viewModel) { forgotten == 1 && !it.isForgetting && it.session == null }

        assertEquals(listOf("schedules", "push", "cache", "session", "ai", "assistant", "notifications"), events)
        assertEquals(1, stub.revokedIds.size)
        assertCacheCleared()
        assertNull(sessionMonitor.session.value)
        val outcomeLine = log.lastLines().firstOrNull {
            it.contains("forget_server_outcome remote=unreachable local=local_only")
        }
        assertNotNull(outcomeLine)
        assertTrue(outcomeLine!!.contains(" W/SettingsViewModel: "))
        assertFalse(log.lastLines().any { it.contains("tok_secret_123") })
    }

    @Test
    fun `forget server ignores a double tap while the revoke is in flight`() {
        val gate = CompletableDeferred<Unit>()
        stub.revokeHandler = {
            events.add("revoke")
            gate.await()
        }
        val viewModel = createViewModel()
        subscribe(viewModel)
        var forgotten = 0

        viewModel.forgetServer { forgotten += 1 }
        ShadowLooper.idleMainLooper()
        assertTrue(viewModel.uiState.value.isForgetting)
        viewModel.forgetServer { forgotten += 1 }
        ShadowLooper.idleMainLooper()
        assertEquals(1, stub.revokedIds.size)

        gate.complete(Unit)
        awaitState(viewModel) { forgotten == 1 && !it.isForgetting }

        assertEquals(listOf("revoke", "schedules", "push", "cache", "session", "ai", "assistant", "notifications"), events)
        assertEquals(1, push.forgetCalls)
        assertEquals(1, aiStore.clearCalls)
        assertEquals(1, forgotten)
    }

    @Test
    fun `forget cleanup continues past a failing step and reports it`() {
        seedCache()
        push.forgetFailure = IllegalStateException("push down")
        stub.revokeHandler = { events.add("revoke") }
        val viewModel = createViewModel()
        subscribe(viewModel)
        var forgotten = 0

        viewModel.forgetServer { forgotten += 1 }
        awaitState(viewModel) { forgotten == 1 && !it.isForgetting && it.session == null }

        assertEquals(listOf("revoke", "schedules", "push", "cache", "session", "ai", "assistant", "notifications"), events)
        assertCacheCleared()
        assertNull(sessionMonitor.session.value)
        assertEquals(1, aiStore.clearCalls)
        assertTrue(
            log.lastLines().any {
                it.contains("forget_cleanup_step_failed step=push error=IllegalStateException")
            },
        )
        assertTrue(log.lastLines().any { it.contains("forget_server_outcome remote=revoked local=cleared") })
    }

    @Test
    fun `costs refresh on resume button and updated total without process restart`() {
        var calls = 0
        stub.costsHandler = {
            calls += 1
            when (calls) {
                1 -> listOf(CostDay("2026-12-18", 0.10))
                2 -> listOf(CostDay("2026-12-18", 0.45))
                3 -> listOf(CostDay("2026-12-18", 0.80))
                else -> listOf(CostDay("2026-12-18", 0.99))
            }
        }
        val viewModel = createViewModel()
        subscribe(viewModel)
        awaitState(viewModel) { !it.isLoadingCosts && it.totalCostUsd == 0.10 }
        val owner = TestLifecycleOwner()
        owner.moveTo(Lifecycle.State.CREATED)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                RafiqTheme {
                    SettingsScreen(
                        viewModel = viewModel,
                        onPairAgain = {},
                        onServerForgotten = {},
                        onOpenAbout = {},
                        onOpenFakeScenarios = {},
                        onOpenDiagnostics = {},
                        log = log,
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        owner.moveTo(Lifecycle.State.RESUMED)
        awaitComposeText("$0.45")
        assertEquals(2, calls)

        composeTestRule.onNodeWithTag("settings_costs_refresh_button")
            .performScrollTo()
            .performClick()
        awaitComposeText("$0.80")
        assertEquals(3, calls)

        owner.moveTo(Lifecycle.State.CREATED)
        composeTestRule.waitForIdle()
        owner.moveTo(Lifecycle.State.RESUMED)
        awaitComposeText("$0.99")
        assertEquals(4, calls)
        assertEquals(listOf(7, 7, 7, 7), stub.costsCalls)
    }

    @Test
    fun `settings shows the permission card and selecting ntfy still requests permission and uses push`() {
        val viewModel = createViewModel()
        subscribe(viewModel)
        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                    log = log,
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_notification_permission_off")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_permission_allow")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_push_option_ntfy")
            .performScrollTo()
            .performClick()
        val deadline = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < deadline && push.usedModes.isEmpty()) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        awaitComposeIdle { push.usedModes.contains(PushMode.NTFY) }
        assertEquals(listOf(PushMode.NTFY), push.usedModes)
        assertTrue(
            log.lastLines().any { it.contains("notification_permission_requested source=settings") },
        )
    }

    @Test
    fun `settings permission card hides actions when notifications are granted`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val viewModel = createViewModel()
        subscribe(viewModel)
        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                    log = log,
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_notification_permission_granted")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_permission_allow").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_notification_permission_open_settings").assertDoesNotExist()
    }

    @Test
    fun `settings permission card offers system settings after the prompt was denied`() {
        NotificationPermission.markAsked(app)
        val viewModel = createViewModel()
        subscribe(viewModel)
        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                    log = log,
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_notification_permission_open_settings")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_permission_allow").assertDoesNotExist()
    }

    @Test
    fun `forget dialog shows confirmation and dismiss actions`() {
        var confirmed = 0
        var dismissed = 0
        composeTestRule.setContent {
            RafiqTheme {
                ForgetServerDialog(
                    isForgetting = false,
                    remoteError = false,
                    onConfirm = { confirmed += 1 },
                    onForgetLocally = {},
                    onDismiss = { dismissed += 1 },
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_forget_server_error").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_forget_server_local_only").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_forget_server_busy").assertDoesNotExist()
        composeTestRule.onNodeWithText("Forget server").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_forget_server_confirm").performClick()
        composeTestRule.onNodeWithTag("settings_forget_server_dismiss").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun `forget dialog busy state disables both actions and shows progress`() {
        var confirmed = 0
        var dismissed = 0
        var local = 0
        composeTestRule.setContent {
            RafiqTheme {
                ForgetServerDialog(
                    isForgetting = true,
                    remoteError = true,
                    onConfirm = { confirmed += 1 },
                    onForgetLocally = { local += 1 },
                    onDismiss = { dismissed += 1 },
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_forget_server_busy").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_forget_server_confirm").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("settings_forget_server_local_only").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("settings_forget_server_dismiss").assertIsNotEnabled()
        assertEquals(0, confirmed + local + dismissed)
    }

    @Test
    fun `forget dialog remote error shows retry warning and local only choice`() {
        var confirmed = 0
        var local = 0
        composeTestRule.setContent {
            RafiqTheme {
                ForgetServerDialog(
                    isForgetting = false,
                    remoteError = true,
                    onConfirm = { confirmed += 1 },
                    onForgetLocally = { local += 1 },
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_forget_server_error").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_forget_local_only_warning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_forget_server_local_only").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
        composeTestRule.onNodeWithText("Forget on this phone anyway").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_forget_server_confirm").performClick()
        composeTestRule.onNodeWithTag("settings_forget_server_local_only").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, confirmed)
        assertEquals(1, local)
    }

    @Test
    @Config(qualifiers = "ar")
    fun `forget dialog remote error uses Arabic copy`() {
        composeTestRule.setContent {
            RafiqTheme {
                ForgetServerDialog(
                    isForgetting = false,
                    remoteError = true,
                    onConfirm = {},
                    onForgetLocally = {},
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        val context: Context = ApplicationProvider.getApplicationContext()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_forget_remote_error))
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_forget_local_only_warning))
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_forget_local_only))
            .assertIsDisplayed()
    }

    private fun awaitComposeText(text: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitComposeIdle(condition: () -> Boolean) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }

    private class StubApi(delegate: AgentApi) : AgentApi by delegate {
        var costsHandler: suspend (Int) -> List<CostDay> = { emptyList() }
        var revokeHandler: suspend (String) -> Unit = {}
        val costsCalls = mutableListOf<Int>()
        val revokedIds = mutableListOf<String>()

        override suspend fun devices(): List<Device> = emptyList()

        override suspend fun costs(days: Int): List<CostDay> {
            costsCalls.add(days)
            return costsHandler(days)
        }

        override suspend fun revokeDevice(id: String) {
            revokedIds.add(id)
            revokeHandler(id)
        }
    }

    private class RecordingPush(private val onForget: () -> Unit) : PushController {
        private val _state = MutableStateFlow<PushState>(PushState.Off)
        override val state: StateFlow<PushState> = _state.asStateFlow()
        val usedModes = mutableListOf<PushMode>()
        var forgetCalls = 0
        var forgetFailure: Throwable? = null

        override suspend fun use(mode: PushMode) {
            usedModes.add(mode)
        }

        override suspend fun forgetServer() {
            forgetCalls += 1
            onForget()
            forgetFailure?.let { throw it }
        }
    }

    private class RecordingAiStore(private val onClear: () -> Unit) : AiProviderStore {
        private val config = MutableStateFlow<AiProviderConfig?>(null)
        override val configFlow: Flow<AiProviderConfig?> = config.asStateFlow()
        var clearCalls = 0

        override suspend fun load(): AiProviderConfig? = config.value

        override suspend fun save(config: AiProviderConfig) {
            this.config.value = config
        }

        override suspend fun setDefaultChatMode(mode: ChatMode) {
            this.config.update { it?.copy(defaultChatMode = mode) }
        }

        override suspend fun clear() {
            clearCalls += 1
            onClear()
            config.value = null
        }
    }

    private class RecordingSessionStore(
        initial: Session?,
        private val onClear: () -> Unit,
    ) : SessionStore {
        var current: Session? = initial
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }

        override suspend fun clear() {
            onClear()
            current = null
        }
    }

    private class RecordingSettings(private val onCacheReset: () -> Unit) : SettingsRepository {
        private val state = MutableStateFlow(AppSettings(lastSeq = 42L))
        override val settings: Flow<AppSettings> = state.asStateFlow()
        override suspend fun getLastSeq(): Long = state.value.lastSeq
        override suspend fun setLastSeq(seq: Long) {
            if (seq == 0L) onCacheReset()
            state.update { it.copy(lastSeq = seq) }
        }

        override suspend fun setThemePreset(preset: ThemePreset) = state.update { it.copy(themePreset = preset) }
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = state.update { it.copy(language = language) }
        override suspend fun setPushMode(mode: PushMode) = state.update { it.copy(pushMode = mode) }
        override suspend fun setUseFakeServer(enabled: Boolean) = state.update { it.copy(useFakeServer = enabled) }
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = state.update { it.copy(confirmBeforeApprove = confirm) }
    }
}
