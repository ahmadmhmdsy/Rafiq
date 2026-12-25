package app.rafiq

import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.PairResponse
import app.rafiq.core.contracts.PairingLink
import app.rafiq.core.contracts.PushPayload
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.net.HttpAgentApi
import app.rafiq.ui.screens.TaskTimelineMapper
import app.rafiq.ui.screens.TimelineItem
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app's half of the contract check (docs/blueprint/contracts.md, section 7). The server's half
 * is server/tests/test_contracts.py. Both read the same files in contracts/fixtures.
 *
 * If this fails, the app and the server disagree. Don't loosen the test: a contract change needs
 * the maintainer's agreement first.
 */
class ContractFixturesTest {

    // ---- What the app has beyond the contract. Nothing here is sent by the server. ----

    /** Extra fields on models that are in the contract. */
    private val appOnlyTaskFields = setOf("parent_task_id", "agent_role")

    /** Whole models that contracts.md doesn't have. */
    private val appOnlyModels = setOf("ArtifactKind", "TaskArtifact", "TaskFileContent")

    /** Event kinds that contracts.md doesn't have. */
    private val appOnlyEventKinds = setOf("task.artifact")

    // ---- One entry for each file: read it as the app does, then write back what was read. ----

    private val fixtures: Map<String, (String) -> JsonElement> = mapOf(
        "task.json" to { json -> readAndWrite<Task>(json, appOnlyTaskFields) },
        "approval.json" to { json -> readAndWrite<Approval>(json) },
        "event_task_output.json" to { json -> readAndWriteTaskOutput(json) },
        "event_approval_requested.json" to { json -> readAndWriteApprovalRequested(json) },
        "chat_message.json" to { json -> readAndWrite<ChatMessage>(json) },
        "pair_response.json" to { json -> readAndWrite<PairResponse>(json) },
        "task_diff.json" to { json -> readAndWrite<TaskDiff>(json) },
        "push_payload.json" to { json -> readAndWrite<PushPayload>(json) },
        "error.json" to { json -> readAndWriteError(json) },
    )

    @Test
    fun `every shared fixture has a check here`() {
        val task = requireNotNull(javaClass.classLoader?.getResource("task.json")) { "task.json is missing" }
        val folder = requireNotNull(File(task.toURI()).parentFile)
        val present = folder.listFiles().orEmpty().map { it.name }.filter { it.endsWith(".json") }.toSet()
        assertEquals(fixtures.keys, present)
    }

    @Test
    fun `the app reads every shared fixture and writes it back unchanged`() {
        for ((name, readAndWrite) in fixtures) {
            val json = readFixture(name)
            assertEquals(name, Json.parseToJsonElement(json), readAndWrite(json))
        }
    }

    @Test
    fun `renaming any field of a fixture is caught`() {
        for ((name, readAndWrite) in fixtures) {
            val original = Json.parseToJsonElement(readFixture(name))
            assertEquals("$name must pass before a field is renamed", original, readAndWrite(original.toString()))
            val renamedCopies = renameEachField(original)
            assertTrue("$name has no fields", renamedCopies.isNotEmpty())
            for ((field, renamed) in renamedCopies) {
                // Either the app refuses the copy or it writes back something else.
                val written = runCatching { readAndWrite(renamed.toString()) }.getOrNull()
                assertNotEquals("$name: renaming $field was not noticed", renamed, written)
            }
        }
    }

    @Test
    fun `everything the app adds to the contract is on the list above`() {
        val app = File("src/main/java/app/rafiq/core/contracts/ApiModels.kt").readText()
        val contract = File("../../docs/blueprint/contracts.md").readText()
            .substringAfter("// ApiModels.kt", missingDelimiterValue = "")
            .substringBefore("```")
        assertTrue("ApiModels.kt was not found in contracts.md", contract.isNotEmpty())

        val model = Regex("""\bclass (\w+)""")
        assertEquals(appOnlyModels, namesIn(app, model) - namesIn(contract, model))
        assertEquals("missing in the app", emptySet<String>(), namesIn(contract, model) - namesIn(app, model))

        val eventKind = Regex("""const val \w+ = "([^"]+)"""")
        assertEquals(appOnlyEventKinds, namesIn(app, eventKind) - namesIn(contract, eventKind))
        assertEquals("missing in the app", emptySet<String>(), namesIn(contract, eventKind) - namesIn(app, eventKind))
    }

    private fun readFixture(name: String): String {
        val stream = javaClass.classLoader?.getResourceAsStream(name)
        assertNotNull("contracts/fixtures/$name is missing", stream)
        return stream!!.bufferedReader().use { it.readText() }
    }

    /** Reads with the app's own settings. Writes every field, so one the app didn't fill shows up. */
    private inline fun <reified T> readAndWrite(json: String, appOnlyFields: Set<String> = emptySet()): JsonObject {
        val written = writeEverything.encodeToJsonElement(RafiqJson.decodeFromString<T>(json)).jsonObject
        for (field in appOnlyFields) {
            assertEquals("app-only field $field", JsonNull, written[field])
        }
        return JsonObject(written - appOnlyFields)
    }

    /** The app keeps an event's data as raw JSON, so the approval inside is read on its own. */
    private fun readAndWriteApprovalRequested(json: String): JsonObject {
        val event = readAndWrite<Event>(json)
        val approval = event.getValue("data").jsonObject.getValue("approval")
        val data = JsonObject(mapOf("approval" to readAndWrite<Approval>(approval.toString())))
        return JsonObject(event + ("data" to data))
    }

    /**
     * No model exists for this event's data: the task page reads the fields by name. Sent as two
     * halves, the message is only put together again when part_id, part and text are all understood.
     */
    private fun readAndWriteTaskOutput(json: String): JsonObject {
        val written = readAndWrite<Event>(json)
        val event = RafiqJson.decodeFromString<Event>(json)
        val text = event.data.getValue("text").jsonPrimitive.content
        val halves = listOf(text.take(text.length / 2), text.drop(text.length / 2)).mapIndexed { index, half ->
            event.copy(seq = event.seq + index, data = JsonObject(event.data + ("text" to JsonPrimitive(half))))
        }
        val message = TaskTimelineMapper.map(halves, emptyMap(), emptyList()).single() as TimelineItem.OutputMessage
        val data = buildJsonObject {
            put("part_id", event.data.getValue("part_id"))
            put("part", event.data.getValue("part"))
            put("text", message.markdown)
        }
        return JsonObject(written + ("data" to data))
    }

    /** The error model is private to HttpAgentApi, so a local server answers with the fixture. */
    private fun readAndWriteError(json: String): JsonObject {
        val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(410).setBody(json))
            server.start()
            val api = HttpAgentApi(sessionStore = NoSession, isDebug = true)
            val link = PairingLink(baseUrl = "http://127.0.0.1:${server.port}", code = "123456", serverId = "srv_1")
            val error = try {
                runBlocking { api.pair(link, "phone") }
                null
            } catch (e: ApiException) {
                e
            }
            requireNotNull(error) { "the app took an error answer for a success" }
            return buildJsonObject {
                put(
                    "error",
                    buildJsonObject {
                        put("code", error.code)
                        put("message", error.message)
                    },
                )
            }
        } finally {
            server.shutdown()
        }
    }

    /** One copy for each field at any depth, with only that field renamed. */
    private fun renameEachField(element: JsonElement, path: String = ""): List<Pair<String, JsonElement>> =
        when (element) {
            is JsonObject -> element.entries.flatMap { (key, value) ->
                val here = "$path/$key"
                val renamed = JsonObject(element.mapKeys { if (it.key == key) "${key}_x" else it.key })
                listOf(here to renamed) +
                    renameEachField(value, here).map { (field, copy) -> field to JsonObject(element + (key to copy)) }
            }
            is JsonArray -> element.flatMapIndexed { index, value ->
                renameEachField(value, "$path/$index").map { (field, copy) ->
                    field to JsonArray(element.toMutableList().also { it[index] = copy })
                }
            }
            else -> emptyList()
        }

    private fun namesIn(source: String, pattern: Regex): Set<String> =
        pattern.findAll(source).map { it.groupValues[1] }.toSet()

    private object NoSession : SessionStore {
        override suspend fun load(): Session? = null
        override suspend fun save(session: Session) = Unit
        override suspend fun clear() = Unit
    }

    private companion object {
        @OptIn(ExperimentalSerializationApi::class)
        val writeEverything = Json(RafiqJson) {
            encodeDefaults = true
            explicitNulls = true
        }
    }
}
