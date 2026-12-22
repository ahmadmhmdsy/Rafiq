package app.rafiq.data.net

import app.rafiq.BuildConfig
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventStream
import app.rafiq.data.RafiqLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Routes stream state/events to the fake or real stream without constructing the fake stream
 * unless fake mode is actually selected. Only the active stream is ever started/stopped.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoutingEventStream(
    useFakeFlow: Flow<Boolean>,
    private val fake: () -> EventStream,
    private val real: EventStream,
    private val log: RafiqLog = RafiqLog(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : EventStream {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val effectiveFakeFlow: Flow<Boolean> = useFakeFlow
        .map { BuildConfig.DEBUG && it }
        .distinctUntilChanged()

    private val lock = Any()
    private val selectedFake = MutableStateFlow(false)
    private var fakeInstance: EventStream? = null
    private var activeFake: EventStream? = null
    private var activeReal: EventStream? = null
    private var initialized = false
    private var started = false
    private var hasActivated = false
    private var startJob: Job? = null

    @Volatile
    private var lastSeenSeq = 0L

    init {
        scope.launch {
            effectiveFakeFlow.collect { nextUseFake ->
                var switched = false
                synchronized(lock) {
                    val previous = selectedFake.value
                    if (!initialized) {
                        initialized = true
                        selectedFake.value = nextUseFake
                    } else if (previous != nextUseFake) {
                        selectedFake.value = nextUseFake
                        if (started && hasActivated) {
                            val old = if (previous) activeFake else activeReal
                            if (old != null && old !== streamFor(nextUseFake)) {
                                old.stop()
                            }
                            val nextStream = streamFor(nextUseFake)
                            setActive(nextUseFake, nextStream)
                            nextStream.start(lastSeenSeq)
                            switched = true
                        }
                    }
                }
                if (switched) {
                    log.info(TAG, "Switched active EventStream -> ${if (nextUseFake) "fake" else "real"}")
                }
            }
        }
    }

    private fun streamFor(useFake: Boolean): EventStream {
        if (!useFake) return real
        return fakeInstance ?: fake().also { fakeInstance = it }
    }

    private fun setActive(useFake: Boolean, stream: EventStream) {
        if (useFake) {
            activeFake = stream
            activeReal = null
        } else {
            activeReal = stream
            activeFake = null
        }
    }

    override val state: StateFlow<ConnState> = selectedFake
        .flatMapLatest { useFake -> if (useFake) streamFor(true).state else real.state }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = ConnState.DISCONNECTED,
        )

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 256)
    override val events: SharedFlow<Event> = _events.asSharedFlow()

    init {
        scope.launch {
            selectedFake
                .flatMapLatest { useFake -> if (useFake) streamFor(true).events else real.events }
                .collect { event ->
                    if (event.seq > lastSeenSeq) lastSeenSeq = event.seq
                    _events.emit(event)
                }
        }
    }

    override fun start(sinceSeq: Long) {
        startJob?.cancel()
        synchronized(lock) {
            started = true
            hasActivated = false
            lastSeenSeq = sinceSeq
        }
        startJob = scope.launch {
            val firstUseFake = effectiveFakeFlow.first()
            synchronized(lock) {
                if (!started) return@launch
                if (!initialized) {
                    initialized = true
                    selectedFake.value = firstUseFake
                }
                val useFake = if (initialized) selectedFake.value else firstUseFake
                val stream = streamFor(useFake)
                setActive(useFake, stream)
                hasActivated = true
                stream.start(sinceSeq)
            }
        }
    }

    override fun stop() {
        startJob?.cancel()
        startJob = null
        synchronized(lock) {
            started = false
            hasActivated = false
            lastSeenSeq = 0L
            activeFake?.stop()
            activeReal?.stop()
            activeFake = null
            activeReal = null
        }
    }

    companion object {
        private const val TAG = "RoutingEventStream"
    }
}
