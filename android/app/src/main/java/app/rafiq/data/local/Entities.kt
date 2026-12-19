package app.rafiq.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import kotlinx.serialization.json.JsonObject

@Entity(
    tableName = "tasks",
    indices = [
        Index(value = ["state", "updatedAt"]),
        Index(value = ["parentTaskId"]),
    ],
)
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val state: TaskState,
    val agent: String,
    val repo: String? = null,
    val branch: String? = null,
    val createdAt: String,
    val updatedAt: String,
    val needsYouReason: String? = null,
    val summary: String? = null,
    val costUsd: Double = 0.0,
    val lastEventSeq: Long = 0L,
    val parentTaskId: String? = null,
    val agentRole: String? = null,
)

@Entity(
    tableName = "approvals",
    indices = [Index(value = ["state", "createdAt"]), Index(value = ["taskId"])],
)
data class ApprovalEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val agent: String,
    val title: String,
    val kind: ApprovalKind = ApprovalKind.OTHER,
    val rawInput: String? = null,
    val locationsJson: String = "[]",
    val state: ApprovalState,
    val createdAt: String,
    val expiresAt: String,
    val decidedAt: String? = null,
    val decidedBy: String? = null,
)

@Entity(
    tableName = "chat_messages",
    indices = [Index(value = ["createdAt"]), Index(value = ["pending"])],
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val role: String,
    val text: String,
    val createdAt: String,
    val taskId: String? = null,
    val pending: Boolean = false,
)

@Entity(
    tableName = "events",
    indices = [Index(value = ["taskId", "seq"])],
)
data class EventEntity(
    @PrimaryKey val seq: Long,
    val id: String,
    val ts: String,
    val kind: String,
    val taskId: String? = null,
    val dataJson: String,
)

class RafiqRoomConverters {
    @TypeConverter
    fun taskStateToString(state: TaskState): String = when (state) {
        TaskState.WORKING -> "working"
        TaskState.NEEDS_YOU -> "needs_you"
        TaskState.BLOCKED -> "blocked"
        TaskState.DONE -> "done"
        TaskState.FAILED -> "failed"
        TaskState.CANCELLED -> "cancelled"
    }

    @TypeConverter
    fun stringToTaskState(value: String): TaskState = when (value) {
        "working" -> TaskState.WORKING
        "needs_you" -> TaskState.NEEDS_YOU
        "blocked" -> TaskState.BLOCKED
        "done" -> TaskState.DONE
        "failed" -> TaskState.FAILED
        "cancelled" -> TaskState.CANCELLED
        else -> TaskState.WORKING
    }

    @TypeConverter
    fun approvalKindToString(kind: ApprovalKind): String = when (kind) {
        ApprovalKind.READ -> "read"
        ApprovalKind.EDIT -> "edit"
        ApprovalKind.DELETE -> "delete"
        ApprovalKind.MOVE -> "move"
        ApprovalKind.SEARCH -> "search"
        ApprovalKind.EXECUTE -> "execute"
        ApprovalKind.THINK -> "think"
        ApprovalKind.FETCH -> "fetch"
        ApprovalKind.OTHER -> "other"
    }

    @TypeConverter
    fun stringToApprovalKind(value: String): ApprovalKind = when (value) {
        "read" -> ApprovalKind.READ
        "edit" -> ApprovalKind.EDIT
        "delete" -> ApprovalKind.DELETE
        "move" -> ApprovalKind.MOVE
        "search" -> ApprovalKind.SEARCH
        "execute" -> ApprovalKind.EXECUTE
        "think" -> ApprovalKind.THINK
        "fetch" -> ApprovalKind.FETCH
        else -> ApprovalKind.OTHER
    }

    @TypeConverter
    fun approvalStateToString(state: ApprovalState): String = when (state) {
        ApprovalState.PENDING -> "pending"
        ApprovalState.APPROVED -> "approved"
        ApprovalState.DENIED -> "denied"
        ApprovalState.EXPIRED -> "expired"
    }

    @TypeConverter
    fun stringToApprovalState(value: String): ApprovalState = when (value) {
        "pending" -> ApprovalState.PENDING
        "approved" -> ApprovalState.APPROVED
        "denied" -> ApprovalState.DENIED
        "expired" -> ApprovalState.EXPIRED
        else -> ApprovalState.PENDING
    }
}

fun TaskEntity.toDomain(): Task = Task(
    id = id,
    title = title,
    state = state,
    agent = agent,
    repo = repo,
    branch = branch,
    createdAt = createdAt,
    updatedAt = updatedAt,
    needsYouReason = needsYouReason,
    summary = summary,
    costUsd = costUsd,
    parentTaskId = parentTaskId,
    agentRole = agentRole,
)

fun Task.toEntity(lastEventSeq: Long): TaskEntity = TaskEntity(
    id = id,
    title = title,
    state = state,
    agent = agent,
    repo = repo,
    branch = branch,
    createdAt = createdAt,
    updatedAt = updatedAt,
    needsYouReason = needsYouReason,
    summary = summary,
    costUsd = costUsd,
    lastEventSeq = lastEventSeq,
    parentTaskId = parentTaskId,
    agentRole = agentRole,
)

fun ApprovalEntity.toDomain(): Approval {
    val parsedLocations = runCatching {
        RafiqJson.decodeFromString<List<Location>>(locationsJson)
    }.getOrDefault(emptyList())
    return Approval(
        id = id,
        taskId = taskId,
        agent = agent,
        title = title,
        kind = kind,
        rawInput = rawInput,
        locations = parsedLocations,
        state = state,
        createdAt = createdAt,
        expiresAt = expiresAt,
        decidedAt = decidedAt,
        decidedBy = decidedBy,
    )
}

fun Approval.toEntity(): ApprovalEntity = ApprovalEntity(
    id = id,
    taskId = taskId,
    agent = agent,
    title = title,
    kind = kind,
    rawInput = rawInput,
    locationsJson = RafiqJson.encodeToString(locations),
    state = state,
    createdAt = createdAt,
    expiresAt = expiresAt,
    decidedAt = decidedAt,
    decidedBy = decidedBy,
)

fun ChatMessageEntity.toDomain(): ChatMessage = ChatMessage(
    id = id,
    role = role,
    text = text,
    createdAt = createdAt,
    taskId = taskId,
)

fun ChatMessage.toEntity(pending: Boolean = false): ChatMessageEntity = ChatMessageEntity(
    id = id,
    role = role,
    text = text,
    createdAt = createdAt,
    taskId = taskId,
    pending = pending,
)

fun EventEntity.toDomain(): Event {
    val parsedData = runCatching {
        RafiqJson.decodeFromString<JsonObject>(dataJson)
    }.getOrElse { JsonObject(emptyMap()) }
    return Event(
        seq = seq,
        id = id,
        ts = ts,
        kind = kind,
        taskId = taskId,
        data = parsedData,
    )
}

fun Event.toEntity(): EventEntity = EventEntity(
    seq = seq,
    id = id,
    ts = ts,
    kind = kind,
    taskId = taskId,
    dataJson = RafiqJson.encodeToString(data),
)
