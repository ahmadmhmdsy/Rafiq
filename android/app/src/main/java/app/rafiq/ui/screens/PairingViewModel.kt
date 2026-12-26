package app.rafiq.ui.screens

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.BuildConfig
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.PairingLink
import app.rafiq.core.contracts.PairingScanner
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.domain.PairingLinkParser
import app.rafiq.domain.PairingParseResult
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    val isScanning: Boolean = false,
    val error: PairingError? = null,
)

class PairingViewModel(
    private val parser: PairingLinkParser,
    private val pairingScanner: PairingScanner,
    private val agentApi: AgentApi,
    private val sessionStore: SessionStore,
    private val syncRepository: SyncRepository,
    private val settingsRepository: SettingsRepository,
    private val deviceNameProvider: () -> String = { Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android" },
) : ViewModel() {

    private var scanJob: Job? = null

    private data class DraftState(
        val linkInput: String = "",
        val isPairing: Boolean = false,
        val isScanning: Boolean = false,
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
            isScanning = state.isScanning,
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
        if (!pairingScanner.available ||
            draft.value.isPairing ||
            draft.value.isScanning ||
            scanJob?.isActive == true
        ) {
            return
        }
        draft.update { it.copy(isScanning = true, error = null) }
        scanJob = viewModelScope.launch {
            try {
                val scanned = pairingScanner.scan()
                if (!scanned.isNullOrBlank()) {
                    draft.update { it.copy(linkInput = scanned, error = null) }
                    pair()
                }
            } finally {
                draft.update { it.copy(isScanning = false) }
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

            // Debug builds default to the fake server. A real link (a QR from `rafiqsham pair` or a
            // pasted Tailscale/LAN URL) must leave fake mode first, otherwise the fake backend
            // would answer health/pair. The fake "Fill test link" flow keeps fake mode on. If
            // pairing fails, restore fake mode so the test link is still available.
            val fakeModeWasOn = BuildConfig.DEBUG && settingsRepository.settings.first().useFakeServer
            val switchedFromFake = fakeModeWasOn && !isFakeLink(link)
            if (switchedFromFake) {
                settingsRepository.setUseFakeServer(false)
            }
            suspend fun fail(error: PairingError) {
                if (switchedFromFake) {
                    settingsRepository.setUseFakeServer(true)
                }
                draft.update { it.copy(isPairing = false, error = error) }
            }

            try {
                val healthServerId = try {
                    agentApi.health(link.baseUrl)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ApiException) {
                    fail(mapHealthApiError(e))
                    return@launch
                } catch (_: Throwable) {
                    fail(PairingError.UNREACHABLE)
                    return@launch
                }

                if (healthServerId != link.serverId) {
                    fail(PairingError.WRONG_SERVER)
                    return@launch
                }

                val pairResponse = try {
                    agentApi.pair(link, deviceName = deviceNameProvider())
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ApiException) {
                    fail(mapPairApiError(e))
                    return@launch
                } catch (_: Throwable) {
                    fail(PairingError.UNREACHABLE)
                    return@launch
                }

                if (pairResponse.serverId != link.serverId) {
                    fail(PairingError.WRONG_SERVER)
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

                // The one-time code is consumed and the session is saved: pairing has succeeded.
                // Re-pairing can target a different server or issue a new device token, so never
                // reuse the previous server's cached tasks/events/lastSeq. A failed first events
                // fetch must not send the user back to re-pair; the foreground sync catches up
                // as soon as the server is reachable.
                try {
                    syncRepository.clearCacheForReset()
                    syncRepository.refresh()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    // Ignored on purpose; sync will retry on the next foreground refresh.
                }

                draft.update { it.copy(isPairing = false, error = null) }
                _pairedEvents.send(Unit)
            } catch (c: CancellationException) {
                draft.update { it.copy(isPairing = false) }
                throw c
            }
        }
    }

    /** Links that target the in-app fake backend keep debug fake mode enabled. */
    private fun isFakeLink(link: PairingLink): Boolean {
        val base = link.baseUrl.trim().trimEnd('/')
        return base == FAKE_LINK_BASE ||
            base == FAKE_LOOPBACK_BASE ||
            link.serverId == FAKE_SERVER_ID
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

        private const val FAKE_LINK_BASE = "http://10.0.2.2:7432"
        private const val FAKE_LOOPBACK_BASE = "http://127.0.0.1:7432"
        private const val FAKE_SERVER_ID = "srv_fake"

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
