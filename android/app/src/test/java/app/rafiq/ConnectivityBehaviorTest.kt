package app.rafiq

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.EventStream
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.net.AndroidNetworkMonitor
import app.rafiq.data.net.OkHttpEventStream
import app.rafiq.data.net.RoutingAgentApi
import app.rafiq.data.net.RoutingEventStream
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.ConnectionStatusPill
import app.rafiq.ui.OfflineBanner
import app.rafiq.ui.shouldShowOfflineBanner
import app.rafiq.ui.theme.RafiqTheme
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConnectivityBehaviorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application

    @org.junit.Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun awaitCondition(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for condition", condition())
    }

    private fun awaitLog(log: RafiqLog, needle: String, timeoutMs: Long = 5_000) {
        awaitCondition(timeoutMs) { log.lastLines().any { it.contains(needle) } }
    }

    private fun logCount(log: RafiqLog, needle: String): Int =
        log.lastLines().count { it.contains(needle) }

    private fun awaitComposeText(text: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitComposeNoText(text: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitComposeTag(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitComposeNoTag(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    // --- NetworkMonitor ---

    @Test
    fun `network monitor starts optimistic and logs only online and offline transitions`() {
        val log = RafiqLog()
        var online = true
        val monitor = AndroidNetworkMonitor(app, log) { online }

        assertTrue(monitor.isOnline.value)
        assertEquals(0, logCount(log, "network_available"))
        assertEquals(0, logCount(log, "network_lost"))

        online = false
        monitor.refreshNow()
        assertFalse(monitor.isOnline.value)
        assertEquals(1, logCount(log, "network_lost"))
        assertEquals(0, logCount(log, "network_available"))

        monitor.refreshNow()
        assertEquals(1, logCount(log, "network_lost"))

        online = true
        monitor.refreshNow()
        assertTrue(monitor.isOnline.value)
        assertEquals(1, logCount(log, "network_available"))
        assertEquals(1, logCount(log, "network_lost"))

        monitor.refreshNow()
        assertEquals(1, logCount(log, "network_available"))
    }

    @Test
    fun `network monitor counts internet capability without requiring validated internet`() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val shadowCm = shadowOf(cm)
        shadowCm.clearAllNetworks()
        val log = RafiqLog()
        val callbacksBefore = shadowCm.networkCallbacks.toSet()
        val monitor = AndroidNetworkMonitor(app, log)

        assertFalse(monitor.isOnline.value)
        assertEquals(1, logCount(log, "network_lost"))

        val network = ShadowNetwork.newInstance(501)
        shadowCm.addNetwork(
            network,
            ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,
                0,
                true,
                true,
            ),
        )
        val internetOnly = ShadowNetworkCapabilities.newInstance()
        shadowOf(internetOnly).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(internetOnly).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowCm.setNetworkCapabilities(network, internetOnly)

        val callback = shadowCm.networkCallbacks.firstOrNull { it !in callbacksBefore }
        assertNotNull(callback)
        callback!!.onAvailable(network)

        assertTrue(monitor.isOnline.value)
        assertEquals(1, logCount(log, "network_available"))
        monitor.refreshNow()
        assertEquals(1, logCount(log, "network_available"))

        val validatedOnly = ShadowNetworkCapabilities.newInstance()
        shadowOf(validatedOnly).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(validatedOnly).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowCm.setNetworkCapabilities(network, validatedOnly)
        callback.onCapabilitiesChanged(network, validatedOnly)

        assertFalse(monitor.isOnline.value)
        assertEquals(2, logCount(log, "network_lost"))
        monitor.refreshNow()
        assertEquals(2, logCount(log, "network_lost"))
    }

    @Test
    fun `network monitor trusts default callback loss even when the network list is stale`() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val shadowCm = shadowOf(cm)
        shadowCm.clearAllNetworks()
        val log = RafiqLog()
        val callbacksBefore = shadowCm.networkCallbacks.toSet()
        val monitor = AndroidNetworkMonitor(app, log)
        assertFalse(monitor.isOnline.value)
        assertEquals(1, logCount(log, "network_lost"))

        val network = ShadowNetwork.newInstance(601)
        shadowCm.addNetwork(
            network,
            ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,
                0,
                true,
                true,
            ),
        )
        val internetOnly = ShadowNetworkCapabilities.newInstance()
        shadowOf(internetOnly).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(internetOnly).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowCm.setNetworkCapabilities(network, internetOnly)
        val callback = shadowCm.networkCallbacks.firstOrNull { it !in callbacksBefore }
        assertNotNull(callback)
        callback!!.onAvailable(network)
        assertTrue(monitor.isOnline.value)

        // Android can deliver onLost while ConnectivityManager.allNetworks still reports
        // the departing network. The default callback is the source of truth for loss.
        callback.onLost(network)
        assertFalse(monitor.isOnline.value)
        assertEquals(2, logCount(log, "network_lost"))
        assertEquals(1, logCount(log, "network_available"))

        callback.onAvailable(network)
        assertTrue(monitor.isOnline.value)
        assertEquals(2, logCount(log, "network_available"))
    }

    // --- OkHttpEventStream network pause/resume ---

    @Test
    fun `event stream waits offline drops socket on loss and reconnects from applied sequence`() = runBlocking {
        val server = MockWebServer()
        server.start()
        val sessionStore = ConnectivitySessionStore(
            Session(
                baseUrl = "http://127.0.0.1:" + server.port,
                serverId = "srv_net",
                serverName = "home",
                deviceId = "dev_net",
                token = "tok_net_secret_123",
            ),
        )
        val log = RafiqLog()
        val network = MutableStateFlow(false)
        val applied = AtomicLong(9L)
        val sockets = mutableListOf<WebSocket>()

        fun enqueueSocket() {
            server.enqueue(
                MockResponse().withWebSocketUpgrade(
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            sockets.add(webSocket)
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, reason)
                        }
                    },
                ),
            )
        }

        val stream = OkHttpEventStream(
            sessionStore = sessionStore,
            lastAppliedSeqProvider = { applied.get() },
            log = log,
            isDebug = true,
            backoffDelaysMs = listOf(10L),
            jitterMsProvider = { 0L },
            networkAvailable = network,
            okHttpClient = OkHttpClient.Builder().pingInterval(0, TimeUnit.SECONDS).build(),
        )

        try {
            stream.start(sinceSeq = 5L)
            awaitLog(log, "stream_network_lost; waiting before connecting")
            assertEquals(0, server.requestCount)
            assertEquals(ConnState.DISCONNECTED, stream.state.value)

            enqueueSocket()
            network.value = true
            val firstRequest = server.takeRequest(3, TimeUnit.SECONDS)
            assertEquals("/v1/stream?since=9", firstRequest?.path)
            withTimeout(5_000L) { stream.state.first { it == ConnState.CONNECTED } }
            awaitLog(log, "stream_network_available")
            assertEquals(1, logCount(log, "stream_network_lost"))

            // Network drops: active socket is torn down, state is disconnected, no retry storm.
            applied.set(12L)
            network.value = false
            withTimeout(5_000L) { stream.state.first { it == ConnState.DISCONNECTED } }
            awaitLog(log, "stream_network_lost since=9; tearing down WebSocket")
            delay(250L)
            assertEquals(1, server.requestCount)

            // Network returns: reconnect immediately from max(sinceSeq, applied) = 12.
            enqueueSocket()
            network.value = true
            val secondRequest = server.takeRequest(3, TimeUnit.SECONDS)
            assertEquals("/v1/stream?since=12", secondRequest?.path)
            withTimeout(5_000L) { stream.state.first { it == ConnState.CONNECTED } }
            awaitCondition {
                logCount(log, "stream_network_available") >= 2
            }
            awaitLog(log, "stream_network_available; reconnecting immediately")
            assertFalse(log.lastLines().any { it.contains("tok_net_secret_123") })
        } finally {
            network.value = true
            stream.stop()
            sockets.forEach { runCatching { it.close(1000, "Test done") } }
            server.shutdown()
        }
    }

    // --- SyncRepository offline skip ---

    @Test
    fun `sync repository skips eventsSince offline still starts stream and syncs once online`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(app, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = ConnectivitySettings()
        val log = RafiqLog()
        val backend = FakeBackendState()
        val api = RecordingAgentApi(FakeAgentApi(backend, Dispatchers.Unconfined))
        val stream = RecordingStream("real-stream")
        var online = false
        val syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = stream,
            log = log,
            ioDispatcher = Dispatchers.Unconfined,
            isOnline = { online },
        )
        val task = Task(
            id = "t_offline",
            title = "Offline sync",
            state = TaskState.WORKING,
            agent = "dsh",
            createdAt = "2026-12-20T09:00:00Z",
            updatedAt = "2026-12-20T09:01:00Z",
        )
        val event = Event(
            seq = 1L,
            id = "evt_offline_1",
            ts = "2026-12-20T09:01:00Z",
            kind = EventKinds.TASK_CREATED,
            taskId = task.id,
            data = buildJsonObject {
                put("id", task.id)
                put("title", task.title)
                put("state", "working")
                put("agent", task.agent)
                put("created_at", task.createdAt)
                put("updated_at", task.updatedAt)
            },
        )

        try {
            syncRepository.refresh()

            assertTrue(api.eventsSinceCalls.isEmpty())
            assertEquals(listOf(0L), stream.starts)
            assertEquals(0, database.eventDao().count())
            assertNull(database.taskDao().getById("t_offline"))
            assertTrue(
                log.lastLines().any { it.contains("sync_skip_events_offline lastSeq=0") },
            )

            // A refresh the user asked for reports it, and still restores the live stream.
            val asked = runCatching { syncRepository.refresh(failWhenOffline = true) }
            assertTrue(asked.exceptionOrNull() is app.rafiq.data.OfflineException)
            assertTrue(api.eventsSinceCalls.isEmpty())
            assertEquals(listOf(0L, 0L), stream.starts)

            online = true
            api.eventsSinceHandler = { _, _ -> listOf(event) }
            syncRepository.refresh()

            assertEquals(listOf(0L), api.eventsSinceCalls)
            assertEquals(listOf(0L, 0L, 1L), stream.starts)
            assertEquals(1L, settings.getLastSeq())
            assertEquals(TaskState.WORKING, database.taskDao().getById("t_offline")?.state)
            assertEquals(1, database.eventDao().count())
        } finally {
            syncRepository.stop()
            database.close()
        }
    }

    // --- Shell UI and banner precedence ---

    @Test
    fun `offline banner visibility requires paired shell and online false`() {
        assertTrue(shouldShowOfflineBanner(isPaired = true, isOnline = false, isUnauthorized = false, isOnPairing = false))
        assertFalse(shouldShowOfflineBanner(isPaired = true, isOnline = true, isUnauthorized = false, isOnPairing = false))
        assertFalse(shouldShowOfflineBanner(isPaired = false, isOnline = false, isUnauthorized = false, isOnPairing = false))
        assertFalse(shouldShowOfflineBanner(isPaired = true, isOnline = false, isUnauthorized = true, isOnPairing = false))
        assertFalse(shouldShowOfflineBanner(isPaired = true, isOnline = false, isUnauthorized = false, isOnPairing = true))
        assertFalse(shouldShowOfflineBanner(isPaired = true, isOnline = false, isUnauthorized = true, isOnPairing = true))
    }

    @Test
    fun `offline banner shows and hides with paired online unauthorized and pairing states`() {
        val paired = mutableStateOf(true)
        val online = mutableStateOf(false)
        val unauthorized = mutableStateOf(false)
        val pairing = mutableStateOf(false)
        composeTestRule.setContent {
            RafiqTheme(reducedMotion = true) {
                if (shouldShowOfflineBanner(paired.value, online.value, unauthorized.value, pairing.value)) {
                    OfflineBanner()
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("offline_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText(app.getString(R.string.offline_banner_message)).assertIsDisplayed()

        online.value = true
        awaitComposeNoTag("offline_banner")

        online.value = false
        awaitComposeTag("offline_banner")
        unauthorized.value = true
        awaitComposeNoTag("offline_banner")

        unauthorized.value = false
        awaitComposeTag("offline_banner")
        pairing.value = true
        awaitComposeNoTag("offline_banner")

        pairing.value = false
        awaitComposeTag("offline_banner")
        paired.value = false
        awaitComposeNoTag("offline_banner")
    }

    @Test
    @Config(qualifiers = "ar")
    fun `offline banner uses Arabic copy under Arabic locale`() {
        composeTestRule.setContent {
            RafiqTheme(reducedMotion = true) {
                OfflineBanner()
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("offline_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText(app.getString(R.string.offline_banner_message)).assertIsDisplayed()
    }

    @Test
    fun `connection pill shows offline when network is gone and unauthorized still wins`() {
        val conn = mutableStateOf(ConnState.CONNECTED)
        val online = mutableStateOf(true)
        composeTestRule.setContent {
            RafiqTheme(reducedMotion = true) {
                ConnectionStatusPill(connState = conn.value, isOnline = online.value)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("connection_status_pill").assertDoesNotExist()

        val offline = app.getString(R.string.conn_status_offline)
        val connecting = app.getString(R.string.conn_status_connecting)
        val unauthorized = app.getString(R.string.conn_status_unauthorized)

        online.value = false
        awaitComposeText(offline)
        composeTestRule.onNodeWithTag("connection_status_pill").assertIsDisplayed()

        online.value = true
        conn.value = ConnState.CONNECTING
        awaitComposeText(connecting)
        awaitComposeNoText(offline)

        online.value = false
        awaitComposeText(offline)
        awaitComposeNoText(connecting)

        conn.value = ConnState.UNAUTHORIZED
        online.value = true
        awaitComposeText(unauthorized)

        online.value = false
        awaitComposeText(unauthorized)
        awaitComposeNoText(offline)

        online.value = true
        conn.value = ConnState.DISCONNECTED
        awaitComposeText(offline)
    }

    // --- B09 fake provider laziness and stream routing ---

    @Test
    fun `routing agent api never constructs the fake api in real mode`() = runBlocking {
        val real = RecordingAgentApi(FakeAgentApi(FakeBackendState(), Dispatchers.Unconfined))
        val fake = RecordingAgentApi(FakeAgentApi(FakeBackendState(), Dispatchers.Unconfined))
        var fakeProviderCalls = 0
        var useFake = false
        val routing = RoutingAgentApi(
            useFakeServer = { useFake },
            fake = {
                fakeProviderCalls += 1
                fake
            },
            real = real,
        )

        assertEquals(emptyList<Device>(), routing.devices())
        assertEquals(0, fakeProviderCalls)
        assertEquals(listOf("devices"), real.calls)
        assertTrue(fake.calls.isEmpty())

        useFake = true
        assertEquals(emptyList<Device>(), routing.devices())
        assertEquals(1, fakeProviderCalls)
        assertEquals(listOf("devices"), fake.calls)
        assertEquals(listOf("devices"), real.calls)
    }

    @Test
    fun `routing event stream real mode never instantiates fake stream and double stop is idempotent`() {
        val useFake = MutableStateFlow(false)
        val real = RecordingStream("real")
        val fakeLog = RafiqLog()
        val routingLog = RafiqLog()
        var fakeProviderCalls = 0
        val routing = RoutingEventStream(
            useFakeFlow = useFake,
            fake = {
                fakeProviderCalls += 1
                FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, fakeLog)
            },
            real = real,
            log = routingLog,
            dispatcher = Dispatchers.Unconfined,
        )

        routing.start(4L)
        assertEquals(listOf(4L), real.starts)
        assertEquals(0, fakeProviderCalls)
        assertTrue(fakeLog.lastLines().isEmpty())
        assertTrue(routingLog.lastLines().none { it.contains("FakeEventStream") })
        awaitCondition { routing.state.value == ConnState.CONNECTED }

        routing.stop()
        routing.stop()
        assertEquals(1, real.stopCount)
        assertEquals(0, fakeProviderCalls)
        assertTrue(fakeLog.lastLines().isEmpty())
        assertFalse(fakeLog.lastLines().any { it.contains("FakeEventStream") })
        awaitCondition { routing.state.value == ConnState.DISCONNECTED }
    }

    @Test
    fun `routing event stream switches active stream and resumes from last seen sequence`() {
        val useFake = MutableStateFlow(false)
        val real = RecordingStream("real")
        val fake = RecordingStream("fake")
        val log = RafiqLog()
        val routing = RoutingEventStream(
            useFakeFlow = useFake,
            fake = { fake },
            real = real,
            log = log,
            dispatcher = Dispatchers.Unconfined,
        )
        val seen = mutableListOf<Event>()
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectorScope.launch {
            routing.events.collect { seen.add(it) }
        }

        try {
            routing.start(2L)
            assertEquals(listOf(2L), real.starts)
            assertTrue(fake.starts.isEmpty())
            assertTrue(fake.stopCount == 0)

            useFake.value = true
            awaitCondition { fake.starts == listOf(2L) && real.stopCount == 1 }
            awaitLog(log, "Switched active EventStream -> fake")
            assertEquals(0, fake.stopCount)

            val event7 = Event(
                seq = 7L,
                id = "evt_7",
                ts = "2026-12-20T09:02:00Z",
                kind = EventKinds.TASK_UPDATED,
                taskId = "t_switch",
                data = buildJsonObject {},
            )
            fake.emit(event7)
            awaitCondition { seen.any { it.seq == 7L } }

            useFake.value = false
            awaitCondition { real.starts == listOf(2L, 7L) && fake.stopCount == 1 }
            awaitLog(log, "Switched active EventStream -> real")

            routing.stop()
            routing.stop()
            assertEquals(2, real.stopCount)
            assertEquals(1, fake.stopCount)
            assertEquals(listOf(2L, 7L), real.starts)
            assertEquals(listOf(2L), fake.starts)
            assertFalse(log.lastLines().any { it.contains("FakeEventStream") })
        } finally {
            collectJob.cancel()
            routing.stop()
        }
    }

    @Test
    fun `fake event stream stop is idempotent and silent when never started`() {
        val log = RafiqLog()
        val stream = FakeEventStream(FakeBackendState(), Dispatchers.Unconfined, log)

        stream.stop()
        assertTrue(log.lastLines().isEmpty())
        assertEquals(ConnState.DISCONNECTED, stream.state.value)

        stream.start(0L)
        assertEquals(ConnState.CONNECTED, stream.state.value)
        val linesAfterStart = log.lastLines().size
        stream.stop()
        assertTrue(log.lastLines().any { it.contains("Stream stopped") })
        val linesAfterStop = log.lastLines().size
        assertTrue(linesAfterStop > linesAfterStart)
        assertEquals(ConnState.DISCONNECTED, stream.state.value)

        stream.stop()
        assertEquals(linesAfterStop, log.lastLines().size)
    }

    private class ConnectivitySessionStore(initial: Session?) : SessionStore {
        private var current: Session? = initial
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }

        override suspend fun clear() {
            current = null
        }
    }

    private class RecordingAgentApi(delegate: AgentApi) : AgentApi by delegate {
        val calls = mutableListOf<String>()
        val eventsSinceCalls = mutableListOf<Long>()
        var eventsSinceHandler: suspend (Long, Int) -> List<Event> = { _, _ -> emptyList() }

        override suspend fun devices(): List<Device> {
            calls.add("devices")
            return emptyList()
        }

        override suspend fun eventsSince(seq: Long, limit: Int): List<Event> {
            eventsSinceCalls.add(seq)
            return eventsSinceHandler(seq, limit)
        }
    }

    private class RecordingStream(val name: String) : EventStream {
        val starts = mutableListOf<Long>()
        var stopCount = 0
        private val _state = MutableStateFlow(ConnState.DISCONNECTED)
        override val state: StateFlow<ConnState> = _state.asStateFlow()
        private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 32)
        override val events: SharedFlow<Event> = _events.asSharedFlow()

        override fun start(sinceSeq: Long) {
            starts.add(sinceSeq)
            _state.value = ConnState.CONNECTED
        }

        override fun stop() {
            stopCount += 1
            _state.value = ConnState.DISCONNECTED
        }

        fun emit(event: Event) {
            _events.tryEmit(event)
        }
    }

    private class ConnectivitySettings : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = state.asStateFlow()
        override suspend fun getLastSeq(): Long = state.value.lastSeq
        override suspend fun setLastSeq(seq: Long) = state.update { it.copy(lastSeq = seq) }
        override suspend fun setThemePreset(preset: ThemePreset) = state.update { it.copy(themePreset = preset) }
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = state.update { it.copy(language = language) }
        override suspend fun setPushMode(mode: app.rafiq.core.contracts.PushMode) = state.update { it.copy(pushMode = mode) }
        override suspend fun setUseFakeServer(enabled: Boolean) = state.update { it.copy(useFakeServer = enabled) }
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = state.update { it.copy(confirmBeforeApprove = confirm) }
    }
}
