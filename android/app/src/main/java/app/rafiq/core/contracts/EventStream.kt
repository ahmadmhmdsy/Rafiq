package app.rafiq.core.contracts

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED, UNAUTHORIZED }

interface EventStream {
    val state: StateFlow<ConnState>
    val events: SharedFlow<Event>
    /** Connects (or reconnects with backoff 1s→30s) and replays everything after [sinceSeq]. */
    fun start(sinceSeq: Long)
    fun stop()
}
