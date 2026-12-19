package app.rafiq.domain

import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates observable session state (backed by [SessionStore]) and global
 * unauthorized status triggered by any 401/unauthorized API or stream error.
 */
class SessionMonitor(
    private val delegate: SessionStore,
) : SessionStore {

    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _isUnauthorized = MutableStateFlow(false)
    val isUnauthorized: StateFlow<Boolean> = _isUnauthorized.asStateFlow()

    override suspend fun load(): Session? {
        val loaded = delegate.load()
        _session.value = loaded
        _initialized.value = true
        return loaded
    }

    override suspend fun save(session: Session) {
        delegate.save(session)
        _session.value = session
        _initialized.value = true
        _isUnauthorized.value = false
    }

    override suspend fun clear() {
        delegate.clear()
        _session.value = null
        _initialized.value = true
        _isUnauthorized.value = false
    }

    fun reportUnauthorized() {
        _isUnauthorized.value = true
    }

    fun clearUnauthorized() {
        _isUnauthorized.value = false
    }
}
