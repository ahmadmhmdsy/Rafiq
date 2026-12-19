package app.rafiq.core.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class TaskState {
    @SerialName("working") WORKING,
    @SerialName("needs_you") NEEDS_YOU,
    @SerialName("blocked") BLOCKED,
    @SerialName("done") DONE,
    @SerialName("failed") FAILED,
    @SerialName("cancelled") CANCELLED,
}

@Serializable
enum class ApprovalKind {
    @SerialName("read") READ, @SerialName("edit") EDIT, @SerialName("delete") DELETE,
    @SerialName("move") MOVE, @SerialName("search") SEARCH, @SerialName("execute") EXECUTE,
    @SerialName("think") THINK, @SerialName("fetch") FETCH, @SerialName("other") OTHER,
}

@Serializable
enum class ApprovalState {
    @SerialName("pending") PENDING, @SerialName("approved") APPROVED,
    @SerialName("denied") DENIED, @SerialName("expired") EXPIRED,
}

@Serializable
enum class Decision { @SerialName("approve") APPROVE, @SerialName("deny") DENY }

@Serializable
enum class PushMode { @SerialName("ntfy") NTFY, @SerialName("telegram") TELEGRAM, @SerialName("none") NONE }

@Serializable
data class Task(
    val id: String,
    val title: String,
    val state: TaskState,
    val agent: String,
    val repo: String? = null,
    val branch: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("needs_you_reason") val needsYouReason: String? = null,
    val summary: String? = null,
    @SerialName("cost_usd") val costUsd: Double = 0.0,
    @SerialName("parent_task_id") val parentTaskId: String? = null,
    @SerialName("agent_role") val agentRole: String? = null,
)

@Serializable
enum class ArtifactKind {
    @SerialName("markdown") MARKDOWN,
    @SerialName("code") CODE,
    @SerialName("image") IMAGE,
    @SerialName("binary") BINARY,
}

@Serializable
data class TaskArtifact(
    val path: String,
    val title: String? = null,
    val kind: ArtifactKind = ArtifactKind.CODE,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    @SerialName("created_at") val createdAt: String? = null,
    val agent: String? = null,
)

@Serializable
data class TaskFileContent(
    val path: String,
    val kind: ArtifactKind = ArtifactKind.CODE,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    val content: String? = null,
    val truncated: Boolean = false,
)

@Serializable
data class Location(val path: String, val line: Int? = null)

@Serializable
data class Approval(
    val id: String,
    @SerialName("task_id") val taskId: String,
    val agent: String,
    val title: String,
    val kind: ApprovalKind = ApprovalKind.OTHER,
    @SerialName("raw_input") val rawInput: String? = null,
    val locations: List<Location> = emptyList(),
    val state: ApprovalState,
    @SerialName("created_at") val createdAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("decided_at") val decidedAt: String? = null,
    @SerialName("decided_by") val decidedBy: String? = null,
)

@Serializable
data class DecisionRequest(
    val decision: Decision,
    @SerialName("client_decision_id") val clientDecisionId: String,
)

@Serializable
data class ChatMessage(
    val id: String,
    val role: String, // "user" | "assistant"
    val text: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("task_id") val taskId: String? = null,
)

@Serializable
data class Event(
    val seq: Long,
    val id: String,
    val ts: String,
    val kind: String,
    @SerialName("task_id") val taskId: String? = null,
    val data: JsonObject,
)

object EventKinds {
    const val CHAT_DELTA = "chat.delta"
    const val CHAT_MESSAGE = "chat.message"
    const val TASK_CREATED = "task.created"
    const val TASK_UPDATED = "task.updated"
    const val TASK_OUTPUT = "task.output"
    const val TASK_TOOL_CALL = "task.tool_call"
    const val TASK_REPORT = "task.report"
    const val TASK_ARTIFACT = "task.artifact"
    const val APPROVAL_REQUESTED = "approval.requested"
    const val APPROVAL_RESOLVED = "approval.resolved"
    const val BRIEF_POSTED = "brief.posted"
    const val SERVER_NOTICE = "server.notice"
}

@Serializable
data class DiffFile(
    val path: String,
    val status: String, // added | modified | deleted | renamed
    val additions: Int,
    val deletions: Int,
    val patch: String,
)

@Serializable
data class TaskDiff(
    @SerialName("task_id") val taskId: String,
    val files: List<DiffFile>,
    val truncated: Boolean = false,
)

@Serializable data class AgentInfo(val id: String, val name: String, val available: Boolean)
@Serializable data class RepoInfo(val id: String, val path: String)

@Serializable
data class Device(
    val id: String,
    val name: String,
    val platform: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("push_mode") val pushMode: PushMode = PushMode.NONE,
)

@Serializable
data class PairRequest(
    val code: String,
    @SerialName("device_name") val deviceName: String,
    val platform: String = "android",
)

@Serializable
data class PairResponse(
    @SerialName("device_id") val deviceId: String,
    val token: String,
    @SerialName("server_id") val serverId: String,
    @SerialName("server_name") val serverName: String,
)

@Serializable
data class PushRegistration(
    val mode: PushMode,
    val endpoint: String? = null,
    val p256dh: String? = null,
    val auth: String? = null,
)

@Serializable
data class PushPayload(
    val v: Int = 1,
    val seq: Long,
    val kind: String,
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("approval_id") val approvalId: String? = null,
)

@Serializable
data class NewTaskRequest(val title: String, val prompt: String, val agent: String, val repo: String)

@Serializable
data class CostDay(
    val day: String,
    @SerialName("total_usd") val totalUsd: Double,
    val tasks: Map<String, Double> = emptyMap(),
)

/** Parsed from rafiq://pair?v=1&u=...&c=...&s=... */
data class PairingLink(val baseUrl: String, val code: String, val serverId: String)

class ApiException(val code: String, override val message: String, val httpStatus: Int) : Exception(message)
