package app.rafiq.di

import android.content.Context
import androidx.room.Room
import app.rafiq.BuildConfig
import app.rafiq.RafiqApplication
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.EventStream
import app.rafiq.core.contracts.PairingScanner
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.UnauthorizedReportingAgentApi
import app.rafiq.data.ai.AnthropicLlmClient
import app.rafiq.data.ai.AppToolRegistry
import app.rafiq.data.ai.KeystoreAiProviderStore
import app.rafiq.data.ai.OpenAiCompatLlmClient
import app.rafiq.data.ai.RoutingLlmClient
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.fake.FakeScenarioRunner
import app.rafiq.data.local.DataStoreSettingsRepository
import app.rafiq.data.local.KeystoreSessionStore
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.toDomain
import app.rafiq.data.net.AndroidNetworkMonitor
import app.rafiq.data.net.HttpAgentApi
import app.rafiq.data.net.NetworkMonitor
import app.rafiq.data.net.OkHttpEventStream
import app.rafiq.data.net.RafiqConnectionService
import app.rafiq.data.net.RoutingAgentApi
import app.rafiq.data.net.RoutingEventStream
import app.rafiq.data.net.StayConnectedController
import app.rafiq.data.net.StreamLifecycleCoordinator
import app.rafiq.data.pairing.CameraPairingScanner
import app.rafiq.data.push.AlarmApprovalReminders
import app.rafiq.data.push.AlertKeeper
import app.rafiq.data.push.ApprovalActionHandler
import app.rafiq.data.push.ApprovalReminderHandler
import app.rafiq.data.push.PushCatchUp
import app.rafiq.data.push.PushEndpointHandler
import app.rafiq.data.push.PushEndpointStore
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.data.push.UnifiedPushPushController
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.TaskEventsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.data.schedule.ScheduledTaskRunner
import app.rafiq.data.schedule.WorkManagerTaskScheduler
import app.rafiq.domain.PairingLinkParser
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.LlmClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val rafiqLog = RafiqLog(appContext)

    val fakeBackend: FakeBackendState by lazy { FakeBackendState() }

    val networkMonitor: NetworkMonitor by lazy { AndroidNetworkMonitor(appContext, rafiqLog) }

    private val storedSession = KeystoreSessionStore(appContext)
    val sessionMonitor = SessionMonitor(
        delegate = storedSession,
    )
    val sessionStore: SessionStore = sessionMonitor

    val settingsRepository: SettingsRepository = DataStoreSettingsRepository(appContext)

    private val fakeAgentApi: FakeAgentApi by lazy { FakeAgentApi(fakeBackend, log = rafiqLog) }
    private val fakeEventStream: FakeEventStream by lazy { FakeEventStream(fakeBackend, log = rafiqLog) }

    // Real HTTP client. Background workers (push catch-up, approval notification actions,
    // endpoint registration) use it directly so debug fake-server mode never swallows pushes.
    val httpAgentApi: HttpAgentApi = HttpAgentApi(
        sessionStore = sessionMonitor,
        log = rafiqLog,
        isDebug = BuildConfig.DEBUG,
    )

    private val okHttpEventStream: OkHttpEventStream by lazy {
        OkHttpEventStream(
            sessionStore = sessionMonitor,
            lastAppliedSeqProvider = { syncRepository.awaitLastAppliedSeq() },
            log = rafiqLog,
            isDebug = BuildConfig.DEBUG,
            networkAvailable = networkMonitor.isOnline,
        )
    }

    val agentApi: AgentApi = UnauthorizedReportingAgentApi(
        delegate = if (BuildConfig.DEBUG) {
            RoutingAgentApi(
                useFakeServer = { BuildConfig.DEBUG && settingsRepository.settings.first().useFakeServer },
                fake = { fakeAgentApi },
                real = httpAgentApi,
            )
        } else {
            httpAgentApi
        },
        onUnauthorized = { sessionMonitor.reportUnauthorized() },
    )

    val streamRetryDelayMs: StateFlow<Long?> get() = okHttpEventStream.retryDelayMs

    val eventStream: EventStream by lazy {
        if (BuildConfig.DEBUG) {
            RoutingEventStream(
                useFakeFlow = settingsRepository.settings.map { it.useFakeServer },
                fake = { fakeEventStream },
                real = okHttpEventStream,
                log = rafiqLog,
            )
        } else {
            okHttpEventStream
        }
    }

    val rafiqNotifier: RafiqNotifier by lazy {
        RafiqNotifier(
            context = appContext,
            log = rafiqLog,
            settingsRepository = settingsRepository,
            approvalLookup = { approvalId -> database.approvalDao().getById(approvalId)?.state },
            reminders = AlarmApprovalReminders(appContext, rafiqLog),
        )
    }

    val alertKeeper: AlertKeeper by lazy {
        AlertKeeper(rafiqNotifier, database.approvalDao(), database.taskDao(), rafiqLog)
    }

    // One at a time and in order: opening and closing the app quickly must not mix the two.
    private val alertScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var alertJob: Job? = null

    private fun updateAlerts(update: suspend () -> Unit) {
        val previous = alertJob
        alertJob = alertScope.launch {
            previous?.cancelAndJoin()
            try {
                update()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                rafiqLog.warn("AlertKeeper", "alerts_update_failed error=" + t::class.simpleName)
            }
        }
    }

    val approvalReminderHandler: ApprovalReminderHandler by lazy {
        ApprovalReminderHandler(
            isPaired = { sessionMonitor.load() != null },
            localApproval = { id -> database.approvalDao().getById(id)?.toDomain() },
            pendingOnServer = { httpAgentApi.approvals(pendingOnly = true) },
            notifier = rafiqNotifier,
            log = rafiqLog,
        )
    }

    val pushEndpointStore: PushEndpointStore by lazy { PushEndpointStore(appContext) }

    val unifiedPushPushController: UnifiedPushPushController by lazy {
        UnifiedPushPushController(
            context = appContext,
            agentApi = agentApi,
            sessionStore = sessionMonitor,
            settingsRepository = settingsRepository,
            endpointStore = pushEndpointStore,
            log = rafiqLog,
            activityProvider = { (appContext as? RafiqApplication)?.currentActivity },
        )
    }

    val pushController: PushController get() = unifiedPushPushController
    val pushEndpointHandler: PushEndpointHandler get() = unifiedPushPushController
    val pairingScanner: PairingScanner = CameraPairingScanner(appContext)
    val pairingLinkParser: PairingLinkParser = PairingLinkParser()

    /** Process-wide single-flight lock shared by every push catch-up worker: fetch -> apply -> notify. */
    val pushCatchUpMutex: Mutex = Mutex()

    val pushCatchUp: PushCatchUp by lazy {
        PushCatchUp(
            agentApi = httpAgentApi,
            notifier = rafiqNotifier,
            log = rafiqLog,
            syncRepository = syncRepository,
            mutex = pushCatchUpMutex,
        )
    }

    val approvalActionHandler: ApprovalActionHandler by lazy {
        ApprovalActionHandler(
            context = appContext,
            sessionStore = sessionMonitor,
            decide = { approvalId, decision, clientDecisionId ->
                httpAgentApi.decide(approvalId, decision, clientDecisionId)
            },
            notifier = rafiqNotifier,
            log = rafiqLog,
            settingsRepository = settingsRepository,
        )
    }

    val database: RafiqDatabase by lazy {
        Room.databaseBuilder(
            appContext,
            RafiqDatabase::class.java,
            "rafiq.db",
        )
            .addMigrations(
                RafiqDatabase.MIGRATION_1_2,
                RafiqDatabase.MIGRATION_2_3,
                // Runs once, on Room's own background thread.
                RafiqDatabase.migration3To4 {
                    runCatching { runBlocking { storedSession.load() } }.getOrNull()?.serverId
                },
            )
            .build()
    }

    private val _lastEventAtMs = MutableStateFlow<Long?>(null)

    /** When this process last received events from the server; shown in Diagnostics. */
    val lastEventAtMs: StateFlow<Long?> = _lastEventAtMs.asStateFlow()

    val syncRepository: SyncRepository by lazy {
        SyncRepository(
            database = database,
            settingsRepository = settingsRepository,
            agentApi = agentApi,
            eventStream = eventStream,
            log = rafiqLog,
            onEventsApplied = { events ->
                if (events.isNotEmpty()) _lastEventAtMs.value = System.currentTimeMillis()
                rafiqNotifier.notifyForBackgroundEvents(events)
            },
            isOnline = {
                // The debug fake server lives inside the app and needs no network.
                networkMonitor.isOnline.value ||
                    (BuildConfig.DEBUG && settingsRepository.settings.first().useFakeServer)
            },
        )
    }

    val streamLifecycleCoordinator: StreamLifecycleCoordinator by lazy {
        StreamLifecycleCoordinator(
            syncRepository = syncRepository,
            sessionStore = sessionMonitor,
            log = rafiqLog,
            onAppForeground = {
                updateAlerts { alertKeeper.onAppForeground() }
                stayConnectedController.onAppForeground()
            },
            onAppBackground = {
                updateAlerts { alertKeeper.onAppBackground() }
                stayConnectedController.onAppBackground()
            },
            keepStreamInBackground = { stayConnectedController.keepsStreamInBackground },
        )
    }

    val stayConnectedController: StayConnectedController by lazy {
        StayConnectedController(
            settings = settingsRepository.settings,
            session = sessionMonitor.session,
            sessionInitialized = sessionMonitor.initialized,
            isUnauthorized = sessionMonitor.isUnauthorized,
            streamState = eventStream.state,
            launcher = RafiqConnectionService.launcher(appContext),
            startStream = { syncRepository.refreshOrStartStream() },
            stopStream = { syncRepository.stop() },
            onUnauthorizedInBackground = { rafiqNotifier.postSignedOut() },
            log = rafiqLog,
        )
    }

    val fakeScenarioRunner: FakeScenarioRunner by lazy {
        FakeScenarioRunner(
            backend = fakeBackend,
            syncRepository = syncRepository,
            settingsRepository = settingsRepository,
            log = rafiqLog,
            onScenarioReset = { sessionMonitor.clearUnauthorized() },
        )
    }

    val tasksRepository: TasksRepository by lazy {
        TasksRepository(database.taskDao())
    }

    val approvalsRepository: ApprovalsRepository by lazy {
        ApprovalsRepository(database.approvalDao())
    }

    val chatRepository: ChatRepository by lazy {
        ChatRepository(database.chatMessageDao(), syncRepository)
    }

    val taskEventsRepository: TaskEventsRepository by lazy {
        TaskEventsRepository(database.eventDao())
    }

    val aiProviderStore: AiProviderStore by lazy {
        KeystoreAiProviderStore(appContext)
    }

    val llmClient: LlmClient by lazy {
        RoutingLlmClient(
            openAiCompat = OpenAiCompatLlmClient(
                isDebug = BuildConfig.DEBUG,
                log = rafiqLog,
            ),
            anthropic = AnthropicLlmClient(
                isDebug = BuildConfig.DEBUG,
                log = rafiqLog,
            ),
            isDebug = BuildConfig.DEBUG,
        )
    }

    val taskScheduler: WorkManagerTaskScheduler by lazy {
        WorkManagerTaskScheduler(
            context = appContext,
            dao = database.scheduledTaskDao(),
            currentServerId = { sessionStore.load()?.serverId },
        )
    }

    val scheduledTaskRunner: ScheduledTaskRunner by lazy {
        ScheduledTaskRunner(
            dao = database.scheduledTaskDao(),
            currentServerId = { sessionStore.load()?.serverId },
            agentApi = agentApi,
            text = { appContext.getString(it) },
            alert = { scheduled, message ->
                rafiqNotifier.postScheduledTaskProblem(scheduled.id, scheduled.title, message)
            },
            onStarted = { syncRepository.refresh() },
            log = rafiqLog,
        )
    }

    val appToolRegistry: AppToolRegistry by lazy {
        AppToolRegistry(
            agentApi = agentApi,
            syncRepository = syncRepository,
            taskScheduler = taskScheduler,
        )
    }
}
