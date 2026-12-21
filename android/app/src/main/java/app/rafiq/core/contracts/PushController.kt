package app.rafiq.core.contracts

import kotlinx.coroutines.flow.StateFlow

sealed interface PushState {
    data object Off : PushState
    data object Registering : PushState
    data class Active(val mode: PushMode, val endpoint: String?) : PushState
    data class Failed(val reason: String) : PushState
}

interface PushController {
    val state: StateFlow<PushState>
    suspend fun use(mode: PushMode)

    /** Drops this device's local push registration (called when the server is forgotten). */
    suspend fun forgetServer() = Unit
}
