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

@OptIn(ExperimentalCoroutinesApi::class)
class RoutingEventStream(
    useFakeFlow: Flow<Boolean>,
    private val fake: EventStream,
    private val real: EventStream,
    private val log: RafiqLog = RafiqLog(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : EventStream {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val effectiveFakeFlow: Flow<Boolean> = useFakeFlow
        .map { BuildConfig.DEBUG && it }
        .distinctUntilChanged()

    private val selectedFake = MutableStateFlow(BuildConfig.DEBUG)
    private var startJob: Job? = null

    init {
        scope.launch {
            effectiveFakeFlow.collect { nextUseFake ->
                val previous = selectedFake.value
                selectedFake.value = nextUseFake
                if (previous != nextUseFake) {
                    if (nextUseFake) {
                        real.stop()
                    } else {
                        fake.stop()
                    }
                    log.info(TAG, "Switched active EventStream -> ${if (nextUseFake) "fake" else "real"}")
                }
            }
        }
    }

    override val state: StateFlow<ConnState> = selectedFake
        .flatMapLatest { useFake -> if (useFake) fake.state else real.state }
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
                .flatMapLatest { useFake -> if (useFake) fake.events else real.events }
                .collect { event ->
                    _events.emit(event)
                }
        }
    }

    override fun start(sinceSeq: Long) {
        startJob?.cancel()
        startJob = scope.launch {
            val useFake = effectiveFakeFlow.first()
            selectedFake.value = useFake
            if (useFake) {
                real.stop()
                fake.start(sinceSeq)
            } else {
                fake.stop()
                real.start(sinceSeq)
            }
        }
    }

    override fun stop() {
        startJob?.cancel()
        startJob = null
        fake.stop()
        real.stop()
    }

    companion object {
        private const val TAG = "RoutingEventStream"
    }
}
