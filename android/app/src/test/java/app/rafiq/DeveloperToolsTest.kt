package app.rafiq

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.NewTaskRequest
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
import app.rafiq.data.fake.FakeScenario
import app.rafiq.data.fake.FakeScenarioRunner
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.push.NoPushController
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.DiagnosticsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeveloperToolsTest {

    private lateinit var database: RafiqDatabase
    private lateinit var settings: InMemorySettings
    private lateinit var log: RafiqLog
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var stream: FakeEventStream
    private lateinit var syncRepository: SyncRepository
    private lateinit var runner: FakeScenarioRunner
    private lateinit var tasksRepository: TasksRepository
    private lateinit var approvalsRepository: ApprovalsRepository
    private lateinit var chatRepository: ChatRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = InMemorySettings()
        log = RafiqLog()
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined, log)
        stream = FakeEventStream(backend, Dispatchers.Unconfined, log)
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = stream,
            log = log,
            ioDispatcher = Dispatchers.Unconfined,
        )
        runner = FakeScenarioRunner(
            backend = backend,
            syncRepository = syncRepository,
            settingsRepository = settings,
            log = log,
            dispatcher = Dispatchers.Unconfined,
            stepDelayMs = 0L,
            stormStepDelayMs = 0L,
            disconnectIntervalMs = 20_000L,
        )
        tasksRepository = TasksRepository(database.taskDao())
        approvalsRepository = ApprovalsRepository(database.approvalDao())
        chatRepository = ChatRepository(database.chatMessageDao(), syncRepository)
    }

    @After
    fun tearDown() {
        syncRepository.stop()
        database.close()
    }

    @Test
    fun `rafiq log keeps last 300 lines and redacts tokens and pairing codes`() {
        for (i in 1..400) {
            log.info("Test", "line $i Bearer super_secret_token token=abc123 rafiq://pair?v=1&c=PAIR999")
        }
        val lines = log.lastLines(300)
        assertEquals(300, lines.size)
        assertTrue(lines.first().contains("line 101"))
        assertTrue(lines.last().contains("line 400"))
        assertTrue(lines.none { it.contains("super_secret_token") })
        assertTrue(lines.none { it.contains("abc123") })
        assertTrue(lines.none { it.contains("PAIR999") })
    }

    @Test
    fun `scenario runner ignores scenarios when useFakeServer is false`() = runTest {
        settings.setUseFakeServer(false)
        runner.run(FakeScenario.BUSY_DAY)
        assertEquals(0, tasksRepository.observeTasks().first().size)
    }

    @Test
    fun `busy day creates 6 tasks across all states and 3 pending approvals with 6000 char input and 4 locations`() = runTest {
        runner.run(FakeScenario.BUSY_DAY)

        val tasks = tasksRepository.observeTasks().first()
        assertEquals(6, tasks.size)
        assertEquals(TaskState.entries.toSet(), tasks.map { it.state }.toSet())

        val approvals = approvalsRepository.observePending().first()
        assertEquals(3, approvals.size)
        assertEquals(
            setOf(ApprovalKind.EDIT, ApprovalKind.EXECUTE, ApprovalKind.DELETE),
            approvals.map { it.kind }.toSet(),
        )
        assertTrue(approvals.any { (it.rawInput?.length ?: 0) == 6000 })
        assertTrue(approvals.any { it.locations.size == 4 })
    }

    @Test
    fun `arabic and english scenario includes mixed title and arabic report with code block`() = runTest {
        runner.run(FakeScenario.ARABIC_AND_ENGLISH)

        val tasks = tasksRepository.observeTasks().first()
        assertTrue(tasks.any { it.title == "أصلح الـ crash في MainActivity.kt" })

        val messages = chatRepository.observeMessages().first()
        assertTrue(messages.any { it.message.text.contains("```kotlin") })

        val events = database.eventDao().getLatest(50)
        assertTrue(events.any { it.kind == EventKinds.TASK_REPORT && it.dataJson.contains("```kotlin") })
    }

    @Test
    fun `big diff scenario produces 12 files with added deleted renamed 3000 line file and 400 char line`() = runTest {
        runner.run(FakeScenario.BIG_DIFF)

        val tasks = tasksRepository.observeTasks().first()
        val task = tasks.single()
        assertEquals(TaskState.NEEDS_YOU, task.state)

        val diff = api.diff(task.id)
        assertEquals(12, diff.files.size)
        assertTrue(diff.files.any { it.status == "added" })
        assertTrue(diff.files.any { it.status == "deleted" })
        assertTrue(diff.files.any { it.status == "renamed" })
        assertTrue(diff.files.any { it.patch.lines().size == 3000 })
        assertTrue(diff.files.any { file -> file.patch.lines().any { it.length == 400 } })
    }

    @Test
    fun `approval storm produces 10 approvals across 3 tasks`() = runTest {
        runner.run(FakeScenario.APPROVAL_STORM)

        val tasks = tasksRepository.observeTasks().first()
        assertEquals(3, tasks.size)

        val approvals = approvalsRepository.observePending().first()
        assertEquals(10, approvals.size)
        assertEquals(3, approvals.map { it.taskId }.toSet().size)
    }

    @Test
    fun `disconnects scenario configures 20s drop interval and dedupes duplicate event`() = runTest {
        runner.run(FakeScenario.DISCONNECTS)

        assertEquals(null, runner.state.value.lastError)
        assertEquals(20_000L, backend.disconnectIntervalMs)
        val events = database.eventDao().getLatest(50)
        // task.created + task.updated stored; duplicate event skipped
        assertEquals(2, events.size)
        assertTrue(log.lastLines(300).any { it.contains("Skipped 1 duplicate") })
    }

    @Test
    fun `server revoked scenario causes every api call to return 401 and sets stream unauthorized`() = runTest {
        runner.run(FakeScenario.SERVER_REVOKED_ME)

        assertEquals(ConnState.UNAUTHORIZED, stream.state.value)

        val calls = listOf<suspend () -> Unit>(
            { api.health("http://localhost") },
            { api.tasks() },
            { api.approvals() },
            { api.startTask(NewTaskRequest("t", "p", "dsh", "r")) },
            { api.eventsSince(0) },
            { api.agents() },
        )
        for (call in calls) {
            var caught: ApiException? = null
            try {
                call()
            } catch (e: ApiException) {
                caught = e
            }
            assertEquals("unauthorized", caught?.code)
            assertEquals(401, caught?.httpStatus)
        }
    }

    @Test
    fun `diagnostics report includes metadata and never exposes session token`() = runTest {
        val secretToken = "tok_ultra_secret_do_not_leak"
        val sessionStore = object : SessionStore {
            override suspend fun load(): Session = Session(
                baseUrl = "https://rafiq.home.arpa",
                serverId = "srv_99",
                serverName = "home-box",
                deviceId = "dev_42",
                token = secretToken,
            )
            override suspend fun save(session: Session) {}
            override suspend fun clear() {}
        }
        val vm = DiagnosticsViewModel(
            settingsRepository = settings,
            sessionStore = sessionStore,
            eventStream = stream,
            pushController = NoPushController(),
            database = database,
            rafiqLog = log,
            fakeBackend = backend,
        )
        val report = vm.formatReport(vm.uiState.first())
        assertFalse(report.contains(secretToken))
        assertTrue(report.contains("server_mode:"))
        assertTrue(report.contains("last_seq:"))
        assertTrue(report.contains("cached_tasks:"))

        val active = vm.uiState.first().copy(
            pushState = PushState.Active(PushMode.NTFY, "https://push.example/private-topic"),
        )
        assertFalse(vm.formatReport(active).contains("private-topic"))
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
