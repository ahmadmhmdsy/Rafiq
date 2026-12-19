package app.rafiq.data

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.ApiException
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
 * Wraps an [AgentApi] so any [ApiException] with `code == "unauthorized"`
 * anywhere in the app notifies [onUnauthorized] before rethrowing.
 */
class UnauthorizedReportingAgentApi(
    private val delegate: AgentApi,
    private val onUnauthorized: () -> Unit,
) : AgentApi {

    private suspend inline fun <T> guard(block: () -> T): T {
        try {
            return block()
        } catch (e: ApiException) {
            if (e.code == UNAUTHORIZED_CODE) {
                onUnauthorized()
            }
            throw e
        }
    }

    override suspend fun health(baseUrl: String): String = guard {
        delegate.health(baseUrl)
    }

    override suspend fun pair(link: PairingLink, deviceName: String): PairResponse = guard {
        delegate.pair(link, deviceName)
    }

    override suspend fun tasks(state: TaskState?): List<Task> = guard {
        delegate.tasks(state)
    }

    override suspend fun task(id: String): Task = guard {
        delegate.task(id)
    }

    override suspend fun taskEvents(id: String, since: Long): List<Event> = guard {
        delegate.taskEvents(id, since)
    }

    override suspend fun startTask(request: NewTaskRequest): Task = guard {
        delegate.startTask(request)
    }

    override suspend fun sendToTask(taskId: String, text: String) = guard {
        delegate.sendToTask(taskId, text)
    }

    override suspend fun cancelTask(taskId: String): Task = guard {
        delegate.cancelTask(taskId)
    }

    override suspend fun markDone(taskId: String): Task = guard {
        delegate.markDone(taskId)
    }

    override suspend fun diff(taskId: String): TaskDiff = guard {
        delegate.diff(taskId)
    }

    override suspend fun approvals(pendingOnly: Boolean): List<Approval> = guard {
        delegate.approvals(pendingOnly)
    }

    override suspend fun decide(
        approvalId: String,
        decision: Decision,
        clientDecisionId: String,
    ): Approval = guard {
        delegate.decide(approvalId, decision, clientDecisionId)
    }

    override suspend fun chat(text: String, clientMsgId: String): String = guard {
        delegate.chat(text, clientMsgId)
    }

    override suspend fun chatHistory(before: String?, limit: Int): List<ChatMessage> = guard {
        delegate.chatHistory(before, limit)
    }

    override suspend fun eventsSince(seq: Long, limit: Int): List<Event> = guard {
        delegate.eventsSince(seq, limit)
    }

    override suspend fun agents(): List<AgentInfo> = guard {
        delegate.agents()
    }

    override suspend fun repos(): List<RepoInfo> = guard {
        delegate.repos()
    }

    override suspend fun devices(): List<Device> = guard {
        delegate.devices()
    }

    override suspend fun revokeDevice(id: String) = guard {
        delegate.revokeDevice(id)
    }

    override suspend fun pushConfig(): String = guard {
        delegate.pushConfig()
    }

    override suspend fun registerPush(registration: PushRegistration) = guard {
        delegate.registerPush(registration)
    }

    override suspend fun costs(days: Int): List<CostDay> = guard {
        delegate.costs(days)
    }

    override suspend fun taskArtifacts(taskId: String): List<TaskArtifact> = guard {
        delegate.taskArtifacts(taskId)
    }

    override suspend fun taskFile(taskId: String, path: String): TaskFileContent = guard {
        delegate.taskFile(taskId, path)
    }

    override suspend fun taskFileBytes(taskId: String, path: String): ByteArray = guard {
        delegate.taskFileBytes(taskId, path)
    }

    companion object {
        const val UNAUTHORIZED_CODE = "unauthorized"
    }
}
