package app.rafiq

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PairingLink
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushRegistration
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.UnauthorizedReportingAgentApi
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.net.CleartextPolicy
import app.rafiq.data.net.HttpAgentApi
import app.rafiq.data.net.OkHttpEventStream
import app.rafiq.data.net.StreamLifecycleCoordinator
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.SettingsScreen
import app.rafiq.ui.screens.SettingsViewModel
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HttpAgentApiAndEventStreamTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var server: MockWebServer
    private lateinit var database: RafiqDatabase
    private lateinit var settings: InMemorySettings
    private lateinit var sessionStore: InMemorySessionStore
    private lateinit var log: RafiqLog

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = InMemorySettings(useFakeServer = false)
        sessionStore = InMemorySessionStore(
            Session(
                baseUrl = "http://127.0.0.1:${server.port}",
                serverId = "srv_real",
                serverName = "home-lab",
                deviceId = "dev_1",
                token = "tok_secret_12345",
            ),
        )
        log = RafiqLog()
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun `http agent api configures 10s connect and 30s read timeouts`() {
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true)
        assertEquals(10_000, api.httpClient.connectTimeoutMillis)
        assertEquals(30_000, api.httpClient.readTimeoutMillis)
    }

    @Test
    fun `idle connections are dropped before the server closes them`() = runBlocking {
        // uvicorn closes idle keep-alive connections after 5 s. With retries off, a POST
        // written to such a connection fails with "unexpected end of stream" (seen on a
        // real phone over adb reverse). The pool must not reuse a connection idle that long.
        assertTrue(HttpAgentApi.IDLE_KEEP_ALIVE_SECONDS < 5)
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true)
        val url = "http://127.0.0.1:${server.port}"
        repeat(3) { server.enqueue(MockResponse().setBody("{\"status\":\"ok\",\"server_id\":\"srv_1\"}")) }

        api.health(url)
        api.health(url)
        assertEquals(0, server.takeRequest().sequenceNumber)
        assertEquals(1, server.takeRequest().sequenceNumber) // quick calls share a connection

        Thread.sleep((HttpAgentApi.IDLE_KEEP_ALIVE_SECONDS * 1000) + 500)
        api.health(url)
        assertEquals(0, server.takeRequest().sequenceNumber) // fresh connection after idling
    }

    @Test
    fun `error body json becomes ApiException with code message and httpStatus`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setBody("""{"error":{"code":"already_resolved","message":"Approval was already decided"}}"""),
        )
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)

        var caught: ApiException? = null
        try {
            api.decide("appr_1", Decision.APPROVE, "cid_1")
        } catch (e: ApiException) {
            caught = e
        }

        assertNotNull(caught)
        assertEquals("already_resolved", caught?.code)
        assertEquals("Approval was already decided", caught?.message)
        assertEquals(409, caught?.httpStatus)

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("POST", recorded?.method)
        assertEquals("/v1/approvals/appr_1/decision", recorded?.path)
        assertEquals("Bearer tok_secret_12345", recorded?.getHeader("Authorization"))
        assertFalse(log.lastLines(50).any { it.contains("tok_secret_12345") })
    }

    @Test
    fun `approvals query pending state only when pendingOnly and use decision endpoint`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)

        assertTrue(api.approvals(pendingOnly = true).isEmpty())
        assertTrue(api.approvals(pendingOnly = false).isEmpty())

        val pendingRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("GET", pendingRequest?.method)
        assertEquals("/v1/approvals", pendingRequest?.requestUrl?.encodedPath)
        assertEquals("pending", pendingRequest?.requestUrl?.queryParameter("state"))
        assertEquals("Bearer tok_secret_12345", pendingRequest?.getHeader("Authorization"))

        val allRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/v1/approvals", allRequest?.requestUrl?.encodedPath)
        assertNull(allRequest?.requestUrl?.queryParameter("state"))
    }

    @Test
    fun `sendToTask posts text to the messages endpoint`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)

        api.sendToTask("task_1", "Please add tests")

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("POST", recorded?.method)
        assertEquals("/v1/tasks/task_1/messages", recorded?.requestUrl?.encodedPath)
        assertEquals("Bearer tok_secret_12345", recorded?.getHeader("Authorization"))
        val body = recorded?.body?.readUtf8().orEmpty()
        assertEquals("Please add tests", RafiqJson.parseToJsonElement(body).jsonObject["text"]?.jsonPrimitive?.content)
    }

    @Test
    fun `chat history uses the messages endpoint with limit and before`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)

        assertTrue(api.chatHistory(before = "msg_9", limit = 25).isEmpty())

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("GET", recorded?.method)
        assertEquals("/v1/chat/messages", recorded?.requestUrl?.encodedPath)
        assertEquals("25", recorded?.requestUrl?.queryParameter("limit"))
        assertEquals("msg_9", recorded?.requestUrl?.queryParameter("before"))
        assertEquals("Bearer tok_secret_12345", recorded?.getHeader("Authorization"))
    }

    @Test
    fun `push config and device registration use exact contract paths and bodies`() = runBlocking {
        val vapid = "B" + "A".repeat(86)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"vapid_public_key":"$vapid"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(204))
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)

        assertEquals(vapid, api.pushConfig())
        api.registerPush(
            PushRegistration(
                mode = PushMode.NTFY,
                endpoint = "https://ntfy.example/up/abc",
                p256dh = "p256dh-key",
                auth = "auth-key",
            ),
        )

        val configRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("GET", configRequest?.method)
        assertEquals("/v1/push/config", configRequest?.requestUrl?.encodedPath)
        assertEquals("Bearer tok_secret_12345", configRequest?.getHeader("Authorization"))

        val putRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("PUT", putRequest?.method)
        assertEquals("/v1/devices/me/push", putRequest?.requestUrl?.encodedPath)
        assertEquals("Bearer tok_secret_12345", putRequest?.getHeader("Authorization"))
        val putBody = putRequest?.body?.readUtf8().orEmpty()
        val decoded = RafiqJson.decodeFromString<PushRegistration>(putBody)
        assertEquals(PushMode.NTFY, decoded.mode)
        assertEquals("https://ntfy.example/up/abc", decoded.endpoint)
        assertEquals("p256dh-key", decoded.p256dh)
        assertEquals("auth-key", decoded.auth)
        assertFalse(log.lastLines(50).any { it.contains("tok_secret_12345") })
    }

    @Test
    fun `http 401 becomes ApiException with code unauthorized`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"code":"token_revoked","message":"Device was removed"}}"""),
        )
        server.enqueue(MockResponse().setResponseCode(401))

        val rawApi = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)
        val monitor = SessionMonitor(sessionStore)
        val api = UnauthorizedReportingAgentApi(rawApi) { monitor.reportUnauthorized() }

        var firstError: ApiException? = null
        try {
            api.tasks()
        } catch (e: ApiException) {
            firstError = e
        }
        assertEquals("unauthorized", firstError?.code)
        assertEquals("Device was removed", firstError?.message)
        assertEquals(401, firstError?.httpStatus)
        assertTrue(monitor.isUnauthorized.value)

        var secondError: ApiException? = null
        try {
            api.eventsSince(0)
        } catch (e: ApiException) {
            secondError = e
        }
        assertEquals("unauthorized", secondError?.code)
        assertEquals(401, secondError?.httpStatus)
    }

    @Test
    fun `get retries twice on IOException while post does not retry`() = runBlocking {
        // Two network drops followed by a valid response => 3 GET attempts total.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"server_id":"srv_real"}"""))

        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)
        val serverId = api.health("http://127.0.0.1:${server.port}")
        assertEquals("srv_real", serverId)
        assertEquals(3, server.requestCount)

        // Ensure pair doesn't leak code in logs
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"device_id":"dev_9","token":"tok_new_99","server_id":"srv_real","server_name":"box"}"""),
        )
        val pairResp = api.pair(
            PairingLink(
                baseUrl = "http://127.0.0.1:${server.port}",
                code = "PAIRING_SECRET_CODE",
                serverId = "srv_real",
            ),
            deviceName = "Pixel",
        )
        assertEquals("dev_9", pairResp.deviceId)
        assertFalse(log.lastLines(50).any { it.contains("PAIRING_SECRET_CODE") })
        assertFalse(log.lastLines(50).any { it.contains("tok_new_99") })

        // POST must NOT retry on IOException.
        val countBeforePost = server.requestCount
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        var postFailed = false
        try {
            api.chat("hi", "c_1")
        } catch (_: IOException) {
            postFailed = true
        }
        assertTrue(postFailed)
        assertEquals(countBeforePost + 1, server.requestCount)
    }

    @Test
    fun `websocket replays events ignores ping and resumes from lastSeq applied by SyncRepository`() = runBlocking {
        val baseUrl = "http://127.0.0.1:${server.port}"
        val task1 = Task(
            id = "task_10",
            title = "Deploy staging",
            state = TaskState.WORKING,
            agent = "claude-code",
            createdAt = "2026-12-17T10:00:00Z",
            updatedAt = "2026-12-17T10:00:00Z",
        )
        val task2 = task1.copy(
            state = TaskState.DONE,
            updatedAt = "2026-12-17T10:02:00Z",
        )
        val event1 = Event(
            seq = 1L,
            id = "evt_1",
            ts = "2026-12-17T10:00:00Z",
            kind = EventKinds.TASK_CREATED,
            taskId = task1.id,
            data = RafiqJson.encodeToJsonElement(task1).jsonObject,
        )
        val event2 = Event(
            seq = 2L,
            id = "evt_2",
            ts = "2026-12-17T10:02:00Z",
            kind = EventKinds.TASK_UPDATED,
            taskId = task2.id,
            data = RafiqJson.encodeToJsonElement(task2).jsonObject,
        )

        val firstConnectionReceivedPingAndEvent = CompletableDeferred<Unit>()
        val secondConnectionOpened = CompletableDeferred<Unit>()
        var firstSocket: WebSocket? = null
        var secondSocket: WebSocket? = null

        // 1. Initial REST eventsSince(0) returns empty so WebSocket drives replay/resume.
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        // 2. First WebSocket connection sends ping + event1.
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        firstSocket = webSocket
                        webSocket.send("""{"kind":"ping"}""")
                        webSocket.send(RafiqJson.encodeToString(event1))
                        firstConnectionReceivedPingAndEvent.complete(Unit)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                },
            ),
        )

        // 3. Second WebSocket connection (after drop) sends event2.
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        secondSocket = webSocket
                        webSocket.send(RafiqJson.encodeToString(event2))
                        secondConnectionOpened.complete(Unit)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                },
            ),
        )

        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)
        lateinit var syncRepository: SyncRepository
        val stream = OkHttpEventStream(
            sessionStore = sessionStore,
            lastAppliedSeqProvider = { syncRepository.awaitLastAppliedSeq() },
            log = log,
            isDebug = true,
            backoffDelaysMs = listOf(20L),
            jitterMsProvider = { 0L },
            okHttpClient = OkHttpClient.Builder().pingInterval(0, TimeUnit.SECONDS).build(),
        )
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = stream,
            log = log,
            ioDispatcher = Dispatchers.IO,
        )
        val tasksRepository = TasksRepository(database.taskDao())

        try {
            syncRepository.refresh()
            val req1 = server.takeRequest(2, TimeUnit.SECONDS) // eventsSince
            assertEquals("/v1/events?since=0&limit=500", req1?.path)

            val wsReq1 = server.takeRequest(2, TimeUnit.SECONDS) // stream?since=0
            assertEquals("/v1/stream?since=0", wsReq1?.path)
            assertEquals("Bearer tok_secret_12345", wsReq1?.getHeader("Authorization"))

            withTimeout(5_000L) {
                firstConnectionReceivedPingAndEvent.await()
                while (settings.getLastSeq() < 1L) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            assertEquals(TaskState.WORKING, tasksRepository.observeTasks().first().single().state)

            // Drop the first socket so OkHttpEventStream reconnects using SyncRepository's applied lastSeq (= 1).
            firstSocket?.close(1011, "Simulated drop")

            withTimeout(5_000L) { secondConnectionOpened.await() }
            val wsReq2 = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("/v1/stream?since=1", wsReq2?.path)
            assertEquals("Bearer tok_secret_12345", wsReq2?.getHeader("Authorization"))

            withTimeout(5_000L) {
                while (settings.getLastSeq() < 2L) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            assertEquals(TaskState.DONE, tasksRepository.observeTasks().first().single().state)
        } finally {
            secondSocket?.close(1000, "Test done")
            syncRepository.stop()
        }
    }

    @Test
    fun `websocket close code 4401 sets stream state to UNAUTHORIZED and stops reconnecting`() = runBlocking {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.close(4401, "Device revoked")
                    }
                },
            ),
        )

        val stream = OkHttpEventStream(
            sessionStore = sessionStore,
            lastAppliedSeqProvider = { 0L },
            log = log,
            isDebug = true,
            backoffDelaysMs = listOf(10L),
            jitterMsProvider = { 0L },
            okHttpClient = OkHttpClient.Builder().pingInterval(0, TimeUnit.SECONDS).build(),
        )

        try {
            stream.start(sinceSeq = 0L)
            withTimeout(5_000L) {
                while (stream.state.value != ConnState.UNAUTHORIZED) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            kotlinx.coroutines.delay(80L)
            assertEquals(ConnState.UNAUTHORIZED, stream.state.value)
            // Only the single initial upgrade request should have been made (stopped, no reconnect).
            assertEquals(1, server.requestCount)
        } finally {
            stream.stop()
        }
    }


    @Test
    fun `stock server without artifact routes shows no files and maps preview 404 to not_supported`() = runBlocking {
        repeat(3) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(404)
                    .setBody("""{"error":{"code":"not_found","message":"Not Found"}}"""),
            )
        }
        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)

        // No /artifacts route on the stock server: the Files tab gets an empty list, not an error.
        assertTrue(api.taskArtifacts("task_1").isEmpty())

        var fileError: ApiException? = null
        try {
            api.taskFile("task_1", "docs/PLAN.md")
        } catch (e: ApiException) {
            fileError = e
        }
        assertEquals("not_supported", fileError?.code)
        assertEquals(404, fileError?.httpStatus)

        var rawError: ApiException? = null
        try {
            api.taskFileBytes("task_1", "docs/diagram.png")
        } catch (e: ApiException) {
            rawError = e
        }
        assertEquals("not_supported", rawError?.code)

        val artifactsRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/v1/tasks/task_1/artifacts", artifactsRequest?.requestUrl?.encodedPath)
        assertEquals("Bearer tok_secret_12345", artifactsRequest?.getHeader("Authorization"))
        val fileRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/v1/tasks/task_1/file", fileRequest?.requestUrl?.encodedPath)
        assertEquals("docs/PLAN.md", fileRequest?.requestUrl?.queryParameter("path"))
        val rawRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/v1/tasks/task_1/file/raw", rawRequest?.requestUrl?.encodedPath)
        assertEquals("docs/diagram.png", rawRequest?.requestUrl?.queryParameter("path"))
        assertFalse(log.lastLines(50).any { it.contains("tok_secret_12345") })
    }

    @Test
    fun `cleartext policy permits localhost 10_0_2_2 and private IPv4 only in debug`() {
        assertTrue(CleartextPolicy.isCleartextHostAllowed("localhost", isDebug = true))
        assertTrue(CleartextPolicy.isCleartextHostAllowed("10.0.2.2", isDebug = true))
        assertTrue(CleartextPolicy.isCleartextHostAllowed("127.0.0.1", isDebug = true))
        assertTrue(CleartextPolicy.isCleartextHostAllowed("192.168.1.42", isDebug = true))
        assertTrue(CleartextPolicy.isCleartextHostAllowed("10.24.0.5", isDebug = true))
        assertTrue(CleartextPolicy.isCleartextHostAllowed("172.16.0.1", isDebug = true))
        assertTrue(CleartextPolicy.isCleartextHostAllowed("172.31.255.254", isDebug = true))

        assertFalse(CleartextPolicy.isCleartextHostAllowed("172.32.0.1", isDebug = true))
        assertFalse(CleartextPolicy.isCleartextHostAllowed("8.8.8.8", isDebug = true))
        assertFalse(CleartextPolicy.isCleartextHostAllowed("example.com", isDebug = true))

        assertFalse(CleartextPolicy.isCleartextHostAllowed("localhost", isDebug = false))
        assertFalse(CleartextPolicy.isCleartextHostAllowed("10.0.2.2", isDebug = false))
        assertFalse(CleartextPolicy.isCleartextHostAllowed("192.168.1.42", isDebug = false))

        // Release HttpAgentApi blocks cleartext http:// URL before sending any request
        val releaseApi = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = false)
        var releaseBlocked = false
        try {
            runBlocking { releaseApi.tasks() }
        } catch (_: IOException) {
            releaseBlocked = true
        }
        assertTrue(releaseBlocked)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `stream lifecycle coordinator starts on foreground and stops 30s after background`() = runBlocking {
        val serverSockets = mutableListOf<WebSocket>()
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        synchronized(serverSockets) { serverSockets.add(webSocket) }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                },
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        synchronized(serverSockets) { serverSockets.add(webSocket) }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                },
            ),
        )

        val api = HttpAgentApi(sessionStore = sessionStore, log = log, isDebug = true, retryDelayMs = 0L)
        lateinit var syncRepository: SyncRepository
        val stream = OkHttpEventStream(
            sessionStore = sessionStore,
            lastAppliedSeqProvider = { syncRepository.awaitLastAppliedSeq() },
            log = log,
            isDebug = true,
            backoffDelaysMs = listOf(100L),
            jitterMsProvider = { 0L },
            okHttpClient = OkHttpClient.Builder().pingInterval(0, TimeUnit.SECONDS).build(),
        )
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = stream,
            log = log,
            ioDispatcher = Dispatchers.IO,
        )
        val coordinator = StreamLifecycleCoordinator(
            syncRepository = syncRepository,
            sessionStore = sessionStore,
            log = log,
            dispatcher = Dispatchers.IO,
            backgroundStopDelayMs = 100L,
        )
        val owner = object : LifecycleOwner {
            private val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }

        try {
            coordinator.onStart(owner)
            withTimeout(5_000L) {
                while (stream.state.value != ConnState.CONNECTED) {
                    kotlinx.coroutines.delay(10L)
                }
            }

            // Going to background and returning before delay cancels the scheduled stop
            coordinator.onStop(owner)
            kotlinx.coroutines.delay(25L)
            assertEquals(ConnState.CONNECTED, stream.state.value)
            coordinator.onStart(owner)
            withTimeout(5_000L) {
                while (stream.state.value != ConnState.CONNECTED) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            kotlinx.coroutines.delay(120L)
            assertEquals(ConnState.CONNECTED, stream.state.value)

            // Staying in background past the delay stops the stream
            coordinator.onStop(owner)
            withTimeout(5_000L) {
                while (stream.state.value != ConnState.DISCONNECTED) {
                    kotlinx.coroutines.delay(10L)
                }
            }
        } finally {
            syncRepository.stop()
            synchronized(serverSockets) {
                serverSockets.forEach { runCatching { it.close(1000, null) } }
            }
        }
    }

    @Test
    fun `settings developer section toggles useFakeServer switch`() = runTest {
        val devSettings = InMemorySettings(useFakeServer = true)
        val sessionMonitor = SessionMonitor(sessionStore)
        val syncRepo = SyncRepository(
            database = database,
            settingsRepository = devSettings,
            agentApi = HttpAgentApi(sessionStore = sessionMonitor, log = log),
            eventStream = OkHttpEventStream(sessionStore = sessionMonitor, lastAppliedSeqProvider = { 0L }),
            log = log,
        )
        val vm = SettingsViewModel(
            settingsRepository = devSettings,
            sessionMonitor = sessionMonitor,
            syncRepository = syncRepo,
        )

        composeTestRule.setContent {
            RafiqTheme {
                SettingsScreen(
                    viewModel = vm,
                    onPairAgain = {},
                    onServerForgotten = {},
                    onOpenAbout = {},
                    onOpenFakeScenarios = {},
                    onOpenDiagnostics = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_developer_use_fake_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()
            .performClick()
        composeTestRule.waitForIdle()

        assertFalse(devSettings.settings.first().useFakeServer)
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

    private class InMemorySettings(useFakeServer: Boolean = false) : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings(useFakeServer = useFakeServer))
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
