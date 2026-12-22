package app.rafiq.data.net

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Starts the sync stream when the app comes to the foreground and stops it
 * 30 seconds after the app goes to the background via [ProcessLifecycleOwner], unless Stay
 * connected keeps it open ([keepStreamInBackground]).
 */
class StreamLifecycleCoordinator(
    private val syncRepository: SyncRepository,
    private val sessionStore: SessionStore,
    private val log: RafiqLog = RafiqLog(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val backgroundStopDelayMs: Long = BACKGROUND_STOP_DELAY_MS,
    private val onAppForeground: (() -> Unit)? = null,
    private val onAppBackground: (() -> Unit)? = null,
    private val keepStreamInBackground: () -> Boolean = { false },
) : DefaultLifecycleObserver {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var backgroundStopJob: Job? = null
    private var foregroundStartJob: Job? = null

    override fun onStart(owner: LifecycleOwner) {
        try {
            onAppForeground?.invoke()
        } catch (t: Throwable) {
            log.warn(TAG, "onAppForeground failed: ${t::class.simpleName}: ${t.message ?: ""}")
        }
        backgroundStopJob?.cancel()
        backgroundStopJob = null

        foregroundStartJob?.cancel()
        foregroundStartJob = scope.launch {
            val session = sessionStore.load()
            if (session == null) {
                return@launch
            }
            try {
                syncRepository.refreshOrStartStream()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                log.warn(
                    TAG,
                    "Foreground sync failed: ${t::class.simpleName}: ${t.message ?: ""}",
                )
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        onAppBackground?.invoke()
        if (keepStreamInBackground()) {
            // The connection service owns the stream now and stops it when the service ends.
            log.info(TAG, "App backgrounded; Stay connected keeps the EventStream open")
            return
        }
        foregroundStartJob?.cancel()
        foregroundStartJob = null

        backgroundStopJob?.cancel()
        backgroundStopJob = scope.launch {
            delay(backgroundStopDelayMs)
            log.info(
                TAG,
                "App backgrounded for ${backgroundStopDelayMs / 1000L}s; stopping EventStream",
            )
            syncRepository.stop()
        }
    }

    companion object {
        private const val TAG = "StreamLifecycle"
        const val BACKGROUND_STOP_DELAY_MS = 30_000L
    }
}
