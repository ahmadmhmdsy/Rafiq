package app.rafiq

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.rafiq.data.ai.AnthropicLlmClient
import app.rafiq.data.ai.AssistantHistory
import app.rafiq.data.ai.KeystoreAiProviderStore
import app.rafiq.data.ai.OpenAiCompatLlmClient
import app.rafiq.data.ai.RoutingLlmClient
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.schedule.TaskScheduler
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiModelInfo
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderPreset
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.AiResponse
import app.rafiq.domain.ai.AiRole
import app.rafiq.domain.ai.AiToolCall
import app.rafiq.domain.ai.AiToolDefinition
import app.rafiq.domain.ai.ChatMode
import app.rafiq.domain.ai.LlmClient
import app.rafiq.ui.screens.AiProviderSettingsScreen
import app.rafiq.ui.screens.AiProviderSettingsViewModel
import app.rafiq.ui.screens.ModelListStatus
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The answers below follow the shapes in each provider's API documentation, read on 2026-12-25. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiModelListTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val server = MockWebServer()
    private val openAi = OpenAiCompatLlmClient(isDebug = true)
    private val anthropic = AnthropicLlmClient(isDebug = true)
    private val router = RoutingLlmClient(openAi, anthropic, isDebug = true)

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.shutdown()

    private fun config(preset: AiProviderPreset, path: String = "/v1") = AiProviderConfig(
        providerKind = preset.providerKind,
        presetId = preset.id,
        baseUrl = "http://127.0.0.1:${server.port}$path",
        apiKey = "test-key",
    )

    private fun answer(body: String, status: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))

    @Test
    fun `the OpenAI list needs no model and shows the newest first`() = runBlocking {
        answer("""{"object":"list","data":[{"id":"old","created":100},{"id":"new","created":200},{"object":"model"}]}""")

        val models = router.listModels(config(AiProviderPreset.OPENAI)).getOrThrow()

        assertEquals(listOf("new", "old"), models.map { it.id })
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
    }

    @Test
    fun `the Anthropic list sends its own headers and shows display names`() = runBlocking {
        answer(
            """{"data":[{"type":"model","id":"model-a","display_name":"Model A","created_at":"2026-01-02T00:00:00Z"}],
               "has_more":false}""",
        )

        val models = router.listModels(config(AiProviderPreset.ANTHROPIC, path = "")).getOrThrow()

        assertEquals(listOf(AiModelInfo("model-a", "Model A")), models)
        val request = server.takeRequest()
        assertEquals("/v1/models?limit=1000", request.path)
        assertEquals("test-key", request.getHeader("x-api-key"))
        assertEquals(AnthropicLlmClient.ANTHROPIC_VERSION, request.getHeader("anthropic-version"))
    }

    @Test
    fun `each preset reads the list that belongs to its plan`() {
        fun url(preset: AiProviderPreset, base: String = preset.defaultBaseUrl) =
            openAi.buildModelsUrl(AiProviderConfig(presetId = preset.id, baseUrl = base))

        assertEquals("https://opencode.ai/inference/go/v1/models", url(AiProviderPreset.OPENCODE_GO))
        assertEquals(
            "https://opencode.ai/inference/v1/models",
            url(AiProviderPreset.OPENCODE_GO, "https://opencode.ai/inference/openai/v1/"),
        )
        assertEquals(
            "https://openrouter.ai/api/v1/models?supported_parameters=tools",
            url(AiProviderPreset.OPENROUTER),
        )
        assertEquals("http://10.0.2.2:11434/v1/models", url(AiProviderPreset.OLLAMA))
        assertEquals("https://a.example/v1/models", url(AiProviderPreset.CUSTOM, "https://a.example/v1/chat/completions"))
    }

    @Test
    fun `an unknown model is told apart from a wrong address and a bad key`() = runBlocking {
        val unknown = listOf(
            404 to """{"error":{"message":"The model `x` does not exist or you do not have access to it.","code":"model_not_found"}}""",
            404 to """{"type":"error","error":{"type":"not_found_error","message":"model: x"}}""",
            400 to """{"error":{"message":"x is not a valid model ID","code":400}}""",
            404 to """{"error":{"message":"No endpoints found for x.","code":404}}""",
            404 to """{"error":{"message":"model \"x\" not found, try pulling it first"}}""",
            410 to """{"error":{"message":"Deprecated"}}""",
        )
        val other = listOf(
            404 to "<html>Not found</html>",
            404 to """{"error":{"message":"No endpoints found that support tool use."}}""",
            400 to """{"error":{"message":"This model's maximum context length is 8192 tokens."}}""",
            401 to """{"error":{"message":"Invalid API key"}}""",
        )
        suspend fun codeFor(status: Int, body: String): String {
            answer(body, status)
            val failure = openAi.testConnection(config(AiProviderPreset.OPENAI).copy(model = "x")).exceptionOrNull()
            return (failure as AiException).code
        }
        unknown.forEach { (status, body) -> assertEquals(body, "unknown_model", codeFor(status, body)) }
        other.forEach { (status, body) -> assertFalse(body, codeFor(status, body) == "unknown_model") }
    }

    @Test
    fun `only OpenAI itself gets the new name of the output limit`() = runBlocking {
        val ok = """{"choices":[{"message":{"role":"assistant","content":"OK"}}]}"""
        suspend fun keysFor(preset: AiProviderPreset): Set<String> {
            answer(ok)
            openAi.testConnection(config(preset).copy(model = "x")).getOrThrow()
            return RafiqJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject.keys
        }
        val openAiKeys = keysFor(AiProviderPreset.OPENAI)
        assertTrue("max_completion_tokens" in openAiKeys && "max_tokens" !in openAiKeys)
        val otherKeys = keysFor(AiProviderPreset.OPENROUTER)
        assertTrue("max_tokens" in otherKeys && "max_completion_tokens" !in otherKeys)
    }

    @Test
    fun `cancelling ends a call that gets no answer`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = launch(Dispatchers.IO) {
            openAi.complete(
                config(AiProviderPreset.OPENAI).copy(model = "x"),
                "",
                listOf(AiMessage(AiRole.USER, "hi")),
                emptyList(),
            )
        }
        server.takeRequest()
        withTimeout(5_000L) { call.cancelAndJoin() }
    }

    @Test
    fun `a model saved by 0_9_0 is kept and no preset names one`() {
        // 0.9.0 left out every value that equalled its default, this model included.
        val saved = KeystoreAiProviderStore.decodeSaved("""{"apiKey":"test-key"}""")
        assertEquals("gpt-4o-mini", saved.model)
        assertTrue(saved.isConfigured)

        val chosen = AiProviderConfig(model = "chosen", apiKey = "test-key")
        assertEquals(chosen, KeystoreAiProviderStore.decodeSaved(RafiqJson.encodeToString(chosen)))
        assertEquals("", AiProviderConfig().model)
    }

    @Test
    fun `history keeps every call with its result wherever it is cut`() {
        val rows = mutableListOf<AssistantMessageEntity>()
        fun add(role: String, text: String?, callId: String? = null, args: String? = null) {
            rows += AssistantMessageEntity(
                id = "r${rows.size}",
                role = role,
                text = text,
                toolCallId = callId,
                toolArgsJson = args,
                toolStatus = callId?.let { AssistantToolStatus.DONE },
                createdAtEpochMs = rows.size.toLong(),
            )
        }
        repeat(20) { turn ->
            add(AssistantMessageRole.USER, "Question $turn")
            // The same id every time, as a provider without ids of its own would give.
            add(AssistantMessageRole.ASSISTANT, null, args = RafiqJson.encodeToString(listOf(AiToolCall("call_0", "list_tasks", "{}"))))
            add(AssistantMessageRole.TOOL, "result $turn", callId = "call_0")
        }
        (1..rows.size).forEach { size ->
            val messages = AssistantHistory.toMessages(rows, maxRows = size)
            assertEquals(AiRole.USER, messages.first().role)
            assertEquals("result 19", messages.last().content)
            messages.chunked(3).forEachIndexed { index, (user, request, result) ->
                val turn = 20 - messages.size / 3 + index
                assertEquals("Question $turn", user.content)
                assertEquals("call_0", request.toolCalls.single().id)
                assertEquals("result $turn", result.content)
            }
        }
    }

    @Test
    fun `the user picks a model from the list and it is remembered for that provider`() {
        val store = MemoryStore()
        val llm = ListLlm(Result.success(listOf(AiModelInfo("model-a", "Model A"), AiModelInfo("model-b"))))
        val vm = AiProviderSettingsViewModel(store, llm, NoScheduler)
        composeTestRule.setContent { RafiqTheme { AiProviderSettingsScreen(viewModel = vm, onBack = {}) } }

        composeTestRule.runOnIdle {
            vm.selectPreset(AiProviderPreset.ANTHROPIC)
            assertFalse("no list without a key", vm.uiState.value.canLoadModels)
            vm.onApiKeyChange("test-key")
            vm.onModelChange("retired-model")
        }
        composeTestRule.onNodeWithTag("ai_provider_choose_model_button").performScrollTo().performClick()
        waitForTag("ai_model_model-b")
        composeTestRule.onNodeWithTag("ai_provider_model_unknown").assertExists()
        composeTestRule.onNodeWithTag("ai_model_model-b").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        assertEquals("model-b", vm.uiState.value.model)
        assertFalse(vm.uiState.value.isModelUnknown)
        composeTestRule.runOnIdle { vm.save() }
        waitUntil { store.saved.value?.model == "model-b" }

        composeTestRule.runOnIdle { vm.selectPreset(AiProviderPreset.OPENROUTER) }
        composeTestRule.runOnIdle { assertEquals("", vm.uiState.value.model) }
        composeTestRule.runOnIdle { vm.selectPreset(AiProviderPreset.ANTHROPIC) }
        composeTestRule.runOnIdle { assertEquals("model-b", vm.uiState.value.model) }
    }

    @Test
    fun `a list that can't be loaded explains itself and leaves the typed model alone`() {
        val llm = ListLlm(Result.failure(AiException("unauthorized", "Invalid API key", 401)))
        val vm = AiProviderSettingsViewModel(MemoryStore(), llm, NoScheduler)
        composeTestRule.setContent { RafiqTheme { AiProviderSettingsScreen(viewModel = vm, onBack = {}) } }
        composeTestRule.runOnIdle {
            vm.onApiKeyChange("test-key")
            vm.onModelChange("typed-model")
        }
        composeTestRule.onNodeWithTag("ai_provider_choose_model_button").performScrollTo().performClick()
        waitForTag("ai_model_picker_error")
        composeTestRule.runOnIdle {
            assertTrue(vm.uiState.value.modelList is ModelListStatus.Failure)
            assertEquals("typed-model", vm.uiState.value.model)
            assertTrue(vm.uiState.value.canSave)
        }
    }

    private fun waitForTag(tag: String) = waitUntil {
        composeTestRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitUntil(condition: () -> Boolean) = composeTestRule.waitUntil(timeoutMillis = 5_000L) {
        ShadowLooper.idleMainLooper()
        condition()
    }

    private class ListLlm(private val models: Result<List<AiModelInfo>>) : LlmClient {
        override suspend fun complete(
            config: AiProviderConfig,
            systemPrompt: String,
            messages: List<AiMessage>,
            tools: List<AiToolDefinition>,
        ): AiResponse = AiResponse(text = "OK")

        override suspend fun testConnection(config: AiProviderConfig) = Result.success("OK")
        override suspend fun listModels(config: AiProviderConfig) = models
    }

    private class MemoryStore : AiProviderStore {
        val saved = MutableStateFlow<AiProviderConfig?>(null)
        override val configFlow: Flow<AiProviderConfig?> = saved
        override suspend fun load(): AiProviderConfig? = saved.value
        override suspend fun save(config: AiProviderConfig) {
            saved.value = config
        }
        override suspend fun setDefaultChatMode(mode: ChatMode) = Unit
        override suspend fun clear() {
            saved.value = null
        }
    }

    private object NoScheduler : TaskScheduler {
        override fun observeAll(): Flow<List<ScheduledTaskEntity>> = flowOf(emptyList())
        override suspend fun listAll(): List<ScheduledTaskEntity> = emptyList()
        override suspend fun schedule(title: String, prompt: String, agent: String, repo: String, runAtEpochMs: Long) =
            error("not used")
        override suspend fun cancel(id: String): ScheduledTaskEntity? = null
    }
}
