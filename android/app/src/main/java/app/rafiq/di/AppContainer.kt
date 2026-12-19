package app.rafiq.di

import android.content.Context
import androidx.room.Room
import app.rafiq.BuildConfig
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
import app.rafiq.data.net.HttpAgentApi
import app.rafiq.data.net.OkHttpEventStream
import app.rafiq.data.net.RoutingAgentApi
import app.rafiq.data.net.RoutingEventStream
import app.rafiq.data.net.StreamLifecycleCoordinator
import app.rafiq.data.pairing.UnavailablePairingScanner
import app.rafiq.data.push.NoPushController
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.ChatRepository
import app.rafiq.data.repository.TaskEventsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.data.schedule.TaskScheduler
import app.rafiq.data.schedule.WorkManagerTaskScheduler
import app.rafiq.domain.PairingLinkParser
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.LlmClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val rafiqLog = RafiqLog()

    val fakeBackend = FakeBackendState()

    val sessionMonitor = SessionMonitor(
        delegate = KeystoreSessionStore(appContext),
    )
    val sessionStore: SessionStore = sessionMonitor

    val settingsRepository: SettingsRepository = DataStoreSettingsRepository(appContext)

    private val fakeAgentApi: FakeAgentApi = FakeAgentApi(fakeBackend, log = rafiqLog)
    private val fakeEventStream: FakeEventStream = FakeEventStream(fakeBackend, log = rafiqLog)

    private val httpAgentApi: HttpAgentApi = HttpAgentApi(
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
        )
    }

    val agentApi: AgentApi = UnauthorizedReportingAgentApi(
        delegate = if (BuildConfig.DEBUG) {
            RoutingAgentApi(
                useFakeServer = { BuildConfig.DEBUG && settingsRepository.settings.first().useFakeServer },
                fake = fakeAgentApi,
                real = httpAgentApi,
            )
        } else {
            httpAgentApi
        },
        onUnauthorized = { sessionMonitor.reportUnauthorized() },
    )

    val eventStream: EventStream by lazy {
        if (BuildConfig.DEBUG) {
            RoutingEventStream(
                useFakeFlow = settingsRepository.settings.map { it.useFakeServer },
                fake = fakeEventStream,
                real = okHttpEventStream,
                log = rafiqLog,
            )
        } else {
            okHttpEventStream
        }
    }

    val pushController: PushController = NoPushController()
    val pairingScanner: PairingScanner = UnavailablePairingScanner()
    val pairingLinkParser: PairingLinkParser = PairingLinkParser()

    val database: RafiqDatabase by lazy {
        Room.databaseBuilder(
            appContext,
            RafiqDatabase::class.java,
            "rafiq.db",
        )
            .addMigrations(
                RafiqDatabase.MIGRATION_1_2,
                RafiqDatabase.MIGRATION_2_3,
            )
            .build()
    }

    val syncRepository: SyncRepository by lazy {
        SyncRepository(
            database = database,
            settingsRepository = settingsRepository,
            agentApi = agentApi,
            eventStream = eventStream,
            log = rafiqLog,
        )
    }

    val streamLifecycleCoordinator: StreamLifecycleCoordinator by lazy {
        StreamLifecycleCoordinator(
            syncRepository = syncRepository,
            sessionStore = sessionMonitor,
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

    val taskScheduler: TaskScheduler by lazy {
        WorkManagerTaskScheduler(
            context = appContext,
            dao = database.scheduledTaskDao(),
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
