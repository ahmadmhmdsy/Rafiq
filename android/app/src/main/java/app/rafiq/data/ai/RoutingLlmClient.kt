package app.rafiq.data.ai

import app.rafiq.data.net.CleartextPolicy
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiModelInfo
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiResponse
import app.rafiq.domain.ai.AiToolDefinition
import app.rafiq.domain.ai.LlmClient
import app.rafiq.domain.ai.LlmProviderKind
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class RoutingLlmClient(
    private val openAiCompat: LlmClient,
    private val anthropic: LlmClient,
    private val isDebug: Boolean,
) : LlmClient {

    override suspend fun complete(
        config: AiProviderConfig,
        systemPrompt: String,
        messages: List<AiMessage>,
        tools: List<AiToolDefinition>,
    ): AiResponse {
        validateConfig(config)
        return clientFor(config.providerKind).complete(config, systemPrompt, messages, tools)
    }

    override suspend fun testConnection(config: AiProviderConfig): Result<String> {
        val validationError = runCatching { validateConfig(config) }.exceptionOrNull()
        if (validationError != null) return Result.failure(validationError)
        return clientFor(config.providerKind).testConnection(config)
    }

    override suspend fun listModels(config: AiProviderConfig): Result<List<AiModelInfo>> {
        val validationError = runCatching { validateUrl(config) }.exceptionOrNull()
        if (validationError != null) return Result.failure(validationError)
        return clientFor(config.providerKind).listModels(config)
    }

    private fun clientFor(kind: LlmProviderKind): LlmClient = when (kind) {
        LlmProviderKind.OPENAI_COMPAT -> openAiCompat
        LlmProviderKind.ANTHROPIC -> anthropic
    }

    private fun validateConfig(config: AiProviderConfig) {
        validateUrl(config)
        if (config.model.isBlank()) {
            throw AiException("invalid_model", "Enter a model ID")
        }
    }

    private fun validateUrl(config: AiProviderConfig) {
        val parsedUrl = config.baseUrl.trim().toHttpUrlOrNull()
            ?: throw AiException("invalid_url", "Enter a valid http(s) base URL")
        if (!CleartextPolicy.isUrlAllowed(parsedUrl, isDebug)) {
            throw AiException(
                "cleartext_blocked",
                "HTTPS is required for provider URLs in release builds",
            )
        }
    }
}
