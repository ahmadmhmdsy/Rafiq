package app.rafiq.data.push

import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class NoPushController : PushController {
    private val _state = MutableStateFlow<PushState>(PushState.Off)
    override val state: StateFlow<PushState> = _state.asStateFlow()

    override suspend fun use(mode: PushMode) {
        _state.value = PushState.Off
    }
}
