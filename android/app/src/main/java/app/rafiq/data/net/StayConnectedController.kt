package app.rafiq.data.net

import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Session
import app.rafiq.data.RafiqLog
import app.rafiq.domain.AppSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class StayConnectedState(
    val serviceRunning: Boolean = false,
    /** Android refused to start the service; shown in Settings until a start works. */
    val startFailed: Boolean = false,
)

/** Starts and stops [RafiqConnectionService]; replaced in tests. */
interface ConnectionServiceLauncher {
    fun start()
    fun stop()
}

/**
 * Decides when [RafiqConnectionService] runs. The service only keeps the process alive: events
 * still arrive over the one shared EventStream, so there is never a second WebSocket.
 *
 * It starts while the app is visible (or after a phone restart), because Android refuses to start
 * a foreground service from the background. It stops when the setting is turned off, the phone is
 * no longer paired, or the server answers 401.
 *
 * Not thread safe: every public function must be called on the thread of [dispatcher]
 * (the main thread in the app).
 */
class StayConnectedController(
    settings: Flow<AppSettings>,
    session: Flow<Session?>,
    sessionInitialized: Flow<Boolean>,
    isUnauthorized: Flow<Boolean>,
    streamState: Flow<ConnState>,
    private val launcher: ConnectionServiceLauncher,
    private val startStream: suspend () -> Unit,
    private val stopStream: () -> Unit,
    private val onUnauthorizedInBackground: () -> Unit = {},
    private val log: RafiqLog = RafiqLog(),
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _state = MutableStateFlow(StayConnectedState())
    val state: StateFlow<StayConnectedState> = _state.asStateFlow()

    private var appVisible = false
    private var starting = false
    private var stopReason: String? = null

    /** Null until the saved settings and session are loaded; then why the service must not run. */
    private val blocked = MutableStateFlow<Blocked?>(null)

    private data class Blocked(val reason: String?)

    private val running: Boolean get() = _state.value.serviceRunning

    /** True while the background connection must survive the app leaving the screen. */
    val keepsStreamInBackground: Boolean
        get() = starting || (running && stopReason == null)

    init {
        scope.launch {
            combine(settings, session, sessionInitialized, isUnauthorized, streamState) {
                    current, savedSession, initialized, unauthorized, stream ->
                if (!initialized) {
                    null
                } else {
                    Blocked(
                        when {
                            !current.keepConnectedInBackground -> REASON_SETTING_OFF
                            savedSession == null -> REASON_UNPAIRED
                            unauthorized || stream == ConnState.UNAUTHORIZED -> REASON_UNAUTHORIZED
                            else -> null
                        },
                    )
                }
            }.distinctUntilChanged().collect {
                blocked.value = it
                if (it?.reason == REASON_SETTING_OFF) _state.value = _state.value.copy(startFailed = false)
                evaluate()
            }
        }
    }

    fun onAppForeground() {
        appVisible = true
        evaluate()
    }

    fun onAppBackground() {
        appVisible = false
    }

    /** Phone restart or app update: Android allows a start here although no screen is open. */
    suspend fun startAfterBoot() {
        val reason = blocked.filterNotNull().first().reason
        if (reason != null) {
            log.info(TAG, "fgs_boot_skipped reason=$reason")
            return
        }
        start()
    }

    private fun evaluate() {
        val current = blocked.value ?: return
        when {
            current.reason == null && appVisible -> start()
            // A stop before the service reached the foreground crashes the app on Android,
            // so it waits for onServiceStarted, which evaluates again.
            current.reason != null && running && stopReason == null -> {
                stopReason = current.reason
                launcher.stop()
            }
        }
    }

    private fun start() {
        if (running || starting) return
        starting = true
        try {
            launcher.start()
        } catch (e: Exception) {
            onStartRefused(e)
        }
    }

    fun onServiceStarted() {
        starting = false
        if (!running) {
            stopReason = null
            log.info(TAG, "fgs_started visible=$appVisible")
        }
        _state.value = StayConnectedState(serviceRunning = true)
        evaluate()
        // After a phone restart or a killed process no screen started the stream.
        if (!appVisible && stopReason == null) {
            scope.launch {
                blocked.filterNotNull().first()
                if (keepsStreamInBackground && !appVisible) startStream()
            }
        }
    }

    fun onStartRefused(error: Throwable) {
        starting = false
        log.error(TAG, "fgs_start_refused", error)
        _state.value = StayConnectedState(serviceRunning = false, startFailed = true)
        if (!appVisible) stopStream()
    }

    fun onServiceDestroyed() {
        val wasRunning = running
        val reason = stopReason ?: REASON_SYSTEM
        starting = false
        stopReason = null
        if (!wasRunning) return
        log.info(TAG, "fgs_stopped reason=$reason")
        _state.value = _state.value.copy(serviceRunning = false)
        if (!appVisible) {
            stopStream()
            if (reason == REASON_UNAUTHORIZED) onUnauthorizedInBackground()
        }
        // The setting may have been turned on again while the old service was closing.
        evaluate()
    }

    companion object {
        private const val TAG = "StayConnected"
        const val REASON_SETTING_OFF = "setting_off"
        const val REASON_UNPAIRED = "unpaired"
        const val REASON_UNAUTHORIZED = "unauthorized"
        const val REASON_SYSTEM = "system"
    }
}
