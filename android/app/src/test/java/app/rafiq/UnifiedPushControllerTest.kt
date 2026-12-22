package app.rafiq

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushRegistration
import app.rafiq.core.contracts.PushState
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.push.PushEndpointStore
import app.rafiq.data.push.StoredPushEndpoint
import app.rafiq.data.push.UnifiedPushGateway
import app.rafiq.data.push.UnifiedPushPushController
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.INSTANCE_DEFAULT
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PublicKeySet
import org.unifiedpush.android.connector.data.PushEndpoint

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnifiedPushControllerTest {

    private lateinit var context: Context
    private lateinit var settings: InMemorySettings
    private lateinit var sessions: InMemorySessionStore
    private lateinit var log: RafiqLog
    private lateinit var endpointStore: PushEndpointStore
    private lateinit var gateway: FakeGateway
    private lateinit var api: PushStubApi
    private val enqueued = mutableListOf<StoredPushEndpoint>()

    private val endpointUrl = "https://ntfy.example/up/abc"
    private val endpoint = PushEndpoint(
        url = endpointUrl,
        pubKeySet = PublicKeySet(pubKey = "p256dh-key", auth = "auth-key"),
        temporary = false,
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settings = InMemorySettings()
        sessions = InMemorySessionStore(
            Session(
                baseUrl = "http://127.0.0.1:7432",
                serverId = "srv_1",
                serverName = "box",
                deviceId = "dev_1",
                token = "tok_secret_should_not_be_logged",
            ),
        )
        log = RafiqLog()
        endpointStore = PushEndpointStore(context).also { it.clear() }
        gateway = FakeGateway()
        api = PushStubApi(
            FakeAgentApi(FakeBackendState(), Dispatchers.Unconfined, RafiqLog()),
        )
    }

    @After
    fun tearDown() {
        endpointStore.clear()
    }

    private fun controller(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined,
        endpointTimeoutMs: Long = UnifiedPushPushController.ENDPOINT_TIMEOUT_MS,
        distributorTimeoutMs: Long = UnifiedPushPushController.DISTRIBUTOR_TIMEOUT_MS,
    ): UnifiedPushPushController = UnifiedPushPushController(
        context = context,
        agentApi = api,
        sessionStore = sessions,
        settingsRepository = settings,
        gateway = gateway,
        endpointStore = endpointStore,
        log = log,
        dispatcher = dispatcher,
        endpointTimeoutMs = endpointTimeoutMs,
        distributorTimeoutMs = distributorTimeoutMs,
        enqueueRegister = { enqueued.add(it) },
    )

    // --- NTFY happy path and failures ---

    @Test
    fun `ntfy mode registers distributor endpoint and vapid with server`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }

        controller.use(PushMode.NTFY)

        assertEquals(PushState.Active(PushMode.NTFY, endpointUrl), controller.state.value)
        val registration = api.registrations.single()
        assertEquals(PushMode.NTFY, registration.mode)
        assertEquals(endpointUrl, registration.endpoint)
        assertEquals("p256dh-key", registration.p256dh)
        assertEquals("auth-key", registration.auth)
        val registerCall = gateway.registered.single()
        assertEquals(INSTANCE_DEFAULT, registerCall.instance)
        assertEquals(UnifiedPushPushController.MESSAGE_FOR_DISTRIBUTOR, registerCall.message)
        assertEquals(api.vapid, registerCall.vapid)
        assertEquals(endpointUrl, endpointStore.load()?.endpoint)
        assertEquals("p256dh-key", endpointStore.load()?.p256dh)
        assertEquals("auth-key", endpointStore.load()?.auth)
        assertFalse(log.lastLines(200).any { it.contains("tok_secret_should_not_be_logged") })
    }

    @Test
    fun `ntfy mode without any distributor fails with no distributor reason`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        gateway.ack = null
        gateway.distributorResult = false
        val controller = controller()

        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(PushState.Failed(UnifiedPushPushController.REASON_NO_DISTRIBUTOR), controller.state.value)
        assertEquals(1, gateway.tryDistributorCalls)
        assertTrue(gateway.registered.isEmpty())
        assertTrue(api.registrations.isEmpty())
        assertNull(endpointStore.load())
    }

    @Test
    fun `ntfy mode fails when distributor callback never arrives`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        gateway.ack = null
        gateway.answerImmediately = false
        val controller = controller(distributorTimeoutMs = 40L)

        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(PushState.Failed(UnifiedPushPushController.REASON_NO_DISTRIBUTOR), controller.state.value)
        assertTrue(gateway.registered.isEmpty())
    }

    @Test
    fun `ntfy mode fails with server reason when vapid is rejected by the distributor`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        gateway.registerError = UnifiedPush.VapidNotValidException()
        val controller = controller()

        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(PushState.Failed(UnifiedPushPushController.REASON_SERVER), controller.state.value)
        assertTrue(api.registrations.isEmpty())
    }

    @Test
    fun `ntfy mode fails with server reason when push config is unavailable`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        api.pushConfigError = ApiException("not_found", "Push not configured", 404)
        val controller = controller()

        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(PushState.Failed(UnifiedPushPushController.REASON_SERVER), controller.state.value)
        assertEquals(0, gateway.tryDistributorCalls)
        assertTrue(gateway.registered.isEmpty())
    }

    @Test
    fun `ntfy mode fails with register reason when server rejects the endpoint`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        api.registerPushError = ApiException("server_error", "boom", 500)
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }

        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(
            PushState.Failed(UnifiedPushPushController.REASON_SERVER_REGISTER),
            controller.state.value,
        )
        assertEquals(1, api.registrations.size)
        // The endpoint is kept locally so bootstrap can retry the server call later.
        assertEquals(endpointUrl, endpointStore.load()?.endpoint)
    }

    @Test
    fun `ntfy mode fails when the distributor never returns an endpoint`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        val controller = controller(endpointTimeoutMs = 40L)
        gateway.onRegister = { /* distributor accepted register but never calls back */ }

        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(PushState.Failed(UnifiedPushPushController.REASON_NO_RESPONSE), controller.state.value)
        assertEquals(1, gateway.registered.size)
        assertTrue(api.registrations.isEmpty())
        assertNull(endpointStore.load())
    }

    @Test
    fun `ntfy mode without a session fails as not paired`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        sessions.clear()
        val controller = controller()

        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(PushState.Failed(UnifiedPushPushController.REASON_NOT_PAIRED), controller.state.value)
        assertTrue(gateway.registered.isEmpty())
        assertTrue(api.registrations.isEmpty())
    }

    // --- Telegram / None ---

    @Test
    fun `telegram mode unregisters distributor and puts mode only`() = runBlocking {
        settings.setPushMode(PushMode.TELEGRAM)
        endpointStore.save(StoredPushEndpoint(endpointUrl, "p", "a"))
        val controller = controller()

        controller.use(PushMode.TELEGRAM)

        assertEquals(PushState.Off, controller.state.value)
        assertEquals(listOf(INSTANCE_DEFAULT), gateway.unregistered)
        assertNull(endpointStore.load())
        assertEquals(listOf(PushRegistration(mode = PushMode.TELEGRAM)), api.registrations)
    }

    @Test
    fun `none mode unregisters distributor and puts none mode`() = runBlocking {
        settings.setPushMode(PushMode.NONE)
        endpointStore.save(StoredPushEndpoint(endpointUrl, "p", "a"))
        val controller = controller()

        controller.use(PushMode.NONE)

        assertEquals(PushState.Off, controller.state.value)
        assertEquals(listOf(INSTANCE_DEFAULT), gateway.unregistered)
        assertNull(endpointStore.load())
        assertEquals(listOf(PushRegistration(mode = PushMode.NONE)), api.registrations)
    }

    @Test
    fun `telegram mode tolerates distributor unregister errors`() = runBlocking {
        settings.setPushMode(PushMode.TELEGRAM)
        gateway.unregisterError = IllegalStateException("no distributor")
        val controller = controller()

        controller.use(PushMode.TELEGRAM)

        assertEquals(PushState.Off, controller.state.value)
        assertEquals(listOf(PushRegistration(mode = PushMode.TELEGRAM)), api.registrations)
    }

    // --- distributor callbacks ---

    @Test
    fun `endpoint callback outside setup stores endpoint and enqueues registration`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()

        controller.onEndpoint(endpoint)

        // No setup is in flight (the distributor just woke the app), so the server call is left to
        // the background worker instead of running on this coroutine.
        assertTrue(api.registrations.isEmpty())
        assertEquals(endpointUrl, endpointStore.load()?.endpoint)
        assertEquals("p256dh-key", endpointStore.load()?.p256dh)
        assertEquals("auth-key", endpointStore.load()?.auth)
        assertEquals(PushState.Active(PushMode.NTFY, endpointUrl), controller.state.value)
        assertEquals("srv_1", endpointStore.load()?.serverId)
        assertEquals(
            listOf(StoredPushEndpoint(endpointUrl, "p256dh-key", "auth-key", "srv_1")),
            enqueued,
        )
    }

    @Test
    fun `endpoint callback without a paired session is ignored`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        sessions.clear()
        val controller = controller()

        controller.onEndpoint(endpoint)

        assertTrue(api.registrations.isEmpty())
        assertTrue(enqueued.isEmpty())
        assertNull(endpointStore.load())
        assertEquals(PushState.Off, controller.state.value)
    }

    @Test
    fun `endpoint callback is ignored when mode is not ntfy`() = runBlocking {
        settings.setPushMode(PushMode.NONE)
        val controller = controller()

        controller.onEndpoint(endpoint)

        assertTrue(api.registrations.isEmpty())
        assertNull(endpointStore.load())
        assertEquals(PushState.Off, controller.state.value)
    }

    @Test
    fun `registration failed callback maps distributor reasons`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()

        controller.onRegistrationFailed(FailedReason.NETWORK)
        assertEquals(PushState.Failed("no network"), controller.state.value)

        controller.onRegistrationFailed(FailedReason.VAPID_REQUIRED)
        assertEquals(PushState.Failed(UnifiedPushPushController.REASON_SERVER), controller.state.value)

        controller.onRegistrationFailed(FailedReason.ACTION_REQUIRED)
        assertEquals(PushState.Failed("distributor needs attention"), controller.state.value)

        controller.onRegistrationFailed(FailedReason.INTERNAL_ERROR)
        assertEquals(PushState.Failed("distributor registration failed"), controller.state.value)
    }

    @Test
    fun `registration failed callback is ignored when mode is not ntfy`() = runBlocking {
        settings.setPushMode(PushMode.TELEGRAM)
        val controller = controller()

        controller.onRegistrationFailed(FailedReason.NETWORK)

        assertEquals(PushState.Off, controller.state.value)
    }

    @Test
    fun `unregistered callback clears endpoint and resets state`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }
        controller.use(PushMode.NTFY)
        assertEquals(PushState.Active(PushMode.NTFY, endpointUrl), controller.state.value)

        controller.onUnregistered()

        assertNull(endpointStore.load())
        assertEquals(PushState.Off, controller.state.value)
    }

    @Test
    fun `forgetServer clears local push registration and endpoint`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        endpointStore.save(StoredPushEndpoint(endpointUrl, "p256dh-key", "auth-key", "srv_1"))
        val controller = controller()

        controller.forgetServer()

        assertEquals(listOf(INSTANCE_DEFAULT), gateway.unregistered)
        assertNull(endpointStore.load())
        assertTrue(api.registrations.isEmpty())
        assertEquals(PushState.Off, controller.state.value)
    }

    @Test
    fun `forgetServer still clears local state when distributor unregister fails`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        gateway.unregisterError = IllegalStateException("distributor gone")
        endpointStore.save(StoredPushEndpoint(endpointUrl, "p256dh-key", "auth-key", "srv_1"))
        val controller = controller()

        controller.forgetServer()

        assertNull(endpointStore.load())
        assertEquals(PushState.Off, controller.state.value)
    }

    // --- bootstrap ---

    @Test
    fun `bootstrap re-registers a stored endpoint after pairing`() = runBlocking {
        endpointStore.save(StoredPushEndpoint(endpointUrl, "p256dh", "auth"))
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()
        assertEquals(PushState.Active(PushMode.NTFY, endpointUrl), controller.state.value)

        controller.bootstrap()

        val registration = api.registrations.single()
        assertEquals(PushMode.NTFY, registration.mode)
        assertEquals(endpointUrl, registration.endpoint)
        assertEquals("p256dh", registration.p256dh)
        assertEquals("auth", registration.auth)
        assertEquals(PushState.Active(PushMode.NTFY, endpointUrl), controller.state.value)
    }

    @Test
    fun `bootstrap re-registers a fresh endpoint when stored one belongs to a previous server`() = runBlocking {
        endpointStore.save(StoredPushEndpoint(endpointUrl, "old-p256dh", "old-auth", "srv_old"))
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }

        controller.bootstrap()

        assertEquals(listOf(INSTANCE_DEFAULT), gateway.unregistered)
        assertEquals(1, api.registrations.size)
        val registration = api.registrations.single()
        assertEquals(PushMode.NTFY, registration.mode)
        assertEquals(endpointUrl, registration.endpoint)
        assertEquals("p256dh-key", registration.p256dh)
        assertEquals("auth-key", registration.auth)
        assertEquals("srv_1", endpointStore.load()?.serverId)
        assertEquals(PushState.Active(PushMode.NTFY, endpointUrl), controller.state.value)
    }

    @Test
    fun `bootstrap does nothing for ntfy without a stored endpoint or without a session`() = runBlocking {
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()
        controller.bootstrap()
        assertTrue(api.registrations.isEmpty())
        assertEquals(PushState.Off, controller.state.value)

        endpointStore.save(StoredPushEndpoint(endpointUrl, "p", "a"))
        sessions.clear()
        val unpaired = controller()
        unpaired.bootstrap()
        assertTrue(api.registrations.isEmpty())
    }

    @Test
    fun `bootstrap reports a failure when re-registering the stored endpoint fails`() = runBlocking {
        endpointStore.save(StoredPushEndpoint(endpointUrl, "p", "a"))
        settings.setPushMode(PushMode.NTFY)
        api.registerPushError = ApiException("server_error", "boom", 500)
        val controller = controller()

        controller.bootstrap()

        assertEquals(
            PushState.Failed(UnifiedPushPushController.REASON_SERVER_REGISTER),
            controller.state.value,
        )
        assertEquals(endpointUrl, endpointStore.load()?.endpoint)
    }

    @Test
    fun `bootstrap puts telegram and none modes without endpoint`() = runBlocking {
        settings.setPushMode(PushMode.TELEGRAM)
        controller().bootstrap()
        assertEquals(listOf(PushRegistration(mode = PushMode.TELEGRAM)), api.registrations)

        settings.setPushMode(PushMode.NONE)
        controller().bootstrap()
        assertEquals(
            listOf(PushRegistration(mode = PushMode.TELEGRAM), PushRegistration(mode = PushMode.NONE)),
            api.registrations,
        )
    }

    @Test
    fun `bootstrap ignores server errors for telegram and none`() = runBlocking {
        settings.setPushMode(PushMode.TELEGRAM)
        api.registerPushError = ApiException("server_error", "boom", 500)
        val controller = controller()

        controller.bootstrap()

        assertEquals(PushState.Off, controller.state.value)
        assertEquals(1, api.registrations.size)
    }

    @Test
    fun `bootstrap does nothing when not paired`() = runBlocking {
        sessions.clear()
        settings.setPushMode(PushMode.TELEGRAM)
        val controller = controller()
        controller.bootstrap()
        assertTrue(api.registrations.isEmpty())
    }

    // --- delivery service: built-in Google push or an external app ---

    private val google get() = context.packageName

    private fun phoneWith(vararg services: String) {
        gateway.ack = null
        gateway.installed.clear()
        gateway.installed.addAll(services)
    }

    @Test
    fun `first pairing turns on google push without asking`() = runBlocking {
        phoneWith(google, "ntfy")
        settings.modeChosen = false
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }

        controller.bootstrap()

        assertEquals(PushMode.NTFY, settings.settings.first().pushMode)
        assertEquals(PushState.Active(PushMode.NTFY, endpointUrl), controller.state.value)
        assertEquals(listOf(google), gateway.saved)
        assertEquals(0, gateway.tryDistributorCalls)
        assertEquals(PushMode.NTFY, api.registrations.single().mode)
        assertTrue(controller.delivery.value.current!!.isGoogle)
        assertEquals(listOf("ntfy"), controller.delivery.value.alternatives.map { it.id })
    }

    @Test
    fun `default stays off without google services and after an explicit none`() = runBlocking {
        phoneWith("ntfy")
        settings.modeChosen = false
        controller().bootstrap()
        assertEquals(PushMode.NONE, settings.settings.first().pushMode)

        phoneWith(google)
        settings.modeChosen = true
        controller().bootstrap()
        assertEquals(PushMode.NONE, settings.settings.first().pushMode)
        assertTrue(gateway.registered.isEmpty())
    }

    @Test
    fun `existing ntfy users stay on ntfy when google push is available`() = runBlocking {
        phoneWith(google, "ntfy")
        gateway.ack = "ntfy"
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }

        controller.use(PushMode.NTFY)

        assertTrue(gateway.saved.isEmpty())
        assertEquals("ntfy", controller.delivery.value.current?.id)
    }

    @Test
    fun `a removed ntfy app is reported and never replaced by google silently`() = runBlocking {
        endpointStore.saveService("ntfy")
        phoneWith(google)
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()

        controller.bootstrap()
        assertTrue(gateway.registered.isEmpty())
        val error = runCatching { controller.use(PushMode.NTFY) }.exceptionOrNull()

        assertEquals(UnifiedPushPushController.REASON_NO_DISTRIBUTOR, error?.message)
        assertTrue(gateway.registered.isEmpty())
        assertEquals(listOf(google), controller.delivery.value.alternatives.map { it.id })
    }

    @Test
    fun `switching service drops the old endpoint and the choice survives forgetting the server`() = runBlocking {
        phoneWith(google, "ntfy")
        gateway.ack = google
        settings.setPushMode(PushMode.NTFY)
        endpointStore.save(StoredPushEndpoint("https://old.example/x", "p", "a", "srv_1"))
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }

        controller.useService("ntfy")

        assertEquals(listOf(INSTANCE_DEFAULT), gateway.unregistered)
        assertEquals(listOf("ntfy"), gateway.saved)
        assertEquals(endpointUrl, endpointStore.load()?.endpoint)
        assertEquals("ntfy", controller.delivery.value.current?.id)

        controller.forgetServer()
        assertNull(endpointStore.load())
        assertEquals("ntfy", endpointStore.loadService())
    }

    @Test
    fun `google push registers again after pairing with another server`() = runBlocking {
        phoneWith(google)
        endpointStore.saveService(google)
        settings.setPushMode(PushMode.NTFY)
        val controller = controller()
        gateway.onRegister = { controller.onEndpoint(endpoint) }

        controller.bootstrap()

        assertEquals(endpointUrl, api.registrations.single().endpoint)
    }

    // --- fakes ---

    private data class RegisterCall(
        val instance: String,
        val message: String?,
        val vapid: String?,
    )

    private class FakeGateway : UnifiedPushGateway {
        var ack: String? = "ntfy"
        var distributorResult: Boolean = true
        var answerImmediately: Boolean = true
        var tryDistributorCalls = 0
        var registerError: Throwable? = null
        var unregisterError: Throwable? = null
        var onRegister: ((String?) -> Unit)? = null
        val registered = mutableListOf<RegisterCall>()
        val unregistered = mutableListOf<String>()

        val installed = mutableListOf("ntfy")
        val saved = mutableListOf<String>()

        override fun ackDistributor(context: Context): String? = ack
        override fun savedDistributor(context: Context): String? = saved.lastOrNull() ?: ack
        override fun distributors(context: Context): List<String> = installed
        override fun saveDistributor(context: Context, distributor: String) {
            saved.add(distributor)
        }
        override fun distributorLabel(context: Context, distributor: String): String = distributor

        override fun tryUseCurrentOrDefaultDistributor(context: Context, callback: (Boolean) -> Unit) {
            tryDistributorCalls++
            if (answerImmediately) callback(distributorResult)
        }

        override fun register(
            context: Context,
            instance: String,
            messageForDistributor: String?,
            vapid: String?,
        ) {
            registered.add(RegisterCall(instance, messageForDistributor, vapid))
            registerError?.let { throw it }
            onRegister?.invoke(vapid)
        }

        override fun unregister(context: Context, instance: String) {
            unregistered.add(instance)
            unregisterError?.let { throw it }
        }
    }

    private class PushStubApi(private val delegate: AgentApi) : AgentApi by delegate {
        var vapid: String = "B" + "A".repeat(86)
        var pushConfigError: Throwable? = null
        var registerPushError: Throwable? = null
        var events: List<Event> = emptyList()
        val registrations = mutableListOf<PushRegistration>()
        val eventsSinceCalls = mutableListOf<Pair<Long, Int>>()

        override suspend fun pushConfig(): String {
            pushConfigError?.let { throw it }
            return vapid
        }

        override suspend fun registerPush(registration: PushRegistration) {
            registrations.add(registration)
            registerPushError?.let { throw it }
        }

        override suspend fun eventsSince(seq: Long, limit: Int): List<Event> {
            eventsSinceCalls.add(seq to limit)
            return events
        }
    }

    private class InMemorySessionStore(initial: Session? = null) : SessionStore {
        private var current: Session? = initial
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }
        override suspend fun clear() {
            current = null
        }
    }

    private class InMemorySettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings())
        var modeChosen = true
        override suspend fun hasPushModeChoice(): Boolean = modeChosen
        override val settings: Flow<AppSettings> = flow.asStateFlow()
        override suspend fun getLastSeq(): Long = flow.value.lastSeq
        override suspend fun setLastSeq(seq: Long) {
            flow.value = flow.value.copy(lastSeq = seq)
        }
        override suspend fun setThemePreset(preset: ThemePreset) {
            flow.value = flow.value.copy(themePreset = preset)
        }
        override suspend fun syncLanguageFromSystem(language: AppLanguage) {
            flow.value = flow.value.copy(language = language)
        }
        override suspend fun setPushMode(mode: PushMode) {
            flow.value = flow.value.copy(pushMode = mode)
        }
        override suspend fun setUseFakeServer(enabled: Boolean) {
            flow.value = flow.value.copy(useFakeServer = enabled)
        }
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) {
            flow.value = flow.value.copy(confirmBeforeApprove = confirm)
        }
    }
}
