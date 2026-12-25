package app.rafiq.data.ai

import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.net.CleartextGuardInterceptor
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiModelInfo
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderPreset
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

        parseResponse(send(requestBuilder.build()))
    }

    private suspend fun send(request: Request): String {
        val (status, rawBody) = try {
            httpClient.fetchText(request)
        } catch (e: IOException) {
            log.warn(TAG, "Network error calling OpenAI-compatible endpoint: ${e.message}")
            throw AiException("network_error", e.message ?: "Unable to reach AI provider")
        }
        if (status !in 200..299) throw parseProviderError(status, rawBody, log)
        return rawBody
    }

    override suspend fun listModels(config: AiProviderConfig): Result<List<AiModelInfo>> = resultOf {
        withContext(ioDispatcher) {
            val request = Request.Builder()
                .url(buildModelsUrl(config))
                .header("Accept", "application/json")
            if (config.apiKey.isNotBlank()) {
                request.header("Authorization", "Bearer ${config.apiKey.trim()}")
            }
            log.info(TAG, "GET models")
            parseModelList(send(request.build()))
        }
    }

    override suspend fun testConnection(config: AiProviderConfig): Result<String> = resultOf {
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

    internal fun buildModelsUrl(config: AiProviderConfig): String {
        val base = config.baseUrl.trim().trimEnd('/').removeSuffix("/chat/completions")
        return when {
            // OpenCode keeps its lists beside the OpenAI-style path, one for Go and one for pay as you go.
            base.startsWith("https://opencode.ai/inference") && base.endsWith("/openai/v1") ->
                base.removeSuffix("/openai/v1") + "/v1/models"
            // The assistant can't work with a model that can't call tools, and OpenRouter can leave those out.
            config.presetId == AiProviderPreset.OPENROUTER.id -> "$base/models?supported_parameters=tools"
            else -> "$base/models"
        }
    }

    private fun buildRequestPayload(
        config: AiProviderConfig,
        systemPrompt: String,
        messages: List<AiMessage>,
        tools: List<AiToolDefinition>,
    ): JsonObject = buildJsonObject {
        put("model", config.model.trim())
        // OpenAI's reasoning models refuse max_tokens. The other providers still expect it.
        val limitKey = if (config.presetId == AiProviderPreset.OPENAI.id) "max_completion_tokens" else "max_tokens"
        put(limitKey, config.maxOutputTokens.coerceIn(16, 8192))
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

        private val UNKNOWN_MODEL_TEXT = Regex(
            "not a valid model|no endpoints found for|(unknown|invalid) model|model\\b.{0,120}\\b(not found|does not exist|not exist|is not available)",
            RegexOption.IGNORE_CASE,
        )

        /** Each provider says "no such model" in its own way; a wrong address also gives a 404. */
        private fun isUnknownModel(httpStatus: Int, providerCode: String?, message: String?): Boolean = when {
            providerCode == "model_not_found" -> true
            httpStatus == 410 -> true
            httpStatus == 404 -> message != null &&
                (message.startsWith("model:") || UNKNOWN_MODEL_TEXT.containsMatchIn(message))
            httpStatus == 400 -> message != null && UNKNOWN_MODEL_TEXT.containsMatchIn(message)
            else -> false
        }

        internal fun parseProviderError(httpStatus: Int, rawBody: String, log: RafiqLog): AiException {
            val obj = runCatching { RafiqJson.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            val errorObj = obj?.get("error")
            val extractedMessage = runCatching {
                when (errorObj) {
                    is JsonObject -> errorObj["message"]?.jsonPrimitive?.contentOrNull
                    is JsonPrimitive -> errorObj.contentOrNull
                    else -> obj?.get("message")?.jsonPrimitive?.contentOrNull
                }
            }.getOrNull()?.take(240)

            val providerCode = ((errorObj as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull
            val code = when {
                isUnknownModel(httpStatus, providerCode, extractedMessage) -> "unknown_model"
                httpStatus == 401 -> "unauthorized"
                httpStatus == 403 -> "forbidden"
                httpStatus == 404 -> "not_found"
                httpStatus == 429 -> "rate_limited"
                httpStatus in 500..599 -> "server_error"
                else -> "http_$httpStatus"
            }
            val safeMessage = extractedMessage?.takeIf { it.isNotBlank() } ?: "Provider error ($httpStatus)"
            log.warn(TAG, "Provider returned HTTP $httpStatus (code=$code)")
            return AiException(code = code, message = safeMessage, httpStatus = httpStatus)
        }
    }
}
