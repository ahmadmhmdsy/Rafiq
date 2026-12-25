package app.rafiq.data.fake

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.AgentInfo
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Decision
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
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
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.TaskFileUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

class FakeAgentApi(
    private val backend: FakeBackendState,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val log: RafiqLog = RafiqLog(),
) : AgentApi {

    private val streamScope = CoroutineScope(SupervisorJob() + dispatcher)

    private fun checkAuthorized(callName: String) {
        if (backend.isRevoked) {
            log.warn(TAG, "$callName -> 401 unauthorized")
            throw ApiException(
                code = "unauthorized",
                message = "Device token has been revoked",
                httpStatus = 401,
            )
        }
    }

    override suspend fun health(baseUrl: String): String = withContext(dispatcher) {
        checkAuthorized("health")
        log.info(TAG, "GET /health -> ${backend.serverId}")
        backend.serverId
    }

    override suspend fun pair(link: PairingLink, deviceName: String): PairResponse =
        withContext(dispatcher) {
            checkAuthorized("pair")
            if (link.serverId != backend.serverId) {
                log.warn(TAG, "POST /pair -> wrong serverId=${link.serverId}")
                throw ApiException(
                    code = "wrong_server",
                    message = "Server ID mismatch",
                    httpStatus = 400,
                )
            }
            if (link.code != FakeBackendState.VALID_PAIRING_CODE) {
                log.warn(TAG, "POST /pair -> rejected pairing code")
                throw ApiException(
                    code = "invalid_code",
                    message = "Pairing code already used or expired",
                    httpStatus = 401,
                )
            }
            val deviceId = "dev_${UUID.randomUUID().toString().take(8)}"
            val now = Instant.now().toString()
            backend.mutex.withLock {
                backend.devices.add(
                    Device(
                        id = deviceId,
                        name = deviceName,
                        platform = "android",
                        createdAt = now,
                        lastSeenAt = now,
                    ),
                )
            }
            log.info(TAG, "POST /pair -> deviceId=$deviceId serverId=${backend.serverId}")
            PairResponse(
                deviceId = deviceId,
                token = "fake_tok_${UUID.randomUUID().toString().take(12)}",
                serverId = backend.serverId,
                serverName = backend.serverName,
            )
        }

    override suspend fun tasks(state: TaskState?): List<Task> = withContext(dispatcher) {
        checkAuthorized("tasks")
        backend.mutex.withLock {
            if (state == null) backend.tasks.toList() else backend.tasks.filter { it.state == state }
        }
    }

    override suspend fun task(id: String): Task = withContext(dispatcher) {
        checkAuthorized("task")
        backend.mutex.withLock {
            backend.tasks.firstOrNull { it.id == id }
                ?: throw ApiException("not_found", "Task $id not found", 404)
        }
    }

    override suspend fun taskEvents(id: String, since: Long): List<Event> =
        withContext(dispatcher) {
            checkAuthorized("taskEvents")
            backend.mutex.withLock {
                backend.events.filter { it.taskId == id && it.seq > since }
            }
        }

    override suspend fun startTask(request: NewTaskRequest): Task = withContext(dispatcher) {
        checkAuthorized("startTask")
        // Mirror the server: agent and repo are ids from agents()/repos(), never paths.
        if (backend.agents.none { it.id == request.agent }) {
            throw ApiException("invalid", "Unknown agent '${request.agent}'.", 400)
        }
        if (backend.repos.none { it.id == request.repo }) {
            throw ApiException(
                "invalid",
                "Unknown repo '${request.repo}'. Only repos listed in config.yaml can be used.",
                400,
            )
        }
        val now = Instant.now().toString()
        val task = backend.mutex.withLock {
            val id = "task_${backend.tasks.size + 1}"
            val created = Task(
                id = id,
                title = request.title,
                state = TaskState.WORKING,
                agent = request.agent,
                repo = request.repo,
                branch = "main",
                createdAt = now,
                updatedAt = now,
            )
            backend.tasks.add(0, created)
            created
        }
        backend.emitEvent(
            kind = EventKinds.TASK_CREATED,
            taskId = task.id,
            data = RafiqJson.encodeToJsonElement(task).jsonObject,
        )
        log.info(TAG, "POST /tasks -> started ${task.id}")
        task
    }

    override suspend fun sendToTask(taskId: String, text: String) {
        withContext(dispatcher) {
            checkAuthorized("sendToTask")
            // Like the server: a message puts any task but a cancelled one back to work.
            val resumed = backend.mutex.withLock {
                val index = backend.tasks.indexOfFirst { it.id == taskId }
                if (index < 0) throw ApiException("not_found", "Task $taskId not found", 404)
                val task = backend.tasks[index]
                when (task.state) {
                    TaskState.WORKING -> null
                    TaskState.CANCELLED ->
                        throw ApiException("conflict", "This task was cancelled.", 409)
                    else -> task.copy(
                        state = TaskState.WORKING,
                        needsYouReason = null,
                        updatedAt = Instant.now().toString(),
                    ).also { backend.tasks[index] = it }
                }
            }
            if (resumed != null) {
                backend.emitEvent(
                    kind = EventKinds.TASK_UPDATED,
                    taskId = resumed.id,
                    data = RafiqJson.encodeToJsonElement(resumed).jsonObject,
                )
            }
            backend.emitEvent(
                kind = EventKinds.TASK_OUTPUT,
                taskId = taskId,
                data = buildJsonObject {
                    put("role", "user")
                    put("text", text)
                },
            )
            log.info(TAG, "POST /tasks/$taskId/send")
        }
    }

    override suspend fun cancelTask(taskId: String): Task = withContext(dispatcher) {
        checkAuthorized("cancelTask")
        val updated = backend.mutex.withLock {
            val index = backend.tasks.indexOfFirst { it.id == taskId }
            if (index < 0) throw ApiException("not_found", "Task $taskId not found", 404)
            val task = backend.tasks[index].copy(
                state = TaskState.CANCELLED,
                updatedAt = Instant.now().toString(),
            )
            backend.tasks[index] = task
            task
        }
        backend.emitEvent(
            kind = EventKinds.TASK_UPDATED,
            taskId = updated.id,
            data = RafiqJson.encodeToJsonElement(updated).jsonObject,
        )
        log.info(TAG, "POST /tasks/$taskId/cancel")
        updated
    }

    override suspend fun markDone(taskId: String): Task = withContext(dispatcher) {
        checkAuthorized("markDone")
        val updated = backend.mutex.withLock {
            val index = backend.tasks.indexOfFirst { it.id == taskId }
            if (index < 0) throw ApiException("not_found", "Task $taskId not found", 404)
            val task = backend.tasks[index].copy(
                state = TaskState.DONE,
                needsYouReason = null,
                updatedAt = Instant.now().toString(),
            )
            backend.tasks[index] = task
            task
        }
        backend.emitEvent(
            kind = EventKinds.TASK_UPDATED,
            taskId = updated.id,
            data = RafiqJson.encodeToJsonElement(updated).jsonObject,
        )
        log.info(TAG, "POST /tasks/$taskId/done")
        updated
    }

    override suspend fun diff(taskId: String): TaskDiff = withContext(dispatcher) {
        checkAuthorized("diff")
        backend.mutex.withLock {
            backend.diffs[taskId] ?: TaskDiff(taskId = taskId, files = emptyList())
        }
    }

    override suspend fun approvals(pendingOnly: Boolean): List<Approval> =
        withContext(dispatcher) {
            checkAuthorized("approvals")
            backend.mutex.withLock {
                if (pendingOnly) {
                    backend.approvals.filter { it.state == ApprovalState.PENDING }
                } else {
                    backend.approvals.toList()
                }
            }
        }

    override suspend fun decide(
        approvalId: String,
        decision: Decision,
        clientDecisionId: String,
    ): Approval = withContext(dispatcher) {
        checkAuthorized("decide")
        var movedTask: Task? = null
        val resolved = backend.mutex.withLock {
            backend.decisionCache[clientDecisionId]?.let { return@withLock it }

            val idx = backend.approvals.indexOfFirst { it.id == approvalId }
            if (idx < 0) throw ApiException("not_found", "Approval $approvalId not found", 404)

            val current = backend.approvals[idx]
            if (current.state != ApprovalState.PENDING) {
                throw ApiException("conflict", "Approval already resolved", 409)
            }

            val now = Instant.now().toString()
            val nextState = when (decision) {
                Decision.APPROVE -> ApprovalState.APPROVED
                Decision.DENY -> ApprovalState.DENIED
            }
            val updatedApproval = current.copy(
                state = nextState,
                decidedAt = now,
                decidedBy = "android_client",
            )
            backend.approvals[idx] = updatedApproval
            backend.decisionCache[clientDecisionId] = updatedApproval

            val taskIdx = backend.tasks.indexOfFirst { it.id == current.taskId }
            if (taskIdx >= 0) {
                val targetTask = backend.tasks[taskIdx]
                val nextTaskState = when (decision) {
                    Decision.APPROVE -> TaskState.WORKING
                    Decision.DENY -> TaskState.BLOCKED
                }
                val updatedTask = targetTask.copy(
                    state = nextTaskState,
                    needsYouReason = if (decision == Decision.APPROVE) null else "Action denied by user",
                    updatedAt = now,
                )
                backend.tasks[taskIdx] = updatedTask
                movedTask = updatedTask
            }
            updatedApproval
        }

        backend.emitEvent(
            kind = EventKinds.APPROVAL_RESOLVED,
            taskId = resolved.taskId,
            data = RafiqJson.encodeToJsonElement(resolved).jsonObject,
        )
        movedTask?.let { task ->
            backend.emitEvent(
                kind = EventKinds.TASK_UPDATED,
                taskId = task.id,
                data = RafiqJson.encodeToJsonElement(task).jsonObject,
            )
        }
        log.info(TAG, "POST /approvals/$approvalId/decide -> ${resolved.state}")
        resolved
    }

    override suspend fun chat(text: String, clientMsgId: String): String =
        withContext(dispatcher) {
            checkAuthorized("chat")
            val now = Instant.now().toString()
            val userMsgId = "msg_u_${clientMsgId.take(8)}"
            val replyId = "msg_a_${UUID.randomUUID().toString().take(8)}"
            backend.mutex.withLock {
                backend.chatMessages.add(
                    ChatMessage(
                        id = userMsgId,
                        role = "user",
                        text = text,
                        createdAt = now,
                    ),
                )
            }
            streamScope.launch {
                val replyText = "Coordinator received: \"$text\". Active tasks are running normally."
                val chunks = replyText.chunked(24)
                for (chunk in chunks) {
                    delay(40L)
                    backend.emitEvent(
                        kind = EventKinds.CHAT_DELTA,
                        taskId = null,
                        data = buildJsonObject {
                            put("message_id", replyId)
                            put("delta", chunk)
                        },
                    )
                }
                val replyMsg = ChatMessage(
                    id = replyId,
                    role = "assistant",
                    text = replyText,
                    createdAt = Instant.now().toString(),
                )
                backend.mutex.withLock {
                    backend.chatMessages.add(replyMsg)
                }
                backend.emitEvent(
                    kind = EventKinds.CHAT_MESSAGE,
                    taskId = null,
                    data = RafiqJson.encodeToJsonElement(replyMsg).jsonObject,
                )
            }
            log.info(TAG, "POST /chat -> $userMsgId")
            userMsgId
        }

    override suspend fun chatHistory(before: String?, limit: Int): List<ChatMessage> =
        withContext(dispatcher) {
            checkAuthorized("chatHistory")
            backend.mutex.withLock {
                val list = backend.chatMessages
                if (before == null) {
                    list.takeLast(limit)
                } else {
                    val idx = list.indexOfFirst { it.id == before }
                    if (idx <= 0) emptyList() else list.subList(0, idx).takeLast(limit)
                }
            }
        }

    override suspend fun eventsSince(seq: Long, limit: Int): List<Event> =
        withContext(dispatcher) {
            checkAuthorized("eventsSince")
            val result = backend.mutex.withLock {
                backend.events.filter { it.seq > seq }.take(limit)
            }
            log.info(TAG, "GET /events?since=$seq -> ${result.size} event(s)")
            result
        }

    override suspend fun agents(): List<AgentInfo> = withContext(dispatcher) {
        checkAuthorized("agents")
        backend.agents
    }

    override suspend fun repos(): List<RepoInfo> = withContext(dispatcher) {
        checkAuthorized("repos")
        backend.repos
    }

    override suspend fun devices(): List<Device> = withContext(dispatcher) {
        checkAuthorized("devices")
        backend.mutex.withLock { backend.devices.toList() }
    }

    override suspend fun revokeDevice(id: String) {
        withContext(dispatcher) {
            checkAuthorized("revokeDevice")
            backend.mutex.withLock {
                backend.devices.removeAll { it.id == id }
            }
            log.info(TAG, "DELETE /devices/$id")
        }
    }

    override suspend fun pushConfig(): String = withContext(dispatcher) {
        checkAuthorized("pushConfig")
        // Syntactically valid 87-character base64url uncompressed P-256 key so debug builds
        // without a real server can exercise the UnifiedPush registration path.
        FAKE_VAPID_PUBLIC_KEY
    }

    override suspend fun registerPush(registration: PushRegistration) {
        withContext(dispatcher) {
            checkAuthorized("registerPush")
            log.info(
                TAG,
                "PUT /devices/me/push -> mode=${registration.mode}, endpoint=${registration.endpoint != null}",
            )
        }
    }

    override suspend fun costs(days: Int): List<CostDay> = withContext(dispatcher) {
        checkAuthorized("costs")
        backend.costs.takeLast(days)
    }

    override suspend fun taskArtifacts(taskId: String): List<TaskArtifact> = withContext(dispatcher) {
        checkAuthorized("taskArtifacts")
        backend.mutex.withLock {
            val explicit = backend.artifacts[taskId].orEmpty()
            val childIds = backend.tasks.filter { it.parentTaskId == taskId }.map { it.id }
            val inherited = childIds.flatMap { backend.artifacts[it].orEmpty() }
            (explicit + inherited).distinctBy { it.path }
        }
    }

    override suspend fun taskFile(taskId: String, path: String): TaskFileContent =
        withContext(dispatcher) {
            checkAuthorized("taskFile")
            val safePath = TaskFileUtils.validateSafeRelativePath(path)
                ?: throw ApiException("invalid_path", "Invalid or unsafe file path", 400)
            backend.mutex.withLock {
                val artifact = findArtifactLocked(taskId, safePath)
                val text = findTextLocked(taskId, safePath)
                if (text != null) {
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    val truncated = bytes.size.toLong() > TaskFileUtils.MAX_TEXT_PREVIEW_BYTES
                    val previewText = if (truncated) {
                        String(bytes, 0, TaskFileUtils.MAX_TEXT_PREVIEW_BYTES.toInt(), Charsets.UTF_8)
                    } else {
                        text
                    }
                    return@withLock TaskFileContent(
                        path = safePath,
                        kind = artifact?.kind ?: TaskFileUtils.inferKind(safePath, artifact?.mimeType),
                        mimeType = artifact?.mimeType ?: TaskFileUtils.inferMimeType(safePath),
                        sizeBytes = bytes.size.toLong(),
                        content = previewText,
                        truncated = truncated,
                    )
                }

                val binary = findBinaryLocked(taskId, safePath)
                if (binary != null) {
                    return@withLock TaskFileContent(
                        path = safePath,
                        kind = artifact?.kind ?: TaskFileUtils.inferKind(safePath, artifact?.mimeType),
                        mimeType = artifact?.mimeType ?: TaskFileUtils.inferMimeType(safePath),
                        sizeBytes = binary.size.toLong(),
                        content = null,
                        truncated = false,
                    )
                }

                // Fallback: synthesize a readable file preview from a diff entry if one exists.
                val diffFile = backend.diffs[taskId]?.files?.firstOrNull { it.path == safePath }
                if (diffFile != null) {
                    val synthesized = diffFile.patch
                        .lineSequence()
                        .filterNot { it.startsWith("@@") || it.startsWith("-") }
                        .map { line -> if (line.startsWith("+")) line.drop(1) else line }
                        .joinToString("\n")
                    val bytes = synthesized.toByteArray(Charsets.UTF_8)
                    return@withLock TaskFileContent(
                        path = safePath,
                        kind = TaskFileUtils.inferKind(safePath),
                        mimeType = TaskFileUtils.inferMimeType(safePath),
                        sizeBytes = bytes.size.toLong(),
                        content = synthesized,
                        truncated = false,
                    )
                }

                throw ApiException("not_found", "File $safePath not found", 404)
            }
        }

    override suspend fun taskFileBytes(taskId: String, path: String): ByteArray =
        withContext(dispatcher) {
            checkAuthorized("taskFileBytes")
            val safePath = TaskFileUtils.validateSafeRelativePath(path)
                ?: throw ApiException("invalid_path", "Invalid or unsafe file path", 400)
            backend.mutex.withLock {
                val binary = findBinaryLocked(taskId, safePath)
                    ?: throw ApiException("not_found", "Binary file $safePath not found", 404)
                if (binary.size.toLong() > TaskFileUtils.MAX_IMAGE_PREVIEW_BYTES) {
                    throw ApiException("file_too_large", "File exceeds preview limit", 413)
                }
                binary
            }
        }

    private fun findArtifactLocked(taskId: String, path: String): TaskArtifact? {
        backend.artifacts[taskId]?.firstOrNull { it.path == path }?.let { return it }
        val childIds = backend.tasks.filter { it.parentTaskId == taskId }.map { it.id }
        for (childId in childIds) {
            backend.artifacts[childId]?.firstOrNull { it.path == path }?.let { return it }
        }
        return null
    }

    private fun findTextLocked(taskId: String, path: String): String? {
        backend.textFiles[taskId to path]?.let { return it }
        val childIds = backend.tasks.filter { it.parentTaskId == taskId }.map { it.id }
        for (childId in childIds) {
            backend.textFiles[childId to path]?.let { return it }
        }
        return null
    }

    private fun findBinaryLocked(taskId: String, path: String): ByteArray? {
        backend.binaryFiles[taskId to path]?.let { return it }
        val childIds = backend.tasks.filter { it.parentTaskId == taskId }.map { it.id }
        for (childId in childIds) {
            backend.binaryFiles[childId to path]?.let { return it }
        }
        return null
    }

    companion object {
        private const val TAG = "FakeAgentApi"

        // 87-character base64url value shaped like an uncompressed P-256 public key; lets the
        // debug fake server pass the UnifiedPush connector's VAPID validation.
        val FAKE_VAPID_PUBLIC_KEY: String = "B" + "A".repeat(86)
    }
}
