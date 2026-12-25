package app.rafiq.domain.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class LlmProviderKind {
    OPENAI_COMPAT,
    ANTHROPIC,
}

@Serializable
enum class ChatMode {
    COORDINATOR,
    ASSISTANT,
}

/** Presets name no model, because providers retire models. The user picks one from the provider's list. */
enum class AiProviderPreset(
    val id: String,
    val providerKind: LlmProviderKind,
    val defaultBaseUrl: String,
    val requiresApiKey: Boolean = true,
    val isDebugLocalOnly: Boolean = false,
) {
    OPENAI(
        id = "openai",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "https://api.openai.com/v1",
    ),
    OPENCODE_GO(
        id = "opencode_go",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "https://opencode.ai/inference/go/openai/v1",
    ),
    OPENROUTER(
        id = "openrouter",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "https://openrouter.ai/api/v1",
    ),
    ANTHROPIC(
        id = "anthropic",
        providerKind = LlmProviderKind.ANTHROPIC,
        defaultBaseUrl = "https://api.anthropic.com",
    ),
    OLLAMA(
        id = "ollama",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "http://10.0.2.2:11434/v1",
        requiresApiKey = false,
        isDebugLocalOnly = true,
    ),
    CUSTOM(
        id = "custom",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "",
        requiresApiKey = false,
    ),
    ;

    companion object {
        fun fromId(id: String?): AiProviderPreset =
            entries.firstOrNull { it.id == id } ?: OPENAI
    }
}

@Serializable
data class AiProviderConfig(
    val providerKind: LlmProviderKind = LlmProviderKind.OPENAI_COMPAT,
    val presetId: String = AiProviderPreset.OPENAI.id,
    val baseUrl: String = AiProviderPreset.OPENAI.defaultBaseUrl,
    val model: String = "",
    val apiKey: String = "",
    val defaultChatMode: ChatMode = ChatMode.COORDINATOR,
    val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
) {
    val isConfigured: Boolean
        get() {
            val preset = AiProviderPreset.fromId(presetId)
            val hasEndpoint = baseUrl.isNotBlank() && model.isNotBlank()
            val hasKeyIfNeeded = !preset.requiresApiKey || apiKey.isNotBlank()
            return hasEndpoint && hasKeyIfNeeded
        }

    companion object {
        const val DEFAULT_MAX_OUTPUT_TOKENS = 1024

        /**
         * Rafiq 0.9.0 left out of the saved text any value that equalled its default, and its default
         * model was this one. A saved provider without a model therefore means this model.
         */
        const val MODEL_LEFT_OUT_BY_0_9_0 = "gpt-4o-mini"
    }
}

enum class AiToolRisk {
    READ_ONLY,
    CONFIRM_ACTION,
    CONFIRM_APPROVAL,
}

data class AiToolDefinition(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject,
    val risk: AiToolRisk,
)

@Serializable
data class AiToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
)

enum class AiRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,
}

data class AiMessage(
    val role: AiRole,
    val content: String? = null,
    val toolCalls: List<AiToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
)

/** A model that the provider offers for the user's key. */
data class AiModelInfo(
    val id: String,
    val name: String = id,
)

data class AiResponse(
    val text: String?,
    val toolCalls: List<AiToolCall> = emptyList(),
    val stopReason: String? = null,
)

class AiException(
    val code: String,
    override val message: String,
    val httpStatus: Int? = null,
) : Exception(message)

interface AiProviderStore {
    val configFlow: Flow<AiProviderConfig?>
    suspend fun load(): AiProviderConfig?
    suspend fun save(config: AiProviderConfig)
    suspend fun setDefaultChatMode(mode: ChatMode)
    suspend fun clear()
}

interface LlmClient {
    suspend fun complete(
        config: AiProviderConfig,
        systemPrompt: String,
        messages: List<AiMessage>,
        tools: List<AiToolDefinition> = emptyList(),
    ): AiResponse

    suspend fun testConnection(config: AiProviderConfig): Result<String>

    /** The models that the provider offers now. The config needs no model for this. */
    suspend fun listModels(config: AiProviderConfig): Result<List<AiModelInfo>> =
        Result.failure(AiException("no_model_list", "This provider has no model list"))
}
