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

enum class AiProviderPreset(
    val id: String,
    val providerKind: LlmProviderKind,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean = true,
    val isDebugLocalOnly: Boolean = false,
) {
    OPENAI(
        id = "openai",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
    ),
    OPENCODE_GO(
        id = "opencode_go",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "https://opencode.ai/inference/openai/v1",
        defaultModel = "kimi-k3",
    ),
    OPENROUTER(
        id = "openrouter",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "anthropic/claude-sonnet-4",
    ),
    ANTHROPIC(
        id = "anthropic",
        providerKind = LlmProviderKind.ANTHROPIC,
        defaultBaseUrl = "https://api.anthropic.com",
        defaultModel = "claude-sonnet-4-20250514",
    ),
    OLLAMA(
        id = "ollama",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "http://10.0.2.2:11434/v1",
        defaultModel = "llama3.2",
        requiresApiKey = false,
        isDebugLocalOnly = true,
    ),
    CUSTOM(
        id = "custom",
        providerKind = LlmProviderKind.OPENAI_COMPAT,
        defaultBaseUrl = "",
        defaultModel = "",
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
    val model: String = AiProviderPreset.OPENAI.defaultModel,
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
}
