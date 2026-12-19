package app.rafiq.ui.screens

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.BuildConfig
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.PairingScanner
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.domain.PairingLinkParser
import app.rafiq.domain.PairingParseResult
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PairingError {
    INVALID_LINK,
    UNREACHABLE,
    WRONG_SERVER,
    CODE_USED_OR_EXPIRED,
    TOO_MANY_TRIES,
}

data class PairingUiState(
    val linkInput: String = "",
    val scannerAvailable: Boolean = false,
    val canFillTestLink: Boolean = false,
    val isPairing: Boolean = false,
    val error: PairingError? = null,
)

class PairingViewModel(
    private val parser: PairingLinkParser,
    private val pairingScanner: PairingScanner,
    private val agentApi: AgentApi,
    private val sessionStore: SessionStore,
    private val syncRepository: SyncRepository,
    settingsRepository: SettingsRepository,
    private val deviceNameProvider: () -> String = { Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android" },
) : ViewModel() {

    private data class DraftState(
        val linkInput: String = "",
        val isPairing: Boolean = false,
        val error: PairingError? = null,
    )

    private val draft = MutableStateFlow(DraftState())

    val uiState: StateFlow<PairingUiState> = combine(
        draft,
        settingsRepository.settings,
    ) { state, settings ->
        PairingUiState(
            linkInput = state.linkInput,
            scannerAvailable = pairingScanner.available,
            canFillTestLink = BuildConfig.DEBUG && settings.useFakeServer,
            isPairing = state.isPairing,
            error = state.error,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PairingUiState(scannerAvailable = pairingScanner.available),
    )

    private val _pairedEvents = Channel<Unit>(Channel.BUFFERED)
    val pairedEvents: Flow<Unit> = _pairedEvents.receiveAsFlow()

    fun onLinkChange(value: String) {
        draft.update { it.copy(linkInput = value, error = null) }
    }

    fun fillTestLink() {
        if (!BuildConfig.DEBUG || !uiState.value.canFillTestLink || draft.value.isPairing) return
        draft.update { it.copy(linkInput = FAKE_TEST_PAIRING_LINK, error = null) }
    }

    fun scanQrCode() {
        if (!pairingScanner.available || draft.value.isPairing) return
        viewModelScope.launch {
            val scanned = pairingScanner.scan()
            if (!scanned.isNullOrBlank()) {
                draft.update { it.copy(linkInput = scanned, error = null) }
                pair()
            }
        }
    }

    fun pair() {
        val current = draft.value
        if (current.isPairing) return

        val parseResult = parser.parseResult(current.linkInput)
        if (parseResult !is PairingParseResult.Valid) {
            draft.update { it.copy(error = PairingError.INVALID_LINK) }
            return
        }
        val link = parseResult.link

        viewModelScope.launch {
            draft.update { it.copy(isPairing = true, error = null) }
            try {
                val healthServerId = try {
                    agentApi.health(link.baseUrl)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ApiException) {
                    draft.update { it.copy(isPairing = false, error = mapHealthApiError(e)) }
                    return@launch
                } catch (_: Throwable) {
                    draft.update { it.copy(isPairing = false, error = PairingError.UNREACHABLE) }
                    return@launch
                }

                if (healthServerId != link.serverId) {
                    draft.update { it.copy(isPairing = false, error = PairingError.WRONG_SERVER) }
                    return@launch
                }

                val pairResponse = try {
                    agentApi.pair(link, deviceName = deviceNameProvider())
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ApiException) {
                    draft.update { it.copy(isPairing = false, error = mapPairApiError(e)) }
                    return@launch
                } catch (_: Throwable) {
                    draft.update { it.copy(isPairing = false, error = PairingError.UNREACHABLE) }
                    return@launch
                }

                if (pairResponse.serverId != link.serverId) {
                    draft.update { it.copy(isPairing = false, error = PairingError.WRONG_SERVER) }
                    return@launch
                }

                sessionStore.save(
                    Session(
                        baseUrl = link.baseUrl,
                        serverId = pairResponse.serverId,
                        serverName = pairResponse.serverName,
                        deviceId = pairResponse.deviceId,
                        token = pairResponse.token,
                    ),
                )

                try {
                    syncRepository.refresh()
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ApiException) {
                    draft.update { it.copy(isPairing = false, error = mapPairApiError(e)) }
                    return@launch
                } catch (_: Throwable) {
                    draft.update { it.copy(isPairing = false, error = PairingError.UNREACHABLE) }
                    return@launch
                }

                draft.update { it.copy(isPairing = false, error = null) }
                _pairedEvents.send(Unit)
            } catch (c: CancellationException) {
                draft.update { it.copy(isPairing = false) }
                throw c
            }
        }
    }

    private fun mapHealthApiError(e: ApiException): PairingError = when {
        e.httpStatus == 429 || e.code in RATE_LIMIT_CODES -> PairingError.TOO_MANY_TRIES
        e.code == WRONG_SERVER_CODE -> PairingError.WRONG_SERVER
        else -> PairingError.UNREACHABLE
    }

    private fun mapPairApiError(e: ApiException): PairingError = when {
        e.httpStatus == 429 || e.code in RATE_LIMIT_CODES -> PairingError.TOO_MANY_TRIES
        e.code == WRONG_SERVER_CODE -> PairingError.WRONG_SERVER
        e.httpStatus in CODE_ERROR_STATUSES || e.code in CODE_ERROR_CODES ->
            PairingError.CODE_USED_OR_EXPIRED
        else -> PairingError.UNREACHABLE
    }

    companion object {
        const val FAKE_TEST_PAIRING_LINK =
            "rafiq://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A7432&c=${FakeBackendState.VALID_PAIRING_CODE}&s=srv_fake"

        private val RATE_LIMIT_CODES = setOf("rate_limited", "too_many_requests", "too_many_tries")
        private val CODE_ERROR_CODES = setOf(
            "invalid_code",
            "code_used",
            "code_expired",
            "expired",
            "unauthorized",
        )
        private val CODE_ERROR_STATUSES = setOf(400, 401, 403, 404, 409, 410)
        private const val WRONG_SERVER_CODE = "wrong_server"

        fun factory(
            parser: PairingLinkParser,
            pairingScanner: PairingScanner,
            agentApi: AgentApi,
            sessionStore: SessionStore,
            syncRepository: SyncRepository,
            settingsRepository: SettingsRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PairingViewModel(
                    parser = parser,
                    pairingScanner = pairingScanner,
                    agentApi = agentApi,
                    sessionStore = sessionStore,
                    syncRepository = syncRepository,
                    settingsRepository = settingsRepository,
                ) as T
        }
    }
}
