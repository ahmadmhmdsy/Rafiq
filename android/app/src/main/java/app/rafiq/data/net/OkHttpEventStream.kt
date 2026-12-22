package app.rafiq.data.net

import app.rafiq.BuildConfig
import app.rafiq.core.contracts.ConnState
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventStream
import app.rafiq.core.contracts.SessionStore
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class OkHttpEventStream(
    private val sessionStore: SessionStore,
    private val lastAppliedSeqProvider: suspend () -> Long,
    private val log: RafiqLog = RafiqLog(),
    private val isDebug: Boolean = BuildConfig.DEBUG,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backoffDelaysMs: List<Long> = DEFAULT_BACKOFF_MS,
    private val jitterMsProvider: (Long) -> Long = { baseMs ->
        val maxJitter = (baseMs / 5L).coerceAtLeast(1L)
        Random.nextLong(0L, maxJitter + 1L)
    },
    private val networkAvailable: StateFlow<Boolean> = MutableStateFlow(true),
    okHttpClient: OkHttpClient? = null,
) : EventStream {

    private val client: OkHttpClient = (okHttpClient?.newBuilder() ?: OkHttpClient.Builder())
        .connectTimeout(10L, TimeUnit.SECONDS)
        .readTimeout(0L, TimeUnit.MILLISECONDS)
        .pingInterval(25L, TimeUnit.SECONDS)
        .addInterceptor(CleartextGuardInterceptor(isDebug))
        .build()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var streamJob: Job? = null

    @Volatile
    private var activeWebSocket: WebSocket? = null

    private val _state = MutableStateFlow(ConnState.DISCONNECTED)
    override val state: StateFlow<ConnState> = _state.asStateFlow()

    private val _retryDelayMs = MutableStateFlow<Long?>(null)

    /** Length of the current wait before the next reconnect; null when no retry is scheduled. */
    val retryDelayMs: StateFlow<Long?> = _retryDelayMs.asStateFlow()

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 256)
    override val events: SharedFlow<Event> = _events.asSharedFlow()

    override fun start(sinceSeq: Long) {
        stopInternal(updateStateToDisconnected = false)
        streamJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var backoffIndex = 0
            var attempt = 0
            while (isActive) {
                if (!networkAvailable.value) {
                    setState(ConnState.DISCONNECTED)
                    log.info(TAG, "stream_network_lost; waiting before connecting")
                    networkAvailable.first { it }
                    backoffIndex = 0
                    attempt = 0
                    log.info(TAG, "stream_network_available; connecting immediately")
                    continue
                }

                val session = sessionStore.load()
                if (session == null) {
                    setState(ConnState.DISCONNECTED)
                    log.warn(TAG, "Cannot start WebSocket stream: no saved session")
                    return@launch
                }

                val resumeSeq = maxOf(sinceSeq, lastAppliedSeqProvider())
                val wsUrl = buildWebSocketUrl(session.baseUrl, resumeSeq)
                if (wsUrl == null) {
                    setState(ConnState.DISCONNECTED)
                    log.warn(TAG, "Cannot start WebSocket stream: disallowed or invalid baseUrl")
                    return@launch
                }

                setState(ConnState.CONNECTING)
                log.info(TAG, "Connecting WebSocket stream to ${wsUrl.logSafe} since=$resumeSeq")

                val request = Request.Builder()
                    .url(wsUrl.rawUrl)
                    .header("Authorization", "Bearer ${session.token}")
                    .build()

                val signals = Channel<StreamSignal>(Channel.UNLIMITED)
                val socket = client.newWebSocket(
                    request,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            signals.trySend(StreamSignal.Opened)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            handleFrame(text, signals)
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(NORMAL_CLOSE_CODE, null)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            signals.trySend(StreamSignal.Closed(code, reason))
                            signals.close()
                        }

                        override fun onFailure(
                            webSocket: WebSocket,
                            t: Throwable,
                            response: Response?,
                        ) {
                            signals.trySend(StreamSignal.Failed(t, response?.code))
                            signals.close()
                        }
                    },
                )
                activeWebSocket = socket

                val networkWatcher = launch {
                    networkAvailable.first { !it }
                    log.info(TAG, "stream_network_lost since=$resumeSeq; tearing down WebSocket")
                    setState(ConnState.DISCONNECTED)
                    socket.cancel()
                    signals.trySend(StreamSignal.NetworkLost)
                }

                var stopPerm = false
                var lostDuringSession = false
                try {
                    for (signal in signals) {
                        when (signal) {
                            StreamSignal.Opened -> {
                                backoffIndex = 0
                                attempt = 0
                                setState(ConnState.CONNECTED)
                                log.info(TAG, "WebSocket connected since=$resumeSeq")
                            }

                            is StreamSignal.EventFrame -> {
                                _events.emit(signal.event)
                            }

                            StreamSignal.NetworkLost -> {
                                lostDuringSession = true
                                break
                            }

                            is StreamSignal.Closed -> {
                                if (signal.code == CLOSE_CODE_UNAUTHORIZED) {
                                    setState(ConnState.UNAUTHORIZED)
                                    log.warn(TAG, "WebSocket closed with 4401 unauthorized; stopping")
                                    stopPerm = true
                                } else {
                                    log.warn(TAG, "WebSocket closed (code=${signal.code})")
                                }
                                break
                            }

                            is StreamSignal.Failed -> {
                                if (signal.httpCode == 401) {
                                    setState(ConnState.UNAUTHORIZED)
                                    log.warn(TAG, "WebSocket handshake rejected (401); stopping")
                                    stopPerm = true
                                } else {
                                    log.warn(
                                        TAG,
                                        "WebSocket failure: ${signal.error::class.simpleName}: ${signal.error.message ?: ""}",
                                    )
                                }
                                break
                            }
                        }
                    }
                } finally {
                    networkWatcher.cancel()
                    if (activeWebSocket === socket) {
                        activeWebSocket = null
                    }
                    socket.cancel()
                    signals.close()
                }

                if (stopPerm || !isActive) {
                    return@launch
                }

                setState(ConnState.DISCONNECTED)
                if (!networkAvailable.value) {
                    log.info(TAG, "waiting for network before reconnecting")
                    networkAvailable.first { it }
                    backoffIndex = 0
                    attempt = 0
                    log.info(TAG, "stream_network_available; reconnecting immediately")
                    continue
                }
                if (lostDuringSession) {
                    backoffIndex = 0
                    attempt = 0
                    log.info(TAG, "stream_network_available; reconnecting immediately")
                    continue
                }

                val baseBackoff = backoffDelaysMs[minOf(backoffIndex, backoffDelaysMs.lastIndex)]
                backoffIndex = (backoffIndex + 1).coerceAtMost(backoffDelaysMs.lastIndex)
                val jitter = jitterMsProvider(baseBackoff).coerceAtLeast(0L)
                val totalDelay = baseBackoff + jitter
                attempt += 1
                log.info(TAG, "Reconnecting WebSocket in ${totalDelay}ms")
                log.info(TAG, "stream_reconnect attempt=$attempt delay_ms=$totalDelay")
                _retryDelayMs.value = totalDelay
                // A network that disappears while waiting makes the countdown meaningless.
                val lost = withTimeoutOrNull(totalDelay) { networkAvailable.first { !it } } != null
                _retryDelayMs.value = null
                if (lost) continue
            }
        }
    }

    override fun stop() {
        stopInternal(updateStateToDisconnected = true)
        log.info(TAG, "WebSocket stream stopped")
    }

    private fun setState(next: ConnState) {
        val previous = _state.getAndUpdate { next }
        if (previous != next) log.info(TAG, "stream_state state=${next.name.lowercase()}")
    }

    private fun stopInternal(updateStateToDisconnected: Boolean) {
        streamJob?.cancel()
        streamJob = null
        _retryDelayMs.value = null
        activeWebSocket?.close(NORMAL_CLOSE_CODE, "Stopped")
        activeWebSocket = null
        if (updateStateToDisconnected) {
            setState(ConnState.DISCONNECTED)
        }
    }

    private fun handleFrame(text: String, signals: Channel<StreamSignal>) {
        try {
            val element = RafiqJson.parseToJsonElement(text)
            val obj = element as? JsonObject ?: return
            val kind = obj["kind"]?.jsonPrimitive?.contentOrNull
            if (kind == PING_KIND) {
                return
            }
            val event = RafiqJson.decodeFromJsonElement<Event>(obj)
            signals.trySend(StreamSignal.EventFrame(event))
        } catch (e: Exception) {
            log.warn(TAG, "Ignored malformed WebSocket frame (${e::class.simpleName})")
        }
    }

    private fun buildWebSocketUrl(baseUrl: String, sinceSeq: Long): WebSocketTarget? {
        val httpBase = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        if (!CleartextPolicy.isUrlAllowed(httpBase, isDebug)) {
            return null
        }
        val builtHttp = httpBase.newBuilder()
            .addPathSegment("v1")
            .addPathSegment("stream")
            .addQueryParameter("since", sinceSeq.toString())
            .build()
        val httpStr = builtHttp.toString()
        val wsStr = when {
            httpStr.startsWith("https://", ignoreCase = true) -> "wss://" + httpStr.substring(8)
            httpStr.startsWith("http://", ignoreCase = true) -> "ws://" + httpStr.substring(7)
            else -> return null
        }
        return WebSocketTarget(
            rawUrl = wsStr,
            logSafe = "${if (builtHttp.isHttps) "wss" else "ws"}://${builtHttp.host}:${builtHttp.port}${builtHttp.encodedPath}",
        )
    }

    private data class WebSocketTarget(
        val rawUrl: String,
        val logSafe: String,
    )

    private sealed interface StreamSignal {
        data object Opened : StreamSignal
        data object NetworkLost : StreamSignal
        data class EventFrame(val event: Event) : StreamSignal
        data class Closed(val code: Int, val reason: String) : StreamSignal
        data class Failed(val error: Throwable, val httpCode: Int?) : StreamSignal
    }

    companion object {
        private const val TAG = "OkHttpEventStream"
        private const val PING_KIND = "ping"
        private const val NORMAL_CLOSE_CODE = 1000
        const val CLOSE_CODE_UNAUTHORIZED = 4401

        val DEFAULT_BACKOFF_MS = listOf(
            1_000L,
            2_000L,
            4_000L,
            8_000L,
            16_000L,
            30_000L,
        )
    }
}
