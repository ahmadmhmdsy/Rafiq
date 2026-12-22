package app.rafiq.data.net

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.core.contracts.PairResponse
import app.rafiq.core.contracts.PairingLink
import app.rafiq.core.contracts.PushRegistration
import app.rafiq.core.contracts.RepoInfo
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskArtifact
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.core.contracts.TaskFileContent
import app.rafiq.core.contracts.TaskState

/**
 * Delegates each [AgentApi] call to [fake] when fake mode is active (debug builds only)
 * or to [real] otherwise. The fake provider is only invoked when fake mode is active.
 */
class RoutingAgentApi(
    private val useFakeServer: suspend () -> Boolean,
    private val fake: () -> AgentApi,
    private val real: AgentApi,
) : AgentApi {

    private suspend fun active(): AgentApi = if (useFakeServer()) fake() else real

    override suspend fun health(baseUrl: String): String = active().health(baseUrl)

    override suspend fun pair(link: PairingLink, deviceName: String): PairResponse =
        active().pair(link, deviceName)

    override suspend fun tasks(state: TaskState?): List<Task> = active().tasks(state)

    override suspend fun task(id: String): Task = active().task(id)

    override suspend fun taskEvents(id: String, since: Long): List<Event> =
        active().taskEvents(id, since)

    override suspend fun startTask(request: NewTaskRequest): Task = active().startTask(request)

    override suspend fun sendToTask(taskId: String, text: String) =
        active().sendToTask(taskId, text)

    override suspend fun cancelTask(taskId: String): Task = active().cancelTask(taskId)

    override suspend fun markDone(taskId: String): Task = active().markDone(taskId)

    override suspend fun diff(taskId: String): TaskDiff = active().diff(taskId)

    override suspend fun approvals(pendingOnly: Boolean): List<Approval> =
        active().approvals(pendingOnly)

    override suspend fun decide(
        approvalId: String,
        decision: Decision,
        clientDecisionId: String,
    ): Approval = active().decide(approvalId, decision, clientDecisionId)

    override suspend fun chat(text: String, clientMsgId: String): String =
        active().chat(text, clientMsgId)

    override suspend fun chatHistory(before: String?, limit: Int): List<ChatMessage> =
        active().chatHistory(before, limit)

    override suspend fun eventsSince(seq: Long, limit: Int): List<Event> =
        active().eventsSince(seq, limit)

    override suspend fun agents(): List<AgentInfo> = active().agents()

    override suspend fun repos(): List<RepoInfo> = active().repos()

    override suspend fun devices(): List<Device> = active().devices()

    override suspend fun revokeDevice(id: String) = active().revokeDevice(id)

    override suspend fun pushConfig(): String = active().pushConfig()

    override suspend fun registerPush(registration: PushRegistration) =
        active().registerPush(registration)

    override suspend fun costs(days: Int): List<CostDay> = active().costs(days)

    override suspend fun taskArtifacts(taskId: String): List<TaskArtifact> =
        active().taskArtifacts(taskId)

    override suspend fun taskFile(taskId: String, path: String): TaskFileContent =
        active().taskFile(taskId, path)

    override suspend fun taskFileBytes(taskId: String, path: String): ByteArray =
        active().taskFileBytes(taskId, path)
}
