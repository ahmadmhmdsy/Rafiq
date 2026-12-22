package app.rafiq

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.fragment.app.FragmentActivity
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.toEntity
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.components.ApprovalCard
import app.rafiq.ui.components.DeviceAuthResult
import app.rafiq.ui.components.DeviceLockAuthenticator
import app.rafiq.ui.components.LocalDeviceLockAuthenticator
import app.rafiq.ui.components.LocalRafiqHaptics
import app.rafiq.ui.components.RafiqHaptics
import app.rafiq.ui.screens.ApprovalsScreen
import app.rafiq.ui.screens.ApprovalsViewModel
import app.rafiq.ui.screens.SettingsScreen
import app.rafiq.ui.screens.SettingsViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApprovalsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var settings: InMemorySettings
    private lateinit var syncRepository: SyncRepository
    private val fixedNow: Instant = Instant.parse("2026-12-17T10:00:00Z")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
        settings = InMemorySettings()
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

    private fun createViewModel(customApi: AgentApi = api): ApprovalsViewModel =
        ApprovalsViewModel(
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            tasksRepository = TasksRepository(database.taskDao()),
            settingsRepository = settings,
            agentApi = customApi,
            syncRepository = syncRepository,
            nowProvider = { fixedNow },
        )

    @Test
    fun `approval card displays agent task title locations countdown Show all and TalkBack semantics`() {
        val raw15Lines = (1..15).joinToString("\n") { "line $it: apply gradle plugin" }
        val approval = Approval(
            id = "appr_card_1",
            taskId = "task_99",
            agent = "dsh",
            title = "Edit app/build.gradle.kts",
            kind = ApprovalKind.DELETE,
            rawInput = raw15Lines,
            locations = listOf(Location("app/build.gradle.kts", 42)),
            state = ApprovalState.PENDING,
            createdAt = fixedNow.minus(2, ChronoUnit.MINUTES).toString(),
            expiresAt = fixedNow.plus(23, ChronoUnit.MINUTES).toString(),
        )

        composeTestRule.setContent {
            RafiqTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ApprovalCard(
                        approval = approval,
                        taskTitle = "Upgrade Gradle dependencies",
                        isInFlight = false,
                        errorMessage = null,
                        now = fixedNow,
                        onDeny = {},
                        onApprove = {},
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("dsh").assertIsDisplayed()
        composeTestRule.onNodeWithText("Upgrade Gradle dependencies").assertIsDisplayed()
        composeTestRule.onNodeWithText("Edit app/build.gradle.kts").assertIsDisplayed()
        composeTestRule.onNodeWithText("delete").assertIsDisplayed()
        composeTestRule.onNodeWithText("app/build.gradle.kts:42").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Denied automatically in 23 min").performScrollTo().assertIsDisplayed()

        // Collapsed raw_input hides line 15 until Show all is tapped
        composeTestRule.onNodeWithText(raw15Lines).assertDoesNotExist()
        composeTestRule.onNodeWithTag("approval_show_all_appr_card_1")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(raw15Lines).performScrollTo().assertIsDisplayed()

        // TalkBack contentDescription includes both kind and title
        composeTestRule.onNode(
            SemanticsMatcher("TalkBack header announces kind and title") { node ->
                val cds = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                cds.any { it.contains("delete", ignoreCase = true) && it.contains("Edit app/build.gradle.kts") }
            },
        ).assertExists()
    }

    @Test
    fun `approve disables both buttons while in flight sends UUID triggers haptic and moves to history`() {
        runBlocking {
            backend.clearAll()
            backend.upsertTaskAndEmit(
                Task(
                    id = "t_1",
                    title = "Run database migration",
                    state = TaskState.NEEDS_YOU,
                    agent = "dsh",
                    createdAt = fixedNow.minus(10, ChronoUnit.MINUTES).toString(),
                    updatedAt = fixedNow.minus(1, ChronoUnit.MINUTES).toString(),
                ),
            )
            backend.upsertApprovalAndEmit(
                Approval(
                    id = "appr_1",
                    taskId = "t_1",
                    agent = "dsh",
                    title = "Execute migration script",
                    kind = ApprovalKind.EXECUTE,
                    rawInput = "psql -f migrate.sql",
                    locations = listOf(Location("migrate.sql", 1)),
                    state = ApprovalState.PENDING,
                    createdAt = fixedNow.minus(1, ChronoUnit.MINUTES).toString(),
                    expiresAt = fixedNow.plus(23, ChronoUnit.MINUTES).toString(),
                ),
            )
            syncRepository.refresh()
        }

        val releaseDecide = CompletableDeferred<Unit>()
        var capturedDecisionId: String? = null
        val gatingApi = object : AgentApi by api {
            override suspend fun decide(
                approvalId: String,
                decision: Decision,
                clientDecisionId: String,
            ): Approval {
                capturedDecisionId = clientDecisionId
                releaseDecide.await()
                return api.decide(approvalId, decision, clientDecisionId)
            }
        }

        val recordedHaptics = mutableListOf<String>()
        val fakeHaptic = object : RafiqHaptics {
            override fun confirm() {
                recordedHaptics.add("confirm")
            }

            override fun reject() {
                recordedHaptics.add("reject")
            }
        }

        val vm = createViewModel(gatingApi)
        composeTestRule.setContent {
            RafiqTheme {
                CompositionLocalProvider(LocalRafiqHaptics provides fakeHaptic) {
                    ApprovalsScreen(viewModel = vm)
                }
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_approve_appr_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("approval_approve_appr_1").performClick()
        composeTestRule.waitForIdle()

        // While in flight both buttons are disabled and semantic confirm haptic ticked
        composeTestRule.onNodeWithTag("approval_deny_appr_1").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("approval_approve_appr_1").assertIsNotEnabled()
        assertEquals(listOf("confirm"), recordedHaptics)

        // Complete decide -> validates UUID and moves to History with who decided
        releaseDecide.complete(Unit)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approvals_section_history"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertNotNull(UUID.fromString(capturedDecisionId))
        composeTestRule.onNodeWithTag("approvals_section_pending").assertDoesNotExist()
        composeTestRule.onNodeWithTag("approval_status_appr_1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Approved").assertIsDisplayed()
        composeTestRule.onNodeWithText("By android_client").assertIsDisplayed()
    }

    @Test
    fun `conflict shows final server state and expired shows exact expired message`() {
        runBlocking {
            backend.clearAll()
            backend.upsertApprovalAndEmit(
                Approval(
                    id = "appr_conflict",
                    taskId = "t_c",
                    agent = "claude-code",
                    title = "Delete unused fixture",
                    kind = ApprovalKind.DELETE,
                    state = ApprovalState.PENDING,
                    createdAt = fixedNow.minus(4, ChronoUnit.MINUTES).toString(),
                    expiresAt = fixedNow.plus(10, ChronoUnit.MINUTES).toString(),
                ),
            )
            backend.upsertApprovalAndEmit(
                Approval(
                    id = "appr_expired",
                    taskId = "t_e",
                    agent = "dsh",
                    title = "Run deploy hook",
                    kind = ApprovalKind.EXECUTE,
                    state = ApprovalState.PENDING,
                    createdAt = fixedNow.minus(2, ChronoUnit.MINUTES).toString(),
                    expiresAt = fixedNow.plus(10, ChronoUnit.MINUTES).toString(),
                ),
            )
            syncRepository.refresh()
        }

        val serverResolved = Approval(
            id = "appr_conflict",
            taskId = "t_c",
            agent = "claude-code",
            title = "Delete unused fixture",
            kind = ApprovalKind.DELETE,
            state = ApprovalState.DENIED,
            createdAt = fixedNow.minus(4, ChronoUnit.MINUTES).toString(),
            expiresAt = fixedNow.plus(10, ChronoUnit.MINUTES).toString(),
            decidedAt = fixedNow.toString(),
            decidedBy = "web_dashboard",
        )

        val customApi = object : AgentApi by api {
            override suspend fun decide(
                approvalId: String,
                decision: Decision,
                clientDecisionId: String,
            ): Approval = when (approvalId) {
                "appr_conflict" -> throw ApiException("conflict", "Already decided on server", 409)
                "appr_expired" -> throw ApiException("expired", "Approval expired", 410)
                else -> api.decide(approvalId, decision, clientDecisionId)
            }

            override suspend fun approvals(pendingOnly: Boolean): List<Approval> =
                if (!pendingOnly) listOf(serverResolved) else emptyList()
        }

        val vm = createViewModel(customApi)
        composeTestRule.setContent {
            RafiqTheme {
                ApprovalsScreen(viewModel = vm)
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_approve_appr_conflict"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("approval_approve_appr_conflict").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_status_appr_conflict"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("approvals_list")
            .performScrollToNode(hasTestTag("approval_status_appr_conflict"))
        composeTestRule.onNodeWithText("Denied").assertIsDisplayed()
        composeTestRule.onNodeWithText("By web_dashboard").assertIsDisplayed()

        composeTestRule.onNodeWithTag("approvals_list")
            .performScrollToNode(hasTestTag("approval_approve_appr_expired"))
        composeTestRule.onNodeWithTag("approval_approve_appr_expired").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_status_appr_expired"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("approvals_list")
            .performScrollToNode(hasTestTag("approval_status_appr_expired"))
        composeTestRule.onNodeWithText("Expired, the agent was told no").assertIsDisplayed()
    }

    @Test
    fun `confirmBeforeApprove switch works in Settings and gates Approve with device lock prompt`() {
        val fakeSessionStore = InMemorySessionStore(
            Session(
                baseUrl = "http://127.0.0.1:7432",
                deviceId = "dev_1",
                token = "tok_1",
                serverId = "srv_1",
                serverName = "devbox",
            ),
        )
        val settingsVm = SettingsViewModel(
            settingsRepository = settings,
            sessionMonitor = SessionMonitor(fakeSessionStore),
            syncRepository = syncRepository,
        )

        var authCalls = 0
        var nextAuthResult: DeviceAuthResult = DeviceAuthResult.Cancelled
        val fakeAuth = object : DeviceLockAuthenticator {
            override suspend fun authenticate(
                activity: FragmentActivity?,
                title: String,
                subtitle: String,
            ): DeviceAuthResult {
                authCalls++
                return nextAuthResult
            }
        }
        var decideCalls = 0
        val countingApi = object : AgentApi by api {
            override suspend fun decide(
                approvalId: String,
                decision: Decision,
                clientDecisionId: String,
            ): Approval {
                decideCalls++
                return api.decide(approvalId, decision, clientDecisionId)
            }
        }
        val approvalsVm = createViewModel(countingApi)
        var showSettings by mutableStateOf(true)

        composeTestRule.setContent {
            RafiqTheme {
                if (showSettings) {
                    SettingsScreen(
                        viewModel = settingsVm,
                        onPairAgain = {},
                        onServerForgotten = {},
                        onOpenAbout = {},
                        onOpenFakeScenarios = {},
                        onOpenDiagnostics = {},
                    )
                } else {
                    CompositionLocalProvider(LocalDeviceLockAuthenticator provides fakeAuth) {
                        ApprovalsScreen(viewModel = approvalsVm)
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_confirm_before_approve_switch")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        val updated = runBlocking { settings.settings.first().confirmBeforeApprove }
        assertTrue(updated)

        runBlocking {
            backend.clearAll()
            backend.upsertApprovalAndEmit(
                Approval(
                    id = "appr_lock",
                    taskId = "t_lock",
                    agent = "claude-code",
                    title = "Edit secrets config",
                    kind = ApprovalKind.EDIT,
                    state = ApprovalState.PENDING,
                    createdAt = fixedNow.minus(1, ChronoUnit.MINUTES).toString(),
                    expiresAt = fixedNow.plus(20, ChronoUnit.MINUTES).toString(),
                ),
            )
            syncRepository.refresh()
        }

        showSettings = false
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_approve_appr_lock"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // First attempt cancelled -> lock requested, decide NOT called, buttons stay enabled
        composeTestRule.onNodeWithTag("approval_approve_appr_lock").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, authCalls)
        assertEquals(0, decideCalls)
        composeTestRule.onNodeWithTag("approval_approve_appr_lock").assertIsEnabled()

        // Second attempt authenticated -> lock requested, decide succeeds
        nextAuthResult = DeviceAuthResult.Authenticated
        composeTestRule.onNodeWithTag("approval_approve_appr_lock").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_status_appr_lock"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(2, authCalls)
        assertEquals(1, decideCalls)
    }

    @Test
    fun `approval storm appends new cards at end without jumping and new pill scrolls to them`() {
        runBlocking {
            backend.clearAll()
            for (i in 1..2) {
                backend.upsertApprovalAndEmit(
                    Approval(
                        id = "storm_$i",
                        taskId = "task_s",
                        agent = "claude-code",
                        title = "Initial approval #$i",
                        kind = ApprovalKind.EDIT,
                        rawInput = "line 1\nline 2\nline 3",
                        locations = listOf(Location("src/File$i.kt", i)),
                        state = ApprovalState.PENDING,
                        createdAt = fixedNow.minus((20 - i).toLong(), ChronoUnit.MINUTES).toString(),
                        expiresAt = fixedNow.plus(25, ChronoUnit.MINUTES).toString(),
                    ),
                )
            }
            syncRepository.refresh()
        }

        val vm = createViewModel()
        composeTestRule.setContent {
            RafiqTheme {
                ApprovalsScreen(viewModel = vm)
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_card_storm_1"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // First card visible on top before storm
        composeTestRule.onNodeWithTag("approval_card_storm_1").assertIsDisplayed()

        // Emit 10 storm approvals at once with newer createdAt timestamps
        runBlocking {
            for (i in 3..12) {
                backend.upsertApprovalAndEmit(
                    Approval(
                        id = "storm_$i",
                        taskId = "task_s",
                        agent = "dsh",
                        title = "Storm approval #$i",
                        kind = ApprovalKind.EXECUTE,
                        rawInput = "step $i",
                        locations = listOf(Location("src/Step$i.kt", i)),
                        state = ApprovalState.PENDING,
                        createdAt = fixedNow.plus(i.toLong(), ChronoUnit.SECONDS).toString(),
                        expiresAt = fixedNow.plus(25, ChronoUnit.MINUTES).toString(),
                    ),
                )
            }
            syncRepository.refresh()
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approvals_new_pill"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Card #1 stays anchored at top without jumping under user's finger
        composeTestRule.onNodeWithTag("approval_card_storm_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("approvals_new_pill").assertIsDisplayed()

        // Tapping the new pill scrolls to newly added cards
        composeTestRule.onNodeWithTag("approvals_new_pill").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("approval_card_storm_3"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("approval_card_storm_3").assertIsDisplayed()
    }

    @Test
    fun `history dao query is capped at last 50 resolved approvals`() {
        runBlocking {
            val dao = database.approvalDao()
            for (i in 1..60) {
                dao.upsert(
                    Approval(
                        id = "hist_$i",
                        taskId = "t_h",
                        agent = "dsh",
                        title = "History #$i",
                        kind = ApprovalKind.EDIT,
                        state = ApprovalState.APPROVED,
                        createdAt = fixedNow.minus(120, ChronoUnit.MINUTES).plusSeconds(i.toLong()).toString(),
                        expiresAt = fixedNow.plus(30, ChronoUnit.MINUTES).toString(),
                        decidedAt = fixedNow.minus(60, ChronoUnit.MINUTES).plusSeconds(i.toLong()).toString(),
                        decidedBy = "android_client",
                    ).toEntity(),
                )
            }
            val history = ApprovalsRepository(dao).observeHistory().first()
            assertEquals(50, history.size)
            assertEquals("hist_60", history.first().id)
            assertEquals("hist_11", history.last().id)
        }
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

    private class InMemorySessionStore(initial: Session?) : app.rafiq.core.contracts.SessionStore {
        private var current: Session? = initial
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }
        override suspend fun clear() {
            current = null
        }
    }
}
