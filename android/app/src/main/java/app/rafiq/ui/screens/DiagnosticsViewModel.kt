package app.rafiq.ui.screens

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.BuildConfig
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.EventStream
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.data.net.StayConnectedState
import app.rafiq.data.push.PushDelivery
import app.rafiq.data.push.PushDeliveryControl
import app.rafiq.data.push.PushService
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit

data class DiagnosticsUiState(
    val useFakeServer: Boolean = true,
    val baseUrl: String? = null,
    val serverId: String? = null,
    val serverName: String? = null,
    val deviceId: String? = null,
    val eventStreamState: ConnState = ConnState.DISCONNECTED,
    val lastSeq: Long = 0L,
    val cachedTasks: Int = 0,
    val cachedApprovals: Int = 0,
    val cachedEvents: Int = 0,
    val pushMode: PushMode = PushMode.NONE,
    val pushState: PushState = PushState.Off,
    val appVersion: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    val logLines: List<String> = emptyList(),
    val pushService: PushService? = null,
    val stayConnected: Boolean = false,
    val serviceRunning: Boolean = false,
    val lastEventAt: String? = null,
)

class DiagnosticsViewModel(
    settingsRepository: SettingsRepository,
    private val sessionStore: SessionStore,
    eventStream: EventStream,
    pushController: PushController,
    database: RafiqDatabase,
    private val rafiqLog: RafiqLog,
    private val fakeBackend: FakeBackendState,
    pushDelivery: PushDeliveryControl? = null,
    stayConnected: Flow<StayConnectedState> = flowOf(StayConnectedState()),
    lastEventAtMs: Flow<Long?> = flowOf(null),
) : ViewModel() {

    private val sessionFlow = MutableStateFlow<Session?>(null)

    init {
        viewModelScope.launch {
            sessionFlow.value = sessionStore.load()
        }
    }

    private val countsFlow = combine(
        database.taskDao().observeCount(),
        database.approvalDao().observeCount(),
        database.eventDao().observeCount(),
    ) { tasks, approvals, events ->
        Triple(tasks, approvals, events)
    }

    private val connectionFlow = combine(
        settingsRepository.settings,
        sessionFlow,
        eventStream.state,
        pushController.state,
        pushDelivery?.delivery ?: flowOf(PushDelivery()),
    ) { settings, session, connState, pushState, delivery ->
        ConnectionSnapshot(settings, session, connState, pushState, delivery.current)
    }

    val uiState: StateFlow<DiagnosticsUiState> = combine(
        connectionFlow,
        countsFlow,
        rafiqLog.lines,
        stayConnected,
        lastEventAtMs,
    ) { conn, counts, logs, service, lastEvent ->
        val settings = conn.settings
        val session = conn.session
        val useFake = settings.useFakeServer
        DiagnosticsUiState(
            useFakeServer = useFake,
            baseUrl = session?.baseUrl ?: if (useFake) fakeBackend.baseUrl else null,
            serverId = session?.serverId ?: if (useFake) fakeBackend.serverId else null,
            serverName = session?.serverName ?: if (useFake) fakeBackend.serverName else null,
            deviceId = session?.deviceId ?: if (useFake) "dev_android_1" else null,
            eventStreamState = conn.connState,
            lastSeq = settings.lastSeq,
            cachedTasks = counts.first,
            cachedApprovals = counts.second,
            cachedEvents = counts.third,
            pushMode = settings.pushMode,
            pushState = conn.pushState,
            pushService = conn.pushService,
            logLines = logs.takeLast(RafiqLog.DIAGNOSTICS_LIMIT),
            stayConnected = settings.keepConnectedInBackground,
            serviceRunning = service.serviceRunning,
            lastEventAt = lastEvent?.let { Instant.ofEpochMilli(it).truncatedTo(ChronoUnit.SECONDS).toString() },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DiagnosticsUiState(),
    )

    fun formatReport(state: DiagnosticsUiState): String = buildString {
        appendLine("RafiqSham Diagnostics Report")
        appendLine("========================")
        appendLine("server_mode: ${if (state.useFakeServer) "fake" else "real"}")
        appendLine("base_url: ${state.baseUrl ?: "none"}")
        appendLine("server_id: ${state.serverId ?: "none"}")
        appendLine("server_name: ${state.serverName ?: "none"}")
        appendLine("device_id: ${state.deviceId ?: "none"}")
        appendLine("event_stream_state: ${state.eventStreamState.name}")
        appendLine("last_seq: ${state.lastSeq}")
        appendLine("last_event_at: ${state.lastEventAt ?: "none"}")
        appendLine("stay_connected: ${state.stayConnected}")
        appendLine("service_running: ${state.serviceRunning}")
        appendLine("cached_tasks: ${state.cachedTasks}")
        appendLine("cached_approvals: ${state.cachedApprovals}")
        appendLine("cached_events: ${state.cachedEvents}")
        appendLine("push_mode: ${state.pushMode.name.lowercase()}")
        appendLine("push_state: ${formatPushState(state.pushState)}")
        appendLine("push_service: ${state.pushService?.let { if (it.isGoogle) "google" else it.id } ?: "none"}")
        appendLine("app_version: ${state.appVersion}")
        appendLine("android_version: ${state.androidVersion}")
        appendLine()
        appendLine("Logs (last ${state.logLines.size} lines):")
        if (state.logLines.isEmpty()) {
            appendLine("(empty)")
        } else {
            for (line in state.logLines) {
                appendLine(line)
            }
        }
    }

    private fun formatPushState(state: PushState): String = when (state) {
        PushState.Off -> "Off"
        PushState.Registering -> "Registering"
        is PushState.Active -> "Active(${state.mode.name.lowercase()}, ${endpointHost(state.endpoint)})"
        is PushState.Failed -> "Failed(${state.reason})"
    }

    /** The full endpoint is a private address, and this report is meant to be shared. */
    private fun endpointHost(endpoint: String?): String =
        endpoint?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: "none"

    private data class ConnectionSnapshot(
        val settings: app.rafiq.domain.AppSettings,
        val session: Session?,
        val connState: ConnState,
        val pushState: PushState,
        val pushService: PushService?,
    )

    companion object {
        fun factory(
            settingsRepository: SettingsRepository,
            sessionStore: SessionStore,
            eventStream: EventStream,
            pushController: PushController,
            database: RafiqDatabase,
            rafiqLog: RafiqLog,
            fakeBackend: FakeBackendState,
            pushDelivery: PushDeliveryControl? = null,
            stayConnected: Flow<StayConnectedState> = flowOf(StayConnectedState()),
            lastEventAtMs: Flow<Long?> = flowOf(null),
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = DiagnosticsViewModel(
                settingsRepository = settingsRepository,
                sessionStore = sessionStore,
                eventStream = eventStream,
                pushController = pushController,
                database = database,
                rafiqLog = rafiqLog,
                fakeBackend = fakeBackend,
                pushDelivery = pushDelivery,
                stayConnected = stayConnected,
                lastEventAtMs = lastEventAtMs,
            ) as T
        }
    }
}
