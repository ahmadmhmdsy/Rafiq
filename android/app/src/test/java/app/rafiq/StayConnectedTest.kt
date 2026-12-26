package app.rafiq

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventStream
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.net.ConnectionServiceLauncher
import app.rafiq.data.net.ConnectionStatus
import app.rafiq.data.net.OkHttpEventStream
import app.rafiq.data.net.RafiqConnectionService
import app.rafiq.data.net.StayConnectedController
import app.rafiq.data.net.StreamLifecycleCoordinator
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.StayConnectedCard
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StayConnectedTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val log = RafiqLog()
    private val session = Session("http://127.0.0.1:1", "srv_1", "box", "dev_1", "token")

    /** Everything the controller watches and does, driven by hand on the calling thread. */
    private inner class Harness(keepConnected: Boolean = true, paired: Boolean = true) {
        val settings = MutableStateFlow(AppSettings(keepConnectedInBackground = keepConnected))
        val sessions = MutableStateFlow(session.takeIf { paired })
        val initialized = MutableStateFlow(true)
        val unauthorized = MutableStateFlow(false)
        val stream = MutableStateFlow(ConnState.CONNECTED)
        val calls = mutableListOf<String>()
        var startError: Exception? = null

        val controller = StayConnectedController(
            settings = settings,
            session = sessions,
            sessionInitialized = initialized,
            isUnauthorized = unauthorized,
            streamState = stream,
            launcher = object : ConnectionServiceLauncher {
                override fun start() {
                    calls += "start"
                    startError?.let { throw it }
                }

                override fun stop() {
                    calls += "stop"
                }
            },
            startStream = { calls += "stream_start" },
            stopStream = { calls += "stream_stop" },
            onUnauthorizedInBackground = { calls += "signed_out" },
            log = log,
            dispatcher = Dispatchers.Unconfined,
        )

        fun running(): Harness = apply {
            controller.onAppForeground()
            controller.onServiceStarted()
        }
    }

    private fun logged(text: String) = log.lastLines().any { it.contains(text) }

    @Test
    fun `the setting starts and stops the service while the app is open`() {
        val h = Harness(keepConnected = false)
        h.controller.onAppForeground()
        assertEquals(emptyList<String>(), h.calls)

        h.settings.value = AppSettings(keepConnectedInBackground = true)
        assertEquals(listOf("start"), h.calls)
        h.controller.onServiceStarted()
        assertTrue(h.controller.state.value.serviceRunning)

        h.settings.value = AppSettings(keepConnectedInBackground = false)
        assertEquals(listOf("start", "stop"), h.calls)
        h.controller.onServiceDestroyed()
        assertFalse(h.controller.state.value.serviceRunning)
        assertTrue(logged("fgs_stopped reason=setting_off"))
        // The app is open, so its own stream keeps running.
        assertFalse("stream_stop" in h.calls)
    }

    @Test
    fun `an unpaired phone never starts the service and unpairing stops it`() {
        val unpaired = Harness(paired = false)
        unpaired.controller.onAppForeground()
        assertEquals(emptyList<String>(), unpaired.calls)

        val h = Harness().running()
        h.sessions.value = null
        assertEquals(listOf("start", "stop"), h.calls)
        h.controller.onServiceDestroyed()
        assertTrue(logged("fgs_stopped reason=unpaired"))
    }

    @Test
    fun `a rejected token in the background stops everything and tells the user`() {
        val h = Harness().running()
        h.controller.onAppBackground()
        h.stream.value = ConnState.UNAUTHORIZED
        h.controller.onServiceDestroyed()
        assertEquals(listOf("start", "stop", "stream_stop", "signed_out"), h.calls)
        assertTrue(logged("fgs_stopped reason=unauthorized"))
    }

    @Test
    fun `nothing starts before the saved session is loaded or from the background`() {
        val h = Harness()
        assertEquals(emptyList<String>(), h.calls)

        val loading = Harness(paired = false)
        loading.initialized.value = false
        loading.controller.onAppForeground()
        loading.sessions.value = session
        assertEquals(emptyList<String>(), loading.calls)
        loading.initialized.value = true
        assertEquals(listOf("start"), loading.calls)
    }

    @Test
    fun `a stop asked for while starting waits until the service is in the foreground`() {
        val h = Harness()
        h.controller.onAppForeground()
        h.settings.value = AppSettings(keepConnectedInBackground = false)
        assertEquals("Stopping now would crash the app", listOf("start"), h.calls)
        h.controller.onServiceStarted()
        assertEquals(listOf("start", "stop"), h.calls)
        assertFalse(h.controller.keepsStreamInBackground)
    }

    @Test
    fun `turning it on again while the old service closes starts a new one`() {
        val h = Harness().running()
        h.settings.value = AppSettings(keepConnectedInBackground = false)
        h.settings.value = AppSettings(keepConnectedInBackground = true)
        h.controller.onServiceDestroyed()
        assertEquals(listOf("start", "stop", "start"), h.calls)
    }

    @Test
    fun `a refused start is logged and shown, and the next visit tries again`() {
        val h = Harness()
        h.startError = IllegalStateException("not allowed")
        h.controller.onAppForeground()
        assertTrue(h.controller.state.value.startFailed)
        assertFalse(h.controller.keepsStreamInBackground)
        assertTrue(logged("fgs_start_refused"))

        h.startError = null
        h.controller.onAppForeground()
        h.controller.onServiceStarted()
        assertFalse(h.controller.state.value.startFailed)
        assertTrue(h.controller.state.value.serviceRunning)
    }

    @Test
    fun `after a killed process or a phone restart the service opens the stream itself`() = runBlocking {
        val killed = Harness()
        killed.controller.onServiceStarted()
        assertEquals(listOf("stream_start"), killed.calls)

        val booted = Harness()
        booted.controller.startAfterBoot()
        booted.controller.onServiceStarted()
        assertEquals(listOf("start", "stream_start"), booted.calls)

        val off = Harness(keepConnected = false)
        off.controller.startAfterBoot()
        assertEquals(emptyList<String>(), off.calls)
        assertTrue(logged("fgs_boot_skipped reason=setting_off"))
    }

    @Test
    fun `when the system ends the service in the background the stream stops too`() {
        val h = Harness().running()
        h.controller.onAppBackground()
        h.controller.onServiceDestroyed()
        assertEquals(listOf("start", "stream_stop"), h.calls)
        assertTrue(logged("fgs_stopped reason=system"))
    }

    @Test
    fun `the coordinator keeps the one stream open only while stay connected runs`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries().build()
        val stream = CountingStream()
        val api: AgentApi = FakeAgentApi(FakeBackendState())
        val sync = SyncRepository(
            database = database,
            settingsRepository = MemorySettings(),
            agentApi = api,
            eventStream = stream,
            log = log,
        )
        var keep = true
        val coordinator = StreamLifecycleCoordinator(
            syncRepository = sync,
            sessionStore = FixedSession(session),
            log = log,
            dispatcher = Dispatchers.IO,
            backgroundStopDelayMs = 50L,
            keepStreamInBackground = { keep },
        )
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle = LifecycleRegistry(this)
        }
        try {
            coordinator.onStart(owner)
            await { stream.state.value == ConnState.CONNECTED }
            val starts = stream.starts
            coordinator.onStop(owner)
            delay(300L)
            assertEquals(ConnState.CONNECTED, stream.state.value)
            assertEquals("No second connection", starts, stream.starts)

            keep = false
            coordinator.onStop(owner)
            await { stream.state.value == ConnState.DISCONNECTED }
        } finally {
            sync.stop()
            database.close()
        }
    }

    @Test
    fun `reconnect waits grow, are visible, and start over after a connection`() = runBlocking {
        val server = MockWebServer()
        val sockets = CopyOnWriteArrayList<WebSocket>()
        repeat(3) { server.enqueue(MockResponse().setResponseCode(503)) }
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        sockets += webSocket
                    }
                },
            ),
        )
        server.enqueue(MockResponse().setResponseCode(503))
        server.start()
        val stream = OkHttpEventStream(
            sessionStore = FixedSession(session.copy(baseUrl = "http://127.0.0.1:${server.port}")),
            lastAppliedSeqProvider = { 0L },
            log = log,
            isDebug = true,
            backoffDelaysMs = listOf(60L, 120L, 180L),
            jitterMsProvider = { 0L },
        )
        val waits = CopyOnWriteArrayList<Long?>()
        val job = launch(Dispatchers.Unconfined) { stream.retryDelayMs.collect { waits += it } }
        try {
            stream.start(0L)
            await { stream.state.value == ConnState.CONNECTED }
            assertNull(stream.retryDelayMs.value)
            await { sockets.isNotEmpty() }
            sockets.first().close(1001, "restart")
            await { log.lastLines().count { it.contains("stream_reconnect attempt=1 delay_ms=60") } == 2 }
            assertTrue(logged("stream_reconnect attempt=2 delay_ms=120"))
            assertTrue(logged("stream_reconnect attempt=3 delay_ms=180"))
            assertTrue(logged("stream_state state=connected"))
            assertTrue(waits.containsAll(listOf(60L, 120L, 180L)))
        } finally {
            job.cancel()
            stream.stop()
            assertNull(stream.retryDelayMs.value)
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `the notification says what the connection is doing`() {
        assertEquals(ConnectionStatus.Connected("box"), ConnectionStatus.from(ConnState.CONNECTED, null, "box"))
        assertEquals(ConnectionStatus.Connected("RafiqSham"), ConnectionStatus.from(ConnState.CONNECTED, null, " "))
        assertEquals(ConnectionStatus.Reconnecting, ConnectionStatus.from(ConnState.CONNECTING, null, "box"))
        assertEquals(ConnectionStatus.Retrying(3), ConnectionStatus.from(ConnState.DISCONNECTED, 2_100L, "box"))
        assertEquals(ConnectionStatus.WaitingForNetwork, ConnectionStatus.from(ConnState.DISCONNECTED, null, "box"))
    }

    @Test
    fun `the service shows a permanent notification and its Stop action turns the setting off`() = runBlocking {
        val container = (context as RafiqApplication).container
        container.rafiqNotifier.ensureChannels()
        container.settingsRepository.setKeepConnectedInBackground(true)
        val service = Robolectric.buildService(RafiqConnectionService::class.java).create()

        assertEquals(Service.START_STICKY, service.get().onStartCommand(null, 0, 1))
        val notification = shadowOf(service.get()).lastForegroundNotification
        assertNotNull(notification)
        assertEquals(RafiqNotifier.CHANNEL_CONNECTION, notification.channelId)
        val stop = notification.actions.single()
        val intent = shadowOf(stop.actionIntent).savedIntent
        assertEquals(RafiqConnectionService.ACTION_TURN_OFF, intent.action)

        service.get().onStartCommand(intent, 0, 2)
        withTimeout(5_000L) {
            while (container.settingsRepository.settings.first().keepConnectedInBackground) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                delay(10L)
            }
        }
        service.destroy()
        assertFalse(container.stayConnectedController.state.value.serviceRunning)
    }

    @Test
    fun `the manifest declares a private special use service and no battery exemption request`() {
        val pm = context.packageManager
        val info = pm.getServiceInfo(ComponentName(context, RafiqConnectionService::class.java), 0)
        assertFalse(info.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, info.foregroundServiceType)
        val requested = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toList()
        assertTrue("android.permission.FOREGROUND_SERVICE_SPECIAL_USE" in requested)
        assertFalse("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" in requested)
        val boot = pm.queryBroadcastReceivers(
            Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName), 0,
        )
        assertTrue(boot.any { it.activityInfo.name.endsWith("ConnectionBootReceiver") })
    }

    @Test
    fun `the card recommends itself without a push service and switches on`() {
        var enabled: Boolean? = null
        compose.setContent { RafiqTheme { Card(enabled = false, onChange = { enabled = it }) } }
        compose.onNodeWithTag("settings_stay_connected_recommended").assertExists()
        compose.onNodeWithTag("settings_stay_connected_battery_hint").assertDoesNotExist()
        compose.onNodeWithTag("settings_stay_connected_failed").assertDoesNotExist()
        compose.onNodeWithTag("settings_stay_connected_switch").assertIsOff().performClick()
        assertEquals(true, enabled)
    }

    @Test
    fun `the battery hint opens the system list once and names Autostart only on Xiaomi phones`() {
        var opened = 0
        var done = 0
        compose.setContent {
            RafiqTheme {
                Card(
                    enabled = true, failed = true, maker = "Xiaomi", onOpen = { opened++ }, onDone = { done++ },
                )
            }
        }
        compose.onNodeWithTag("settings_stay_connected_failed").assertExists()
        compose.onNodeWithTag("settings_stay_connected_autostart_hint").assertExists()
        compose.onNodeWithTag("settings_stay_connected_open_battery").performClick()
        assertEquals(1 to 1, opened to done)
        assertFalse(app.rafiq.ui.screens.needsAutostart("Google"))
    }

    @androidx.compose.runtime.Composable
    private fun Card(
        enabled: Boolean,
        failed: Boolean = true,
        maker: String = "Google",
        onChange: (Boolean) -> Unit = {},
        onOpen: () -> Unit = {},
        onDone: () -> Unit = {},
    ) = StayConnectedCard(
        enabled = enabled,
        onEnabledChange = onChange,
        recommended = true,
        startFailed = failed,
        showBatteryHint = true,
        onBatteryHintDone = onDone,
        manufacturer = maker,
        openBatterySettings = { onOpen() },
    )

    private suspend fun await(condition: () -> Boolean) {
        val met = withTimeoutOrNull(8_000L) {
            while (!condition()) delay(10L)
            true
        }
        assertTrue("Condition not met; log:\n${log.lastLines().joinToString("\n")}", met == true)
    }

    private class CountingStream : EventStream {
        @Volatile var starts = 0
        override val state = MutableStateFlow(ConnState.DISCONNECTED)
        override val events = MutableSharedFlow<Event>()
        override fun start(sinceSeq: Long) {
            starts += 1
            state.value = ConnState.CONNECTED
        }

        override fun stop() {
            state.value = ConnState.DISCONNECTED
        }
    }

    private class FixedSession(private val session: Session) : SessionStore {
        override suspend fun load(): Session = session
        override suspend fun save(session: Session) = Unit
        override suspend fun clear() = Unit
    }

    private class MemorySettings : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        override suspend fun getLastSeq() = settings.value.lastSeq
        override suspend fun setLastSeq(seq: Long) = settings.update { it.copy(lastSeq = seq) }
        override suspend fun setThemePreset(preset: ThemePreset) = Unit
        override suspend fun syncLanguageFromSystem(language: AppLanguage) = Unit
        override suspend fun setPushMode(mode: app.rafiq.core.contracts.PushMode) = Unit
        override suspend fun setUseFakeServer(enabled: Boolean) = Unit
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) = Unit
    }
}
