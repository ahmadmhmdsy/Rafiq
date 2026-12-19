package app.rafiq

import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.DecisionRequest
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.core.contracts.PairRequest
import app.rafiq.core.contracts.PairResponse
import app.rafiq.core.contracts.PushPayload
import app.rafiq.core.contracts.PushRegistration
import app.rafiq.core.contracts.RepoInfo
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.data.local.RafiqJson
import org.junit.Assert.assertNotNull
import org.junit.Test

class ContractFixturesTest {

    @Test
    fun `parses any present server json fixtures with contract classes`() {
        val fixtureParsers: Map<String, (String) -> Any> = mapOf(
            "task.json" to { json -> RafiqJson.decodeFromString<Task>(json) },
            "tasks.json" to { json -> RafiqJson.decodeFromString<List<Task>>(json) },
            "approval.json" to { json -> RafiqJson.decodeFromString<Approval>(json) },
            "approvals.json" to { json -> RafiqJson.decodeFromString<List<Approval>>(json) },
            "decision_request.json" to { json -> RafiqJson.decodeFromString<DecisionRequest>(json) },
            "chat_message.json" to { json -> RafiqJson.decodeFromString<ChatMessage>(json) },
            "chat_history.json" to { json -> RafiqJson.decodeFromString<List<ChatMessage>>(json) },
            "event.json" to { json -> RafiqJson.decodeFromString<Event>(json) },
            "events.json" to { json -> RafiqJson.decodeFromString<List<Event>>(json) },
            "task_diff.json" to { json -> RafiqJson.decodeFromString<TaskDiff>(json) },
            "agent_info.json" to { json ->
                decodeSingleOrList<AgentInfo>(json)
            },
            "repo_info.json" to { json ->
                decodeSingleOrList<RepoInfo>(json)
            },
            "device.json" to { json ->
                decodeSingleOrList<Device>(json)
            },
            "pair_request.json" to { json -> RafiqJson.decodeFromString<PairRequest>(json) },
            "pair_response.json" to { json -> RafiqJson.decodeFromString<PairResponse>(json) },
            "push_registration.json" to { json -> RafiqJson.decodeFromString<PushRegistration>(json) },
            "push_payload.json" to { json -> RafiqJson.decodeFromString<PushPayload>(json) },
            "new_task_request.json" to { json -> RafiqJson.decodeFromString<NewTaskRequest>(json) },
            "cost_day.json" to { json ->
                decodeSingleOrList<CostDay>(json)
            },
        )

        val classLoader = requireNotNull(javaClass.classLoader)
        for ((filename, parser) in fixtureParsers) {
            val stream = classLoader.getResourceAsStream("fixtures/$filename")
            if (stream == null) {
                // Skip missing fixture files until copied from the server repo.
                continue
            }
            val content = stream.bufferedReader().use { it.readText() }
            val parsed = parser(content)
            assertNotNull("Parsed fixture $filename should not be null", parsed)
        }
    }

    private inline fun <reified T : Any> decodeSingleOrList(json: String): Any {
        val trimmed = json.trimStart()
        return if (trimmed.startsWith("[")) {
            RafiqJson.decodeFromString<List<T>>(json)
        } else {
            RafiqJson.decodeFromString<T>(json)
        }
    }
}
