package app.rafiq.data.ai

import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.net.CleartextGuardInterceptor
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiModelInfo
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
import kotlinx.serialization.json.JsonObject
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

class AnthropicLlmClient(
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
        val url = buildMessagesUrl(config.baseUrl)
        val payload = buildRequestPayload(config, systemPrompt, messages, tools)
        val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)

        val requestBuilder = Request.Builder()
            .url(url)
            .post(body)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("anthropic-version", ANTHROPIC_VERSION)
        if (config.apiKey.isNotBlank()) {
            requestBuilder.header("x-api-key", config.apiKey.trim())
        }

        log.info(TAG, "POST v1/messages model=${config.model} tools=${tools.size}")

        parseResponse(send(requestBuilder.build()))
    }

    private suspend fun send(request: Request): String {
        val (status, rawBody) = try {
            httpClient.fetchText(request)
        } catch (e: IOException) {
            log.warn(TAG, "Network error calling Anthropic endpoint: ${e.message}")
            throw AiException("network_error", e.message ?: "Unable to reach Anthropic API")
        }
        if (status !in 200..299) throw OpenAiCompatLlmClient.parseProviderError(status, rawBody, log)
        return rawBody
    }

    override suspend fun listModels(config: AiProviderConfig): Result<List<AiModelInfo>> = resultOf {
        withContext(ioDispatcher) {
            val request = Request.Builder()
                // 1,000 is the most that one page can hold, far more than Anthropic offers.
                .url(buildMessagesUrl(config.baseUrl).removeSuffix("/messages") + "/models?limit=1000")
                .header("Accept", "application/json")
                .header("anthropic-version", ANTHROPIC_VERSION)
            if (config.apiKey.isNotBlank()) {
                request.header("x-api-key", config.apiKey.trim())
            }
            log.info(TAG, "GET v1/models")
            parseModelList(send(request.build()))
        }
    }

    override suspend fun testConnection(config: AiProviderConfig): Result<String> = resultOf {
        val res = complete(
            config = config.copy(maxOutputTokens = 16),
            systemPrompt = "Reply with OK.",
            messages = listOf(AiMessage(role = AiRole.USER, content = "ping")),
            tools = emptyList(),
        )
        res.text?.trim().orEmpty().ifBlank { "OK" }
    }

    internal fun buildMessagesUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/v1/messages") -> trimmed
            trimmed.endsWith("/v1") -> "$trimmed/messages"
            else -> "$trimmed/v1/messages"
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
        if (systemPrompt.isNotBlank()) {
            put("system", systemPrompt)
        }
        put(
            "messages",
            buildJsonArray {
                var i = 0
                while (i < messages.size) {
                    val msg = messages[i]
                    when (msg.role) {
                        AiRole.SYSTEM -> {
                            i++
                        }

                        AiRole.USER -> {
                            add(
                                buildJsonObject {
                                    put("role", "user")
                                    put("content", msg.content.orEmpty())
                                },
                            )
                            i++
                        }

                        AiRole.ASSISTANT -> {
                            add(
                                buildJsonObject {
                                    put("role", "assistant")
                                    put(
                                        "content",
                                        buildJsonArray {
                                            if (!msg.content.isNullOrBlank()) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "text")
                                                        put("text", msg.content)
                                                    },
                                                )
                                            }
                                            for (call in msg.toolCalls) {
                                                val parsedInput = runCatching {
                                                    RafiqJson.parseToJsonElement(call.argumentsJson).jsonObject
                                                }.getOrElse { JsonObject(emptyMap()) }
                                                add(
                                                    buildJsonObject {
                                                        put("type", "tool_use")
                                                        put("id", call.id)
                                                        put("name", call.name)
                                                        put("input", parsedInput)
                                                    },
                                                )
                                            }
                                        },
                                    )
                                },
                            )
                            i++
                        }

                        AiRole.TOOL -> {
                            // Anthropic expects consecutive tool_result blocks grouped in a single user turn.
                            val results = mutableListOf<AiMessage>()
                            while (i < messages.size && messages[i].role == AiRole.TOOL) {
                                results.add(messages[i])
                                i++
                            }
                            add(
                                buildJsonObject {
                                    put("role", "user")
                                    put(
                                        "content",
                                        buildJsonArray {
                                            for (res in results) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "tool_result")
                                                        put("tool_use_id", res.toolCallId.orEmpty())
                                                        put("content", res.content.orEmpty())
                                                    },
                                                )
                                            }
                                        },
                                    )
                                },
                            )
                        }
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
                                put("name", tool.name)
                                put("description", tool.description)
                                put("input_schema", tool.parametersSchema)
                            },
                        )
                    }
                },
            )
        }
    }

    private fun parseResponse(rawBody: String): AiResponse {
        val root = try {
            RafiqJson.parseToJsonElement(rawBody).jsonObject
        } catch (e: Exception) {
            throw AiException("invalid_response", "Could not parse Anthropic response")
        }
        val stopReason = root["stop_reason"]?.jsonPrimitive?.contentOrNull
        val contentBlocks = root["content"] as? JsonArray
            ?: throw AiException("invalid_response", "Anthropic returned no content blocks")

        val texts = mutableListOf<String>()
        val toolCalls = mutableListOf<AiToolCall>()

        contentBlocks.forEachIndexed { idx, el ->
            val obj = runCatching { el.jsonObject }.getOrNull() ?: return@forEachIndexed
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> obj["text"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?.let(texts::add)

                "tool_use" -> {
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "toolu_$idx"
                    val inputJson = obj["input"]?.toString()?.ifBlank { "{}" } ?: "{}"
                    toolCalls.add(AiToolCall(id = id, name = name, argumentsJson = inputJson))
                }
            }
        }

        return AiResponse(
            text = texts.joinToString("\n\n").takeIf { it.isNotBlank() },
            toolCalls = toolCalls,
            stopReason = stopReason,
        )
    }

    companion object {
        private const val TAG = "AnthropicLlmClient"
        const val ANTHROPIC_VERSION = "2023-06-01"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
