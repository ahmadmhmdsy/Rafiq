package app.rafiq.data.ai

import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.net.CleartextGuardInterceptor
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiResponse
import app.rafiq.domain.ai.AiRole
import app.rafiq.domain.ai.AiToolCall
import app.rafiq.domain.ai.AiToolDefinition
import app.rafiq.domain.ai.LlmClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class OpenAiCompatLlmClient(
    private val isDebug: Boolean,
    private val log: RafiqLog = RafiqLog(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    client: OkHttpClient? = null,
) : LlmClient {

    private val httpClient: OkHttpClient = client ?: OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(CleartextGuardInterceptor(isDebug))
        .build()

    override suspend fun complete(
        config: AiProviderConfig,
        systemPrompt: String,
        messages: List<AiMessage>,
        tools: List<AiToolDefinition>,
    ): AiResponse = withContext(ioDispatcher) {
        val url = buildChatCompletionsUrl(config.baseUrl)
        val payload = buildRequestPayload(config, systemPrompt, messages, tools)
        val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)

        val requestBuilder = Request.Builder()
            .url(url)
            .post(body)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
        if (config.apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${config.apiKey.trim()}")
        }

        log.info(TAG, "POST chat/completions model=${config.model} tools=${tools.size}")

        val response = try {
            httpClient.newCall(requestBuilder.build()).execute()
        } catch (e: IOException) {
            log.warn(TAG, "Network error calling OpenAI-compatible endpoint: ${e.message}")
            throw AiException("network_error", e.message ?: "Unable to reach AI provider")
        }

        response.use { res ->
            val rawBody = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw parseProviderError(res.code, rawBody, log)
            }
            parseResponse(rawBody)
        }
    }

    override suspend fun testConnection(config: AiProviderConfig): Result<String> = runCatching {
        val testConfig = config.copy(maxOutputTokens = 16)
        val res = complete(
            config = testConfig,
            systemPrompt = "Reply with OK.",
            messages = listOf(AiMessage(role = AiRole.USER, content = "ping")),
            tools = emptyList(),
        )
        res.text?.trim().orEmpty().ifBlank { "OK" }
    }

    internal fun buildChatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private fun buildRequestPayload(
        config: AiProviderConfig,
        systemPrompt: String,
        messages: List<AiMessage>,
        tools: List<AiToolDefinition>,
    ): JsonObject = buildJsonObject {
        put("model", config.model.trim())
        put("max_tokens", config.maxOutputTokens.coerceIn(16, 8192))
        put(
            "messages",
            buildJsonArray {
                if (systemPrompt.isNotBlank()) {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                }
                for (msg in messages) {
                    when (msg.role) {
                        AiRole.SYSTEM -> add(
                            buildJsonObject {
                                put("role", "system")
                                put("content", msg.content.orEmpty())
                            },
                        )

                        AiRole.USER -> add(
                            buildJsonObject {
                                put("role", "user")
                                put("content", msg.content.orEmpty())
                            },
                        )

                        AiRole.ASSISTANT -> add(
                            buildJsonObject {
                                put("role", "assistant")
                                if (!msg.content.isNullOrEmpty()) {
                                    put("content", msg.content)
                                } else {
                                    put("content", JsonNull)
                                }
                                if (msg.toolCalls.isNotEmpty()) {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            for (call in msg.toolCalls) {
                                                add(
                                                    buildJsonObject {
                                                        put("id", call.id)
                                                        put("type", "function")
                                                        put(
                                                            "function",
                                                            buildJsonObject {
                                                                put("name", call.name)
                                                                put("arguments", call.argumentsJson)
                                                            },
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            },
                        )

                        AiRole.TOOL -> add(
                            buildJsonObject {
                                put("role", "tool")
                                if (!msg.toolCallId.isNullOrBlank()) {
                                    put("tool_call_id", msg.toolCallId)
                                }
                                if (!msg.toolName.isNullOrBlank()) {
                                    put("name", msg.toolName)
                                }
                                put("content", msg.content.orEmpty())
                            },
                        )
                    }
                }
            },
        )
        if (tools.isNotEmpty()) {
            put(
                "tools",
                buildJsonArray {
                    for (tool in tools) {
                        add(
                            buildJsonObject {
                                put("type", "function")
                                put(
                                    "function",
                                    buildJsonObject {
                                        put("name", tool.name)
                                        put("description", tool.description)
                                        put("parameters", tool.parametersSchema)
                                    },
                                )
                            },
                        )
                    }
                },
            )
            put("tool_choice", "auto")
        }
    }

    private fun parseResponse(rawBody: String): AiResponse {
        val root = try {
            RafiqJson.parseToJsonElement(rawBody).jsonObject
        } catch (e: Exception) {
            throw AiException("invalid_response", "Could not parse AI provider response")
        }
        val choices = root["choices"] as? JsonArray
        val first = choices?.firstOrNull()?.jsonObject
            ?: throw AiException("invalid_response", "AI provider returned no choices")
        val stopReason = first["finish_reason"]?.jsonPrimitive?.contentOrNull
        val messageObj = first["message"]?.jsonObject
            ?: throw AiException("invalid_response", "AI provider returned no message")

        val textContent = messageObj["content"]?.let { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull
                is JsonArray -> el.mapNotNull { part ->
                    runCatching { part.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                }.joinToString("\n").takeIf { it.isNotBlank() }
                else -> null
            }
        }

        val toolCalls = messageObj["tool_calls"]?.let { el ->
            runCatching {
                el.jsonArray.mapIndexedNotNull { idx, item ->
                    val obj = item.jsonObject
                    val fn = obj["function"]?.jsonObject ?: return@mapIndexedNotNull null
                    val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                    val argsRaw = fn["arguments"]?.let { argEl ->
                        if (argEl is JsonPrimitive) argEl.contentOrNull else argEl.toString()
                    }.orEmpty().ifBlank { "{}" }
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "call_$idx"
                    AiToolCall(id = id, name = name, argumentsJson = argsRaw)
                }
            }.getOrDefault(emptyList())
        }.orEmpty()

        return AiResponse(
            text = textContent?.takeIf { it.isNotBlank() },
            toolCalls = toolCalls,
            stopReason = stopReason,
        )
    }

    companion object {
        private const val TAG = "OpenAiCompatLlmClient"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun parseProviderError(httpStatus: Int, rawBody: String, log: RafiqLog): AiException {
            val extractedMessage = runCatching {
                val obj = RafiqJson.parseToJsonElement(rawBody).jsonObject
                val errorObj = obj["error"]
                when (errorObj) {
                    is JsonObject -> errorObj["message"]?.jsonPrimitive?.contentOrNull
                    is JsonPrimitive -> errorObj.contentOrNull
                    else -> obj["message"]?.jsonPrimitive?.contentOrNull
                }
            }.getOrNull()?.take(240)

            val code = when (httpStatus) {
                401 -> "unauthorized"
                403 -> "forbidden"
                404 -> "not_found"
                429 -> "rate_limited"
                in 500..599 -> "server_error"
                else -> "http_$httpStatus"
            }
            val safeMessage = extractedMessage?.takeIf { it.isNotBlank() } ?: "Provider error ($httpStatus)"
            log.warn(TAG, "Provider returned HTTP $httpStatus (code=$code)")
            return AiException(code = code, message = safeMessage, httpStatus = httpStatus)
        }
    }
}
