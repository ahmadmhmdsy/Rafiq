package app.rafiq.data.net

import app.rafiq.BuildConfig
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.DecisionRequest
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.core.contracts.PairRequest
import app.rafiq.core.contracts.PairResponse
import app.rafiq.core.contracts.PairingLink
import app.rafiq.core.contracts.PushRegistration
import app.rafiq.core.contracts.RepoInfo
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskArtifact
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.core.contracts.TaskFileContent
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.TaskFileUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class HttpAgentApi(
    private val sessionStore: SessionStore,
    private val log: RafiqLog = RafiqLog(),
    private val isDebug: Boolean = BuildConfig.DEBUG,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
    okHttpClient: OkHttpClient? = null,
) : AgentApi {

    internal val httpClient: OkHttpClient = (okHttpClient?.newBuilder() ?: OkHttpClient.Builder())
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        // Drop idle connections before the server does (uvicorn closes them after 5 s).
        // Retries are off so a POST is never sent twice; a POST written to a connection
        // the server already closed fails with "unexpected end of stream".
        .connectionPool(ConnectionPool(MAX_IDLE_CONNECTIONS, IDLE_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS))
        .addInterceptor(CleartextGuardInterceptor(isDebug))
        .build()

    override suspend fun health(baseUrl: String): String {
        val url = buildUrl(baseUrl, listOf("v1", "health"))
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", JSON_MEDIA_TYPE_STR)
            .build()
        val body = executeWithRetry(request, authenticated = false)
        val obj = decodeBody<JsonObject>(body, httpStatus = 200)
        return obj["server_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw ApiException("invalid_response", "Missing server_id in health response", 200)
    }

    override suspend fun pair(link: PairingLink, deviceName: String): PairResponse {
        val url = buildUrl(link.baseUrl, listOf("v1", "pair"))
        val payload = RafiqJson.encodeToString(
            PairRequest(
                code = link.code,
                deviceName = deviceName,
                platform = "android",
            ),
        )
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", JSON_MEDIA_TYPE_STR)
            .build()
        val body = executeWithRetry(request, authenticated = false)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun tasks(state: TaskState?): List<Task> {
        val session = requireSession()
        val query = state?.let { mapOf("state" to it.toWireValue()) }.orEmpty()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks"), query)
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun task(id: String): Task {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks", id))
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun taskEvents(id: String, since: Long): List<Event> {
        val session = requireSession()
        val url = buildUrl(
            session.baseUrl,
            listOf("v1", "tasks", id, "events"),
            mapOf("since" to since.toString()),
        )
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun startTask(request: NewTaskRequest): Task {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks"))
        val payload = RafiqJson.encodeToString(request)
        val body = executeAuthedPost(url, session, payload)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun sendToTask(taskId: String, text: String) {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks", taskId, "messages"))
        val payload = RafiqJson.encodeToString(buildJsonObject { put("text", text) })
        executeAuthedPost(url, session, payload)
    }

    override suspend fun cancelTask(taskId: String): Task {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks", taskId, "cancel"))
        val body = executeAuthedPost(url, session, EMPTY_JSON_OBJECT)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun markDone(taskId: String): Task {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks", taskId, "done"))
        val body = executeAuthedPost(url, session, EMPTY_JSON_OBJECT)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun diff(taskId: String): TaskDiff {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks", taskId, "diff"))
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun approvals(pendingOnly: Boolean): List<Approval> {
        val session = requireSession()
        val query = if (pendingOnly) mapOf("state" to "pending") else emptyMap()
        val url = buildUrl(session.baseUrl, listOf("v1", "approvals"), query)
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun decide(
        approvalId: String,
        decision: Decision,
        clientDecisionId: String,
    ): Approval {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "approvals", approvalId, "decision"))
        val payload = RafiqJson.encodeToString(
            DecisionRequest(decision = decision, clientDecisionId = clientDecisionId),
        )
        val body = executeAuthedPost(url, session, payload)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun chat(text: String, clientMsgId: String): String {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "chat"))
        val payload = RafiqJson.encodeToString(
            buildJsonObject {
                put("text", text)
                put("client_msg_id", clientMsgId)
            },
        )
        val body = executeAuthedPost(url, session, payload)
        val obj = decodeBody<JsonObject>(body, httpStatus = 200)
        return obj["message_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw ApiException("invalid_response", "Missing message_id in chat response", 200)
    }

    override suspend fun chatHistory(before: String?, limit: Int): List<ChatMessage> {
        val session = requireSession()
        val query = buildMap {
            put("limit", limit.toString())
            if (before != null) put("before", before)
        }
        val url = buildUrl(session.baseUrl, listOf("v1", "chat", "messages"), query)
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun eventsSince(seq: Long, limit: Int): List<Event> {
        val session = requireSession()
        val url = buildUrl(
            session.baseUrl,
            listOf("v1", "events"),
            mapOf("since" to seq.toString(), "limit" to limit.toString()),
        )
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun agents(): List<AgentInfo> {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "agents"))
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun repos(): List<RepoInfo> {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "repos"))
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun devices(): List<Device> {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "devices"))
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun revokeDevice(id: String) {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "devices", id))
        val request = Request.Builder()
            .url(url)
            .delete()
            .header("Authorization", "Bearer ${session.token}")
            .header("Accept", JSON_MEDIA_TYPE_STR)
            .build()
        executeWithRetry(request, authenticated = true)
    }

    override suspend fun pushConfig(): String {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "push", "config"))
        val body = executeAuthedGet(url, session)
        val obj = decodeBody<JsonObject>(body, httpStatus = 200)
        return obj["vapid_public_key"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw ApiException(
                "invalid_response",
                "Missing vapid_public_key in push config response",
                200,
            )
    }

    override suspend fun registerPush(registration: PushRegistration) {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "devices", "me", "push"))
        val payload = RafiqJson.encodeToString(registration)
        executeAuthedPut(url, session, payload)
    }

    override suspend fun costs(days: Int): List<CostDay> {
        val session = requireSession()
        val url = buildUrl(
            session.baseUrl,
            listOf("v1", "costs"),
            mapOf("days" to days.toString()),
        )
        val body = executeAuthedGet(url, session)
        return decodeBody(body, httpStatus = 200)
    }

    override suspend fun taskArtifacts(taskId: String): List<TaskArtifact> {
        val session = requireSession()
        val url = buildUrl(session.baseUrl, listOf("v1", "tasks", taskId, "artifacts"))
        return try {
            val body = executeAuthedGet(url, session)
            decodeBody(body, httpStatus = 200)
        } catch (e: ApiException) {
            // The frozen server contract (docs/blueprint/contracts.md) has no /artifacts route, so a
            // stock RafiqSham server answers 404. Treat that as "no files" instead of a broken Files tab;
            // a server that does implement the route still fills the tab unchanged.
            if (e.httpStatus == 404) {
                log.info(TAG, "GET /v1/tasks/$taskId/artifacts -> 404; server has no artifacts endpoint, showing no files")
                emptyList()
            } else {
                throw e
            }
        }
    }

    override suspend fun taskFile(taskId: String, path: String): TaskFileContent {
        val safePath = requireSafePath(path)
        val session = requireSession()
        val url = buildUrl(
            session.baseUrl,
            listOf("v1", "tasks", taskId, "file"),
            mapOf("path" to safePath),
        )
        return try {
            val body = executeAuthedGet(url, session)
            decodeBody(body, httpStatus = 200)
        } catch (e: ApiException) {
            throw unsupportedFilePreview(e)
        }
    }

    override suspend fun taskFileBytes(taskId: String, path: String): ByteArray {
        val safePath = requireSafePath(path)
        val session = requireSession()
        val url = buildUrl(
            session.baseUrl,
            listOf("v1", "tasks", taskId, "file", "raw"),
            mapOf("path" to safePath),
        )
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${session.token}")
            .header("Accept", "*/*")
            .build()
        return try {
            executeBytesWithRetry(
                request = request,
                authenticated = true,
                maxBytes = TaskFileUtils.MAX_IMAGE_PREVIEW_BYTES,
            )
        } catch (e: ApiException) {
            throw unsupportedFilePreview(e)
        }
    }

    /** A stock server has no /file or /file/raw route (outside the frozen contract): make the 404 clear. */
    private fun unsupportedFilePreview(e: ApiException): ApiException =
        if (e.httpStatus == 404) {
            ApiException(
                code = "not_supported",
                message = "File previews are not available on this server.",
                httpStatus = 404,
            )
        } else {
            e
        }

    private fun requireSafePath(path: String): String =
        TaskFileUtils.validateSafeRelativePath(path)
            ?: throw ApiException("invalid_path", "Invalid or unsafe file path", 400)

    private suspend fun requireSession(): Session =
        sessionStore.load()
            ?: throw ApiException("unauthorized", "Not paired with a server", 401)

    private suspend fun executeAuthedGet(url: HttpUrl, session: Session): String {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${session.token}")
            .header("Accept", JSON_MEDIA_TYPE_STR)
            .build()
        return executeWithRetry(request, authenticated = true)
    }

    private suspend fun executeAuthedPost(
        url: HttpUrl,
        session: Session,
        jsonBody: String,
    ): String {
        val request = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer ${session.token}")
            .header("Accept", JSON_MEDIA_TYPE_STR)
            .build()
        return executeWithRetry(request, authenticated = true)
    }

    private suspend fun executeAuthedPut(
        url: HttpUrl,
        session: Session,
        jsonBody: String,
    ): String {
        val request = Request.Builder()
            .url(url)
            .put(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer ${session.token}")
            .header("Accept", JSON_MEDIA_TYPE_STR)
            .build()
        return executeWithRetry(request, authenticated = true)
    }

    private fun buildUrl(
        baseUrl: String,
        segments: List<String>,
        query: Map<String, String> = emptyMap(),
    ): HttpUrl {
        val trimmed = baseUrl.trim().trimEnd('/')
        val base = trimmed.toHttpUrlOrNull()
            ?: throw IOException("Invalid base URL: $baseUrl")
        if (!CleartextPolicy.isUrlAllowed(base, isDebug)) {
            throw IOException("Cleartext traffic is not allowed for host: ${base.host}")
        }
        val builder = base.newBuilder()
        for (segment in segments) {
            builder.addPathSegment(segment)
        }
        for ((key, value) in query) {
            builder.addQueryParameter(key, value)
        }
        return builder.build()
    }

    private suspend fun executeWithRetry(
        request: Request,
        authenticated: Boolean,
    ): String = withContext(ioDispatcher) {
        val isGet = request.method.equals("GET", ignoreCase = true)
        val maxAttempts = if (isGet) 1 + MAX_GET_RETRIES else 1
        var attempt = 0
        while (true) {
            try {
                return@withContext executeOnce(request, authenticated)
            } catch (c: CancellationException) {
                throw c
            } catch (e: ApiException) {
                throw e
            } catch (io: IOException) {
                attempt++
                if (!isGet || attempt >= maxAttempts) {
                    log.warn(
                        TAG,
                        "${request.method} ${request.url.encodedPath} failed after $attempt attempt(s): ${io.message ?: io::class.simpleName}",
                    )
                    throw io
                }
                log.warn(
                    TAG,
                    "${request.method} ${request.url.encodedPath} IO failure (retry $attempt/$MAX_GET_RETRIES)",
                )
                if (retryDelayMs > 0L) {
                    delay(retryDelayMs)
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private suspend fun executeOnce(request: Request, authenticated: Boolean): String =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            val status = res.code
                            val bodyText = try {
                                res.body?.string().orEmpty()
                            } catch (io: IOException) {
                                if (continuation.isActive) {
                                    continuation.resumeWithException(io)
                                }
                                return
                            }
                            val path = request.url.encodedPath
                            if (res.isSuccessful) {
                                log.info(TAG, "${request.method} $path -> $status")
                                if (continuation.isActive) {
                                    continuation.resume(bodyText)
                                }
                            } else {
                                val apiException = parseError(status, bodyText, authenticated)
                                log.warn(
                                    TAG,
                                    "${request.method} $path -> $status (${apiException.code})",
                                )
                                if (continuation.isActive) {
                                    continuation.resumeWithException(apiException)
                                }
                            }
                        }
                    }
                },
            )
        }

    private suspend fun executeBytesWithRetry(
        request: Request,
        authenticated: Boolean,
        maxBytes: Long,
    ): ByteArray = withContext(ioDispatcher) {
        val maxAttempts = 1 + MAX_GET_RETRIES
        var attempt = 0
        while (true) {
            try {
                return@withContext executeBytesOnce(request, authenticated, maxBytes)
            } catch (c: CancellationException) {
                throw c
            } catch (e: ApiException) {
                throw e
            } catch (io: IOException) {
                attempt++
                if (attempt >= maxAttempts) {
                    log.warn(
                        TAG,
                        "${request.method} ${request.url.encodedPath} bytes failed after $attempt attempt(s): ${io.message ?: io::class.simpleName}",
                    )
                    throw io
                }
                if (retryDelayMs > 0L) {
                    delay(retryDelayMs)
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private suspend fun executeBytesOnce(
        request: Request,
        authenticated: Boolean,
        maxBytes: Long,
    ): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = httpClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val status = res.code
                        val path = request.url.encodedPath
                        if (!res.isSuccessful) {
                            val errText = runCatching { res.body?.string().orEmpty() }.getOrDefault("")
                            val apiException = parseError(status, errText, authenticated)
                            log.warn(TAG, "${request.method} $path -> $status (${apiException.code})")
                            if (continuation.isActive) {
                                continuation.resumeWithException(apiException)
                            }
                            return
                        }
                        val contentLength = res.body?.contentLength() ?: -1L
                        if (contentLength > maxBytes) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    ApiException(
                                        code = "file_too_large",
                                        message = "File exceeds preview limit (${TaskFileUtils.formatByteSize(maxBytes)})",
                                        httpStatus = 413,
                                    ),
                                )
                            }
                            return
                        }
                        val bytes = try {
                            val source = res.body?.byteStream()
                            if (source == null) {
                                ByteArray(0)
                            } else {
                                source.use { stream ->
                                    val buffer = java.io.ByteArrayOutputStream()
                                    val chunk = ByteArray(8192)
                                    var total = 0L
                                    while (true) {
                                        val read = stream.read(chunk)
                                        if (read < 0) break
                                        total += read
                                        if (total > maxBytes) {
                                            if (continuation.isActive) {
                                                continuation.resumeWithException(
                                                    ApiException(
                                                        code = "file_too_large",
                                                        message = "File exceeds preview limit (${TaskFileUtils.formatByteSize(maxBytes)})",
                                                        httpStatus = 413,
                                                    ),
                                                )
                                            }
                                            return
                                        }
                                        buffer.write(chunk, 0, read)
                                    }
                                    buffer.toByteArray()
                                }
                            }
                        } catch (io: IOException) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(io)
                            }
                            return
                        }
                        log.info(TAG, "${request.method} $path -> $status (${bytes.size} bytes)")
                        if (continuation.isActive) {
                            continuation.resume(bytes)
                        }
                    }
                }
            },
        )
    }

    private fun parseError(
        httpStatus: Int,
        bodyText: String,
        authenticated: Boolean,
    ): ApiException {
        val envelope = runCatching {
            if (bodyText.isBlank()) null else RafiqJson.decodeFromString<ErrorEnvelope>(bodyText)
        }.getOrNull()

        val rawCode = envelope?.error?.code?.takeIf { it.isNotBlank() }
        val rawMessage = envelope?.error?.message?.takeIf { it.isNotBlank() }

        val code = when {
            authenticated && httpStatus == 401 -> "unauthorized"
            rawCode != null -> rawCode
            httpStatus == 401 -> "unauthorized"
            httpStatus == 403 -> "forbidden"
            httpStatus == 404 -> "not_found"
            httpStatus == 409 -> "conflict"
            httpStatus == 429 -> "rate_limited"
            httpStatus in 500..599 -> "server_error"
            else -> "http_$httpStatus"
        }

        val message = rawMessage
            ?: bodyText.trim().takeIf { it.isNotBlank() && !it.startsWith("<") }
            ?: "HTTP $httpStatus"

        return ApiException(code = code, message = message, httpStatus = httpStatus)
    }

    private inline fun <reified T> decodeBody(body: String, httpStatus: Int): T {
        return try {
            RafiqJson.decodeFromString<T>(body)
        } catch (e: Exception) {
            throw ApiException(
                code = "invalid_response",
                message = "Invalid JSON response: ${e.message ?: "parse error"}",
                httpStatus = httpStatus,
            )
        }
    }

    private fun TaskState.toWireValue(): String = when (this) {
        TaskState.WORKING -> "working"
        TaskState.NEEDS_YOU -> "needs_you"
        TaskState.BLOCKED -> "blocked"
        TaskState.DONE -> "done"
        TaskState.FAILED -> "failed"
        TaskState.CANCELLED -> "cancelled"
    }

    @Serializable
    private data class ErrorEnvelope(
        val error: ErrorDetail? = null,
    )

    @Serializable
    private data class ErrorDetail(
        val code: String? = null,
        val message: String? = null,
    )

    companion object {
        private const val TAG = "HttpAgentApi"
        private const val JSON_MEDIA_TYPE_STR = "application/json; charset=utf-8"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val EMPTY_JSON_OBJECT = "{}"
        private const val CONNECT_TIMEOUT_SECONDS = 10L
        private const val READ_TIMEOUT_SECONDS = 30L
        private const val MAX_IDLE_CONNECTIONS = 5

        /** Below uvicorn's default keep-alive (5 s); see the connection pool comment. */
        internal const val IDLE_KEEP_ALIVE_SECONDS = 4L
        private const val MAX_GET_RETRIES = 2
        private const val DEFAULT_RETRY_DELAY_MS = 150L
    }
}
