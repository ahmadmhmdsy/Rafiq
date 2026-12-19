package app.rafiq.data.fake

import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ArtifactKind
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.DiffFile
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.RepoInfo
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskArtifact
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.local.RafiqJson
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.temporal.ChronoUnit

class FakeBackendState {
    val mutex = Mutex()

    private val _liveEvents = MutableSharedFlow<Event>(extraBufferCapacity = 128)
    val liveEvents: SharedFlow<Event> = _liveEvents.asSharedFlow()

    val baseUrl = "http://127.0.0.1:7432"
    val serverId = "srv_fake"
    val serverName = "dev-workstation"

    @Volatile
    var isRevoked: Boolean = false

    @Volatile
    var disconnectIntervalMs: Long? = null

    val tasks = mutableListOf<Task>()
    val approvals = mutableListOf<Approval>()
    val decisionCache = mutableMapOf<String, Approval>()
    val chatMessages = mutableListOf<ChatMessage>()
    val events = mutableListOf<Event>()
    val diffs = mutableMapOf<String, TaskDiff>()
    val artifacts = mutableMapOf<String, MutableList<TaskArtifact>>()
    val textFiles = mutableMapOf<Pair<String, String>, String>()
    val binaryFiles = mutableMapOf<Pair<String, String>, ByteArray>()

    private var seqCounter = 0L

    val agents = listOf(
        AgentInfo(id = "claude-code", name = "Claude Code", available = true),
        AgentInfo(id = "dsh", name = "dsh", available = true),
    )

    val repos = listOf(
        RepoInfo(id = "repo_1", path = "~/projects/rafiq-server"),
        RepoInfo(id = "repo_2", path = "~/projects/rafiq-android"),
    )

    val devices = mutableListOf(
        Device(
            id = "dev_android_1",
            name = "Pixel 9",
            platform = "android",
            createdAt = "2026-12-16T18:00:00Z",
            lastSeenAt = "2026-12-17T09:15:00Z",
            pushMode = PushMode.NONE,
        ),
    )

    val costs = mutableListOf(
        CostDay(
            day = "2026-12-17",
            totalUsd = 0.69,
            tasks = mapOf("task_1" to 0.42, "task_2" to 0.18, "task_3" to 0.09),
        ),
    )

    init {
        seedDefaultSample()
    }

    fun seedDefaultSample() {
        isRevoked = false
        disconnectIntervalMs = null
        tasks.clear()
        approvals.clear()
        decisionCache.clear()
        chatMessages.clear()
        events.clear()
        diffs.clear()
        artifacts.clear()
        textFiles.clear()
        binaryFiles.clear()
        seqCounter = 0L

        val t1 = Task(
            id = "task_1",
            title = "Refactor auth middleware",
            state = TaskState.WORKING,
            agent = "claude-code",
            repo = "~/projects/rafiq-server",
            branch = "feat/token-refresh",
            createdAt = "2026-12-17T08:10:00Z",
            updatedAt = "2026-12-17T09:15:00Z",
            costUsd = 0.42,
        )
        val t2 = Task(
            id = "task_2",
            title = "Migrate PostgreSQL event table",
            state = TaskState.NEEDS_YOU,
            agent = "dsh",
            repo = "~/projects/rafiq-server",
            branch = "feat/events-v2",
            createdAt = "2026-12-17T08:40:00Z",
            updatedAt = "2026-12-17T09:12:00Z",
            needsYouReason = "Waiting for approval to run migration 004_events_seq.sql",
            costUsd = 0.18,
        )
        val t3 = Task(
            id = "task_3",
            title = "Add health check endpoint",
            state = TaskState.DONE,
            agent = "claude-code",
            repo = "~/projects/rafiq-server",
            branch = "main",
            createdAt = "2026-12-17T07:05:00Z",
            updatedAt = "2026-12-17T07:38:00Z",
            summary = "Implemented GET /healthz returning server_id and version.",
            costUsd = 0.09,
        )
        val appr1 = Approval(
            id = "appr_1",
            taskId = "task_2",
            agent = "dsh",
            title = "Run database migration 004_events_seq.sql",
            kind = ApprovalKind.EXECUTE,
            rawInput = "psql -d rafiq -f migrations/004_events_seq.sql",
            locations = listOf(Location(path = "migrations/004_events_seq.sql", line = 1)),
            state = ApprovalState.PENDING,
            createdAt = "2026-12-17T09:12:00Z",
            expiresAt = Instant.now().plus(30, ChronoUnit.MINUTES).toString(),
        )
        val msg1 = ChatMessage(
            id = "msg_1",
            role = "assistant",
            text = "Coordinator ready. 1 task is working and 1 approval is waiting for your decision.",
            createdAt = "2026-12-17T09:12:05Z",
        )

        tasks.addAll(listOf(t1, t2, t3))
        approvals.add(appr1)
        chatMessages.add(msg1)

        events.addAll(
            listOf(
                Event(
                    seq = 1L,
                    id = "evt_1",
                    ts = "2026-12-17T07:05:00Z",
                    kind = EventKinds.TASK_CREATED,
                    taskId = t3.id,
                    data = RafiqJson.encodeToJsonElement(t3).jsonObject,
                ),
                Event(
                    seq = 2L,
                    id = "evt_2",
                    ts = "2026-12-17T08:10:00Z",
                    kind = EventKinds.TASK_CREATED,
                    taskId = t1.id,
                    data = RafiqJson.encodeToJsonElement(t1).jsonObject,
                ),
                Event(
                    seq = 3L,
                    id = "evt_3",
                    ts = "2026-12-17T08:40:00Z",
                    kind = EventKinds.TASK_CREATED,
                    taskId = t2.id,
                    data = RafiqJson.encodeToJsonElement(t2).jsonObject,
                ),
                Event(
                    seq = 4L,
                    id = "evt_4",
                    ts = "2026-12-17T09:12:00Z",
                    kind = EventKinds.APPROVAL_REQUESTED,
                    taskId = t2.id,
                    data = RafiqJson.encodeToJsonElement(appr1).jsonObject,
                ),
                Event(
                    seq = 5L,
                    id = "evt_5",
                    ts = "2026-12-17T09:12:05Z",
                    kind = EventKinds.CHAT_MESSAGE,
                    taskId = null,
                    data = RafiqJson.encodeToJsonElement(msg1).jsonObject,
                ),
            ),
        )
        seqCounter = 5L

        diffs["task_1"] = TaskDiff(
            taskId = "task_1",
            files = listOf(
                DiffFile(
                    path = "internal/auth/middleware.go",
                    status = "modified",
                    additions = 12,
                    deletions = 4,
                    patch = "@@ -18,7 +18,15 @@\n-    return verifyStatic(token)\n+    claims, err := verifyRotatingToken(token)\n+    if err != nil {\n+        return ErrUnauthorized\n+    }\n+    return claims",
                ),
            ),
        )
        diffs["task_2"] = TaskDiff(
            taskId = "task_2",
            files = listOf(
                DiffFile(
                    path = "migrations/004_events_seq.sql",
                    status = "added",
                    additions = 6,
                    deletions = 0,
                    patch = "@@ -0,0 +1,6 @@\n+ALTER TABLE events ADD COLUMN seq BIGINT GENERATED ALWAYS AS IDENTITY;\n+CREATE UNIQUE INDEX idx_events_seq ON events(seq);",
                ),
            ),
        )
        diffs["task_3"] = TaskDiff(
            taskId = "task_3",
            files = listOf(
                DiffFile(
                    path = "internal/http/health.go",
                    status = "added",
                    additions = 14,
                    deletions = 0,
                    patch = "@@ -0,0 +1,14 @@\n+func handleHealth(w http.ResponseWriter, r *http.Request) {\n+    writeJSON(w, http.StatusOK, map[string]string{\"status\": \"ok\"})\n+}",
                ),
            ),
        )
    }

    suspend fun clearAll() {
        mutex.withLock {
            isRevoked = false
            disconnectIntervalMs = null
            tasks.clear()
            approvals.clear()
            decisionCache.clear()
            chatMessages.clear()
            events.clear()
            diffs.clear()
            artifacts.clear()
            textFiles.clear()
            binaryFiles.clear()
            seqCounter = 0L
        }
    }

    suspend fun upsertTaskAndEmit(task: Task, kind: String = EventKinds.TASK_CREATED): Event {
        mutex.withLock {
            val idx = tasks.indexOfFirst { it.id == task.id }
            if (idx >= 0) tasks[idx] = task else tasks.add(0, task)
        }
        return emitEvent(
            kind = kind,
            taskId = task.id,
            data = RafiqJson.encodeToJsonElement(task).jsonObject,
        )
    }

    suspend fun upsertApprovalAndEmit(
        approval: Approval,
        kind: String = EventKinds.APPROVAL_REQUESTED,
    ): Event {
        mutex.withLock {
            val idx = approvals.indexOfFirst { it.id == approval.id }
            if (idx >= 0) approvals[idx] = approval else approvals.add(approval)
        }
        return emitEvent(
            kind = kind,
            taskId = approval.taskId,
            data = RafiqJson.encodeToJsonElement(approval).jsonObject,
        )
    }

    suspend fun addChatAndEmit(message: ChatMessage): Event {
        mutex.withLock {
            chatMessages.add(message)
        }
        return emitEvent(
            kind = EventKinds.CHAT_MESSAGE,
            taskId = message.taskId,
            data = RafiqJson.encodeToJsonElement(message).jsonObject,
        )
    }

    suspend fun addArtifactAndEmit(
        taskId: String,
        artifact: TaskArtifact,
        textContent: String? = null,
        binaryContent: ByteArray? = null,
    ): Event {
        mutex.withLock {
            val list = artifacts.getOrPut(taskId) { mutableListOf() }
            list.removeAll { it.path == artifact.path }
            list.add(artifact)
            if (textContent != null) {
                textFiles[taskId to artifact.path] = textContent
            }
            if (binaryContent != null) {
                binaryFiles[taskId to artifact.path] = binaryContent
            }
        }
        return emitEvent(
            kind = EventKinds.TASK_ARTIFACT,
            taskId = taskId,
            data = RafiqJson.encodeToJsonElement(artifact).jsonObject,
        )
    }

    suspend fun emitEvent(kind: String, taskId: String?, data: JsonObject): Event {
        val event = mutex.withLock {
            seqCounter += 1
            val created = Event(
                seq = seqCounter,
                id = "evt_$seqCounter",
                ts = Instant.now().toString(),
                kind = kind,
                taskId = taskId,
                data = data,
            )
            events.add(created)
            created
        }
        _liveEvents.emit(event)
        return event
    }

    suspend fun latestSeq(): Long = mutex.withLock { seqCounter }

    suspend fun emitDuplicate(event: Event) {
        _liveEvents.emit(event)
    }

    companion object {
        const val VALID_PAIRING_CODE = "TESTCODE"
    }
}
