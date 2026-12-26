package app.rafiq.data.push

import android.app.Activity
import android.content.Context
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.PushController
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushRegistration
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.INSTANCE_DEFAULT
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import kotlin.coroutines.resume

/**
 * Real [PushController]: registers the app with a push service (Google's, built in, or an
 * external UnifiedPush app such as ntfy), hands the
 * resulting endpoint and Web Push keys to the server via PUT /v1/devices/me/push, and tracks the
 * registration state shown in Settings.
 *
 * [use] suspends until the distributor replies with an endpoint and the server has stored it
 * (bounded by [endpointTimeoutMs] / [distributorTimeoutMs]), so the Settings screen can show
 * success or a concrete failure reason.
 */
class UnifiedPushPushController(
    context: Context,
    private val agentApi: AgentApi,
    private val sessionStore: SessionStore,
    private val settingsRepository: SettingsRepository,
    private val gateway: UnifiedPushGateway = AndroidUnifiedPushGateway(),
    private val endpointStore: PushEndpointStore = PushEndpointStore(context),
    private val log: RafiqLog = RafiqLog(),
    private val activityProvider: () -> Activity? = { null },
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val endpointTimeoutMs: Long = ENDPOINT_TIMEOUT_MS,
    private val distributorTimeoutMs: Long = DISTRIBUTOR_TIMEOUT_MS,
    private val enqueueRegister: (StoredPushEndpoint) -> Unit = { stored ->
        PushRegisterWorker.enqueue(context.applicationContext, stored)
    },
) : PushController, PushEndpointHandler, PushDeliveryControl {

    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow<PushState>(PushState.Off)
    override val state: StateFlow<PushState> = _state.asStateFlow()
    private val _delivery = MutableStateFlow(PushDelivery())
    override val delivery: StateFlow<PushDelivery> = _delivery.asStateFlow()
    private var useJob: Job? = null

    init {
        scope.launch {
            val savedMode = settingsRepository.settings.first().pushMode
            if (savedMode == PushMode.NTFY) {
                endpointStore.load()?.let { stored ->
                    _state.value = PushState.Active(PushMode.NTFY, stored.endpoint)
                }
            }
        }
    }

    override suspend fun use(mode: PushMode) {
        useJob?.cancel()
        val job = scope.async {
            try {
                when (mode) {
                    PushMode.NTFY -> registerNtfy()
                    PushMode.TELEGRAM, PushMode.NONE -> registerWithoutPush(mode)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                log.warn(TAG, "Push mode " + mode + " setup failed: " + t::class.simpleName + ": " + (t.message ?: ""))
                if (mode == PushMode.NTFY) {
                    _state.value = PushState.Failed(reasonFor(t))
                }
                throw t
            }
        }
        useJob = job
        try {
            job.await()
        } finally {
            withContext(NonCancellable) { refreshDelivery() }
        }
    }

    override suspend fun refreshDelivery() {
        try {
            val available = gateway.distributors(appContext).map(::describeService)
            val current = endpointStore.loadService() ?: gateway.ackDistributor(appContext)
            _delivery.value = PushDelivery(
                current = current?.let { id -> available.find { it.id == id } },
                available = available,
            )
        } catch (e: RuntimeException) {
            log.warn(TAG, "push_delivery_refresh_failed error=" + e::class.simpleName)
        }
    }

    override suspend fun useService(serviceId: String) {
        log.info(TAG, "push_service_selected google=" + (serviceId == appContext.packageName))
        // Stop a running setup first, so it cannot store an endpoint of the old service.
        useJob?.cancel()
        safeUnregister()
        endpointStore.clear()
        endpointStore.saveService(serviceId)
        use(PushMode.NTFY)
    }

    private fun describeService(id: String): PushService {
        val isGoogle = id == appContext.packageName
        return PushService(
            id = id,
            label = if (isGoogle) "Google" else gateway.distributorLabel(appContext, id),
            isGoogle = isGoogle,
        )
    }

    /**
     * Restores the saved notification mode once a session exists (app start or fresh pairing):
     *  - NTFY with a stored endpoint: PUT the endpoint + Web Push keys to the server, because a
     *    newly paired device has no registration yet. Missing server config keeps it Failed.
     *  - No mode ever chosen: turn push on when Google's service can carry it, so alerts work
     *    without installing or choosing anything. An explicit choice, None included, is kept.
     *  - NTFY without a stored endpoint: register again through Google's service when that is the
     *    one in use. An external app may need its picker, so that waits for Settings.
     *  - TELEGRAM / NONE: PUT the mode without an endpoint (best effort).
     */
    suspend fun bootstrap() {
        val session = sessionStore.load() ?: return
        val mode = try {
            chooseDefaultMode()
            settingsRepository.settings.first().pushMode
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            PushMode.NONE
        }
        when (mode) {
            PushMode.NTFY -> {
                val stored = endpointStore.load()
                if (stored == null) {
                    if (googleServiceIsNext()) reRegisterForCurrentServer()
                    return
                }
                if (stored.serverId != null && stored.serverId != session.serverId) {
                    log.info(
                        TAG,
                        "Stored push endpoint belongs to a previous server; re-registering for " +
                            session.serverId,
                    )
                    reRegisterForCurrentServer()
                    return
                }
                if (stored.serverId == null) {
                    // Migrate an endpoint stored before server binding existed; it belongs to the
                    // currently paired server (the old server is already gone).
                    endpointStore.save(stored.copy(serverId = session.serverId))
                }
                _state.value = PushState.Registering
                completeEndpointRegistration(stored)
            }

            PushMode.TELEGRAM, PushMode.NONE -> {
                if (_state.value !is PushState.Active) {
                    _state.value = PushState.Off
                }
                try {
                    registerModeOnServer(mode)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    log.warn(TAG, "Push mode bootstrap failed: " + (t.message ?: t::class.simpleName))
                }
            }
        }
    }

    private suspend fun chooseDefaultMode() {
        if (settingsRepository.hasPushModeChoice() || !googleServiceIsNext()) return
        settingsRepository.setPushMode(PushMode.NTFY)
        log.info(TAG, "push_default_enabled service=google")
    }

    /** True when registering now would use Google's built-in service, without asking anything. */
    private fun googleServiceIsNext(): Boolean {
        val own = appContext.packageName
        val chosen = endpointStore.loadService() ?: gateway.ackDistributor(appContext) ?: own
        return chosen == own && own in gateway.distributors(appContext)
    }

    private suspend fun registerWithoutPush(mode: PushMode) {
        safeUnregister()
        endpointStore.clear()
        _state.value = PushState.Off
        registerModeOnServer(mode)
    }

    private suspend fun safeUnregister() {
        try {
            gateway.unregister(appContext, INSTANCE_DEFAULT)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.warn(TAG, "UnifiedPush unregister failed: " + (t.message ?: t::class.simpleName))
        }
    }

    private suspend fun registerNtfy() {
        _state.value = PushState.Registering
        val session = sessionStore.load()
            ?: throw PushSetupException(REASON_NOT_PAIRED)
        // A stored endpoint belongs to the VAPID key of the server that created it. If the app
        // was paired to a different server, drop it before asking the distributor for a fresh one.
        val stored = endpointStore.load()
        if (stored != null && stored.serverId != null && stored.serverId != session.serverId) {
            safeUnregister()
            endpointStore.clear()
        }
        val vapid = try {
            agentApi.pushConfig()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.warn(TAG, "Push config fetch failed: " + t::class.simpleName + ": " + (t.message ?: ""))
            throw PushSetupException(REASON_SERVER)
        }
        val host: Context = activityProvider() ?: appContext
        if (!ensureDistributor(host)) {
            throw PushSetupException(REASON_NO_DISTRIBUTOR)
        }
        try {
            gateway.register(host, INSTANCE_DEFAULT, MESSAGE_FOR_DISTRIBUTOR, vapid)
        } catch (e: UnifiedPush.VapidNotValidException) {
            throw PushSetupException(REASON_SERVER)
        }
        val outcome = withTimeoutOrNull(endpointTimeoutMs) {
            state.first { it is PushState.Active || it is PushState.Failed }
        } ?: throw PushSetupException(REASON_NO_RESPONSE)
        when (outcome) {
            is PushState.Active -> Unit
            is PushState.Failed -> throw PushSetupException(outcome.reason)
            else -> throw PushSetupException(REASON_NO_RESPONSE)
        }
    }

    private suspend fun ensureDistributor(host: Context): Boolean {
        val installed = gateway.distributors(host)
        val acknowledged = gateway.ackDistributor(host)
        val chosen = endpointStore.loadService()
            ?: acknowledged
            ?: appContext.packageName.takeIf { it in installed }
        if (chosen != null) {
            // A chosen service that is gone is an error, not a reason to switch silently:
            // someone who picked ntfy to avoid Google must not end up on Google.
            if (chosen !in installed) return false
            endpointStore.saveService(chosen)
            if (acknowledged != chosen) gateway.saveDistributor(host, chosen)
            return true
        }
        val picked = withTimeoutOrNull(distributorTimeoutMs) {
            suspendCancellableCoroutine { continuation ->
                gateway.tryUseCurrentOrDefaultDistributor(host) { ok ->
                    if (continuation.isActive) {
                        continuation.resume(ok)
                    }
                }
            }
        } ?: false
        if (picked) gateway.savedDistributor(host)?.let(endpointStore::saveService)
        return picked
    }

    private suspend fun registerModeOnServer(mode: PushMode) {
        if (sessionStore.load() == null) return
        agentApi.registerPush(PushRegistration(mode = mode))
    }

    /** Clears the local distributor registration when the server is forgotten. */
    override suspend fun forgetServer() {
        safeUnregister()
        endpointStore.clear()
        _state.value = PushState.Off
        log.info(TAG, "Cleared push registration for forgotten server")
    }

    private suspend fun reRegisterForCurrentServer() {
        safeUnregister()
        endpointStore.clear()
        _state.value = PushState.Registering
        try {
            registerNtfy()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.warn(
                TAG,
                "Push re-registration after server change failed: " + (t.message ?: t::class.simpleName),
            )
            _state.value = PushState.Failed(reasonFor(t))
        }
        refreshDelivery()
    }

    override fun onEndpoint(endpoint: PushEndpoint) {
        scope.launch {
            val currentMode = currentMode()
            if (currentMode != PushMode.NTFY) {
                log.info(TAG, "Ignoring UnifiedPush endpoint while mode is " + currentMode)
                return@launch
            }
            val session = sessionStore.load()
            if (session == null) {
                log.info(TAG, "Ignoring UnifiedPush endpoint without a paired session")
                return@launch
            }
            val stored = StoredPushEndpoint(
                endpoint = endpoint.url,
                p256dh = endpoint.pubKeySet?.pubKey,
                auth = endpoint.pubKeySet?.auth,
                serverId = session.serverId,
            )
            endpointStore.save(stored)
            if (_state.value == PushState.Registering) {
                completeEndpointRegistration(stored)
            } else {
                // App process was started/rotated by the distributor: show the endpoint and let
                // WorkManager do the server call so it survives the service returning.
                _state.value = PushState.Active(PushMode.NTFY, stored.endpoint)
                enqueueRegister(stored)
            }
        }
    }

    private suspend fun completeEndpointRegistration(stored: StoredPushEndpoint) {
        val session = sessionStore.load()
        if (session != null && stored.serverId != null && stored.serverId != session.serverId) {
            // A re-pair raced the endpoint callback: never send the old server's endpoint to the
            // new server; the session observer's bootstrap will re-register a fresh endpoint.
            log.info(TAG, "Skipping registration of an endpoint bound to another server")
            return
        }
        try {
            if (session != null) {
                val bound = if (stored.serverId == null) {
                    stored.copy(serverId = session.serverId).also { endpointStore.save(it) }
                } else {
                    stored
                }
                agentApi.registerPush(
                    PushRegistration(
                        mode = PushMode.NTFY,
                        endpoint = bound.endpoint,
                        p256dh = bound.p256dh,
                        auth = bound.auth,
                    ),
                )
            }
            _state.value = PushState.Active(PushMode.NTFY, stored.endpoint)
            log.info(TAG, "UnifiedPush endpoint registered with server")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.warn(TAG, "Push endpoint registration failed: " + t::class.simpleName + ": " + (t.message ?: ""))
            _state.value = PushState.Failed(REASON_SERVER_REGISTER)
        }
    }

    override fun onRegistrationFailed(reason: FailedReason) {
        scope.launch {
            if (currentMode() != PushMode.NTFY) return@launch
            _state.value = PushState.Failed(reasonText(reason))
        }
    }

    override fun onUnregistered() {
        scope.launch {
            endpointStore.clear()
            _state.value = PushState.Off
        }
    }

    private suspend fun currentMode(): PushMode =
        runCatching { settingsRepository.settings.first().pushMode }.getOrDefault(PushMode.NTFY)

    private fun reasonFor(t: Throwable): String = when (t) {
        is PushSetupException -> t.reason
        is ApiException -> if (t.httpStatus == 401) REASON_SESSION else REASON_SERVER_REGISTER
        else -> REASON_UNKNOWN
    }

    private fun reasonText(reason: FailedReason): String = when (reason) {
        FailedReason.NETWORK -> "no network"
        FailedReason.VAPID_REQUIRED -> REASON_SERVER
        FailedReason.ACTION_REQUIRED -> "distributor needs attention"
        else -> "distributor registration failed"
    }

    private class PushSetupException(val reason: String) : Exception(reason)

    companion object {
        const val TAG = "UnifiedPush"
        const val MESSAGE_FOR_DISTRIBUTOR = "RafiqSham approvals and task alerts"
        const val ENDPOINT_TIMEOUT_MS = 20_000L
        const val DISTRIBUTOR_TIMEOUT_MS = 60_000L
        const val REASON_NOT_PAIRED = "not paired"
        const val REASON_SERVER = "push not configured on server"
        const val REASON_SERVER_REGISTER = "could not reach server"
        const val REASON_SESSION = "session expired"
        const val REASON_NO_DISTRIBUTOR = "no UnifiedPush distributor installed"
        const val REASON_NO_RESPONSE = "distributor did not respond"
        const val REASON_UNKNOWN = "could not set up push"
    }
}
