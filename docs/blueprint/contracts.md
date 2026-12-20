# Contracts — Rafiq v1

Frozen. Both sides (Python server, Android app) build against this file. Agents must not change
anything here, or under `server/rafiq/contracts/`, `contracts/fixtures/` or the Android
`core/contracts/` package, without Ahmad's explicit approval.

JSON is snake_case. Times are ISO-8601 UTC strings (`2026-12-17T06:48:13Z`). Ids are prefixed
ULIDs: `tsk_`, `apr_`, `evt_`, `msg_`, `dev_`.

## 1. REST API (`/v1`)

Every call except `GET /v1/health` and `POST /v1/pair` needs `Authorization: Bearer <device token>`.
Errors: HTTP status + `{"error": {"code": "<code>", "message": "<text>"}}`, codes
`unauthorized`, `not_found`, `conflict`, `expired`, `invalid`, `rate_limited`.

| Method | Path | Body → Response |
|---|---|---|
| GET | /v1/health | → `{status:"ok", version, server_id, server_name}` |
| POST | /v1/pair | `PairRequest` → `PairResponse` (one-time code, 10 min TTL) |
| GET | /v1/me | → `Device` |
| GET | /v1/devices | → `[Device]` |
| DELETE | /v1/devices/{id} | revoke → 204 |
| GET | /v1/push/config | → `{vapid_public_key}` |
| PUT | /v1/devices/me/push | `PushRegistration` → 204 |
| POST | /v1/chat | `ChatRequest` → 202 `{message_id}`; the reply arrives as `chat.delta` and `chat.message` events |
| GET | /v1/chat/messages?before=&limit=50 | → `[ChatMessage]` newest first |
| GET | /v1/tasks?state=&limit=100 | → `[Task]` newest first |
| POST | /v1/tasks | `NewTaskRequest` → `Task` (starts an agent without the coordinator) |
| GET | /v1/tasks/{id} | → `Task` |
| GET | /v1/tasks/{id}/events?since=0 | → `[Event]` for that task |
| POST | /v1/tasks/{id}/messages | `TextRequest` → 202 (follow-up prompt to the task's agent) |
| POST | /v1/tasks/{id}/cancel | → `Task` |
| POST | /v1/tasks/{id}/done | → `Task` (Ahmad marks it finished) |
| GET | /v1/tasks/{id}/diff | → `TaskDiff` (worktree vs base, 512 KB cap, `truncated`) |
| GET | /v1/approvals?state=pending | → `[Approval]` |
| POST | /v1/approvals/{id}/decision | `DecisionRequest` → `Approval`; 409 `conflict` if already decided, 410 `expired` |
| GET | /v1/events?since=0&limit=500 | → `[Event]` (catch-up after a push or reconnect) |
| WS | /v1/stream?since=0 | server → client `Event` frames; `{"kind":"ping"}` every 25 s |
| GET | /v1/agents | → `[AgentInfo]` |
| GET | /v1/repos | → `[RepoInfo]` |
| GET | /v1/costs?days=7 | → `[CostDay]` |

Decisions are idempotent per `client_decision_id`: the same id twice returns the same result.

## 2. Task states

| State | Meaning | Who moves it |
|---|---|---|
| working | Agent is running a prompt turn | server |
| needs_you | `needs_you_reason`: `approval` (a card is waiting) or `review` (turn ended with changes in the worktree) | server |
| blocked | Agent process missing, crashed or failed to start; reason in `needs_you_reason` | server |
| done | Turn ended with no changes, or Ahmad pressed Done | server or Ahmad |
| failed | Agent error or refusal | server |
| cancelled | Ahmad cancelled | Ahmad |

A follow-up message moves `needs_you`, `done` or `failed` back to `working`.

## 3. Events

Envelope: `{seq, id, ts, kind, task_id?, data}`. `seq` is a strictly increasing integer across the
whole server; clients store the last `seq` they handled and resume with `since=<seq>`.

| kind | data |
|---|---|
| chat.delta | `{message_id, delta}` (coordinator reply text, in order) |
| chat.message | `{message: ChatMessage}` (final, replaces deltas) |
| task.created | `{task: Task}` |
| task.updated | `{task: Task}` |
| task.output | `{part_id, part: "text" \| "thought" \| "plan", text}` (server joins agent chunks, at most 2 events per second per task) |
| task.tool_call | `{tool_call_id, title, kind: ApprovalKind, status: "pending" \| "in_progress" \| "completed" \| "failed"}` |
| task.report | `{summary}` (the agent's last message of the turn, 4000 chars max) |
| approval.requested | `{approval: Approval}` |
| approval.resolved | `{approval: Approval}` |
| brief.posted | `{message: ChatMessage}` (morning list) |
| server.notice | `{level: "info" \| "warn" \| "error", text}` |

Unknown kinds are ignored by clients (forward compatibility).

## 4. Approvals

- Every ACP `session/request_permission` from an agent becomes one `Approval` (state `pending`).
- Approve sends the agent's `allow_once` option; Deny sends `reject_once`. `allow_always` and
  `reject_always` are never chosen in v1.
- No decision within `approval_timeout_min` (default 30) → `expired`, and the agent gets `reject_once`.
- `raw_input` is the tool input as pretty JSON, cut to 4000 chars. `decided_by` is a device id,
  `telegram`, `timeout` or `server` (the server closed it: the task ended, the agent went away,
  or the server restarted while it was pending).

## 5. Pairing

1. On the PC: `rafiq pair` prints a QR code and the same text as a link:
   `rafiq://pair?v=1&u=<url-encoded base URL>&c=<code>&s=<server_id>`.
   Code: 20 random bytes, base32 without padding, single use, 10 min TTL, 5 wrong tries per
   minute → `rate_limited`.
2. The app reads the link (QR scan, or paste), calls `GET {u}/v1/health` and checks `server_id == s`.
3. The app calls `POST {u}/v1/pair` with the code and gets a device token: `rfq_` + 32 random bytes
   URL-safe base64. The server stores only its SHA-256.
4. The app keeps base URL, server id and token in `SessionStore` (encrypted with an Android
   Keystore key). Revoking the device on the server makes every call return 401; the app then
   shows "Pair again".

Base URL defaults: `https://<pc>.<tailnet>.ts.net` through `tailscale serve` (server binds
127.0.0.1:8787 only). Android emulator in development: `http://10.0.2.2:8787`, cleartext allowed in
debug builds only.

## 6. Push payload

Sent through UnifiedPush (ntfy) as an encrypted Web Push message. Ids only, never content:

```json
{"v": 1, "seq": 1042, "kind": "approval.requested", "task_id": "tsk_01J...", "approval_id": "apr_01J..."}
```

The app wakes, calls `GET /v1/events?since=<last seq>`, then shows the notification from what it
fetched. The Telegram alert bot (optional) shows the approval title and agent name, never `raw_input`.

## 7. Golden fixtures (`contracts/fixtures/`)

One JSON file per shape, used by tests on both sides: `task.json`, `approval.json`,
`event_task_output.json`, `event_approval_requested.json`, `chat_message.json`,
`pair_response.json`, `task_diff.json`, `push_payload.json`, `error.json`. The Python tests and the
Android unit tests both parse every file and re-serialize it to equal JSON.

## 8. Python models (`server/rafiq/contracts/models.py`)

```python
from enum import StrEnum
from typing import Any, Literal
from pydantic import BaseModel, Field


class TaskState(StrEnum):
    WORKING = "working"
    NEEDS_YOU = "needs_you"
    BLOCKED = "blocked"
    DONE = "done"
    FAILED = "failed"
    CANCELLED = "cancelled"


class ApprovalKind(StrEnum):  # ACP ToolKind values
    READ = "read"
    EDIT = "edit"
    DELETE = "delete"
    MOVE = "move"
    SEARCH = "search"
    EXECUTE = "execute"
    THINK = "think"
    FETCH = "fetch"
    OTHER = "other"


class ApprovalState(StrEnum):
    PENDING = "pending"
    APPROVED = "approved"
    DENIED = "denied"
    EXPIRED = "expired"


class PushMode(StrEnum):
    NTFY = "ntfy"
    TELEGRAM = "telegram"
    NONE = "none"


class Task(BaseModel):
    id: str
    title: str
    state: TaskState
    agent: str
    repo: str | None = None
    branch: str | None = None
    created_at: str
    updated_at: str
    needs_you_reason: str | None = None
    summary: str | None = None
    cost_usd: float = 0.0


class Location(BaseModel):
    path: str
    line: int | None = None


class Approval(BaseModel):
    id: str
    task_id: str
    agent: str
    title: str
    kind: ApprovalKind = ApprovalKind.OTHER
    raw_input: str | None = None
    locations: list[Location] = Field(default_factory=list)
    state: ApprovalState
    created_at: str
    expires_at: str
    decided_at: str | None = None
    decided_by: str | None = None


class DecisionRequest(BaseModel):
    decision: Literal["approve", "deny"]
    client_decision_id: str


class ChatMessage(BaseModel):
    id: str
    role: Literal["user", "assistant"]
    text: str
    created_at: str
    task_id: str | None = None


class Event(BaseModel):
    seq: int
    id: str
    ts: str
    kind: str
    task_id: str | None = None
    data: dict[str, Any]


class DiffFile(BaseModel):
    path: str
    status: Literal["added", "modified", "deleted", "renamed"]
    additions: int
    deletions: int
    patch: str


class TaskDiff(BaseModel):
    task_id: str
    files: list[DiffFile]
    truncated: bool = False


class AgentInfo(BaseModel):
    id: str
    name: str
    available: bool


class RepoInfo(BaseModel):
    id: str
    path: str


class Device(BaseModel):
    id: str
    name: str
    platform: str
    created_at: str
    last_seen_at: str | None = None
    push_mode: PushMode = PushMode.NONE


class PairRequest(BaseModel):
    code: str
    device_name: str
    platform: str = "android"


class PairResponse(BaseModel):
    device_id: str
    token: str
    server_id: str
    server_name: str


class PushRegistration(BaseModel):
    mode: PushMode
    endpoint: str | None = None
    p256dh: str | None = None
    auth: str | None = None


class PushPayload(BaseModel):
    v: int = 1
    seq: int
    kind: str
    task_id: str | None = None
    approval_id: str | None = None


class NewTaskRequest(BaseModel):
    title: str
    prompt: str
    agent: str
    repo: str


class ChatRequest(BaseModel):
    text: str
    client_msg_id: str


class TextRequest(BaseModel):
    text: str


class CostDay(BaseModel):
    day: str
    total_usd: float
    tasks: dict[str, float] = Field(default_factory=dict)


class ApiError(BaseModel):
    code: str
    message: str
```

## 9. Kotlin contracts (`app.rafiq.core.contracts`)

```kotlin
// ApiModels.kt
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
```

```kotlin
// AgentApi.kt — FakeAgentApi first, HttpAgentApi (OkHttp) in T04
package app.rafiq.core.contracts

interface AgentApi {
    suspend fun health(baseUrl: String): String // returns server_id
    suspend fun pair(link: PairingLink, deviceName: String): PairResponse
    suspend fun tasks(state: TaskState? = null): List<Task>
    suspend fun task(id: String): Task
    suspend fun taskEvents(id: String, since: Long = 0): List<Event>
    suspend fun startTask(request: NewTaskRequest): Task
    suspend fun sendToTask(taskId: String, text: String)
    suspend fun cancelTask(taskId: String): Task
    suspend fun markDone(taskId: String): Task
    suspend fun diff(taskId: String): TaskDiff
    suspend fun approvals(pendingOnly: Boolean = true): List<Approval>
    suspend fun decide(approvalId: String, decision: Decision, clientDecisionId: String): Approval
    suspend fun chat(text: String, clientMsgId: String): String // message_id
    suspend fun chatHistory(before: String? = null, limit: Int = 50): List<ChatMessage>
    suspend fun eventsSince(seq: Long, limit: Int = 500): List<Event>
    suspend fun agents(): List<AgentInfo>
    suspend fun repos(): List<RepoInfo>
    suspend fun devices(): List<Device>
    suspend fun revokeDevice(id: String)
    suspend fun pushConfig(): String // vapid_public_key
    suspend fun registerPush(registration: PushRegistration)
    suspend fun costs(days: Int = 7): List<CostDay>
}
```

```kotlin
// EventStream.kt — FakeEventStream first, OkHttp WebSocket in T04
package app.rafiq.core.contracts

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED, UNAUTHORIZED }

interface EventStream {
    val state: StateFlow<ConnState>
    val events: SharedFlow<Event>
    /** Connects (or reconnects with backoff 1s→30s) and replays everything after [sinceSeq]. */
    fun start(sinceSeq: Long)
    fun stop()
}
```

```kotlin
// SessionStore.kt — Keystore-encrypted DataStore
package app.rafiq.core.contracts

data class Session(
    val baseUrl: String,
    val serverId: String,
    val serverName: String,
    val deviceId: String,
    val token: String,
)

interface SessionStore {
    suspend fun load(): Session?
    suspend fun save(session: Session)
    suspend fun clear()
}
```

```kotlin
// PushController.kt — today: NoPushController (state Off). T10: UnifiedPush.
package app.rafiq.core.contracts

import kotlinx.coroutines.flow.StateFlow

sealed interface PushState {
    data object Off : PushState
    data object Registering : PushState
    data class Active(val mode: PushMode, val endpoint: String?) : PushState
    data class Failed(val reason: String) : PushState
}

interface PushController {
    val state: StateFlow<PushState>
    suspend fun use(mode: PushMode)
}
```

```kotlin
// PairingScanner.kt — today: unavailable (paste only). T11: CameraX + ZXing.
package app.rafiq.core.contracts

interface PairingScanner {
    val available: Boolean
    /** Opens the scanner and returns the scanned text, or null if cancelled. */
    suspend fun scan(): String?
}
```
