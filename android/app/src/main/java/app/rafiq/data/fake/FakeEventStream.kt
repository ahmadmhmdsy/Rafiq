package app.rafiq.data.fake

import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventStream
import app.rafiq.data.RafiqLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class FakeEventStream(
    private val backend: FakeBackendState,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val log: RafiqLog = RafiqLog(),
) : EventStream {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var streamJob: Job? = null

    private val _state = MutableStateFlow(ConnState.DISCONNECTED)
    override val state: StateFlow<ConnState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 128)
    override val events: SharedFlow<Event> = _events.asSharedFlow()

    override fun start(sinceSeq: Long) {
        streamJob?.cancel()
        streamJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var resumeSeq = sinceSeq
            while (isActive) {
                if (backend.isRevoked) {
                    _state.value = ConnState.UNAUTHORIZED
                    log.warn(TAG, "Stream unauthorized (401)")
                    return@launch
                }

                _state.value = ConnState.CONNECTING
                log.info(TAG, "Connecting stream sinceSeq=$resumeSeq")

                val liveChannel = Channel<Event>(Channel.UNLIMITED)
                val liveCollector = launch(start = CoroutineStart.UNDISPATCHED) {
                    backend.liveEvents.collect { liveChannel.send(it) }
                }

                var shouldReconnect = false
                try {
                    val replay = backend.mutex.withLock {
                        backend.events.filter { it.seq > resumeSeq }.toList()
                    }
                    val maxReplaySeq = replay.lastOrNull()?.seq ?: resumeSeq

                    _state.value = ConnState.CONNECTED
                    log.info(TAG, "Stream connected (replaying ${replay.size} event(s))")

                    for (event in replay) {
                        if (event.seq > resumeSeq) {
                            resumeSeq = event.seq
                        }
                        _events.emit(event)
                    }

                    // Drain any events buffered during replay snapshot that are already included in replay.
                    while (true) {
                        val buffered = liveChannel.tryReceive().getOrNull() ?: break
                        if (buffered.seq > maxReplaySeq) {
                            if (buffered.seq > resumeSeq) {
                                resumeSeq = buffered.seq
                            }
                            _events.emit(buffered)
                        }
                    }

                    val intervalMs = backend.disconnectIntervalMs
                    if (intervalMs == null) {
                        for (event in liveChannel) {
                            if (backend.isRevoked) {
                                _state.value = ConnState.UNAUTHORIZED
                                log.warn(TAG, "Stream unauthorized (401)")
                                return@launch
                            }
                            if (event.seq > resumeSeq) {
                                resumeSeq = event.seq
                            }
                            _events.emit(event)
                        }
                        return@launch
                    } else {
                        withTimeoutOrNull(intervalMs) {
                            for (event in liveChannel) {
                                if (backend.isRevoked) {
                                    _state.value = ConnState.UNAUTHORIZED
                                    return@withTimeoutOrNull
                                }
                                if (event.seq > resumeSeq) {
                                    resumeSeq = event.seq
                                }
                                _events.emit(event)
                            }
                        }
                        if (backend.isRevoked) {
                            _state.value = ConnState.UNAUTHORIZED
                            log.warn(TAG, "Stream unauthorized (401)")
                            return@launch
                        }
                        shouldReconnect = true
                    }
                } finally {
                    liveCollector.cancel()
                    liveChannel.close()
                }

                if (shouldReconnect) {
                    _state.value = ConnState.DISCONNECTED
                    log.warn(TAG, "Simulated disconnect at seq=$resumeSeq; reconnecting in 1s")
                    delay(RECONNECT_BACKOFF_MS)
                }
            }
        }
    }

    override fun stop() {
        val job = streamJob ?: return
        streamJob = null
        if (!job.isActive) return
        job.cancel()
        if (_state.value != ConnState.UNAUTHORIZED) {
            _state.value = ConnState.DISCONNECTED
        }
        log.info(TAG, "Stream stopped")
    }

    companion object {
        private const val TAG = "FakeEventStream"
        private const val RECONNECT_BACKOFF_MS = 1_000L
    }
}
