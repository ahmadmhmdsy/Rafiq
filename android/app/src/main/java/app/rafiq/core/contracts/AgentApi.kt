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
    suspend fun taskArtifacts(taskId: String): List<TaskArtifact> = emptyList()
    suspend fun taskFile(taskId: String, path: String): TaskFileContent =
        throw ApiException("not_found", "File viewer endpoint not implemented", 404)
    suspend fun taskFileBytes(taskId: String, path: String): ByteArray =
        throw ApiException("not_found", "Binary file endpoint not implemented", 404)
}
