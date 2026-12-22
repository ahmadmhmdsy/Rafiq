package app.rafiq.data

import androidx.room.withTransaction
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.EventStream
import app.rafiq.core.contracts.PushPayload
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.local.EventDao
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.local.toDomain
import app.rafiq.data.local.toEntity
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

/** A global server notice (push endpoint gone, runner warning, ...) surfaced in the app. */
data class ServerNotice(
    val seq: Long,
    val id: String,
    val level: String,
    val text: String,
    val ts: String,
)

/** A refresh the user asked for could not run because the phone has no network. */
class OfflineException : IOException("The phone is offline")

class SyncRepository(
    private val database: RafiqDatabase,
    private val settingsRepository: SettingsRepository,
    private val agentApi: AgentApi,
    private val eventStream: EventStream,
    private val log: RafiqLog = RafiqLog(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onEventsApplied: (suspend (List<Event>) -> Unit)? = null,
    private val isOnline: suspend () -> Boolean = { true },
) {
    private val taskDao = database.taskDao()
    private val approvalDao = database.approvalDao()
    private val chatMessageDao = database.chatMessageDao()
    private val eventDao = database.eventDao()

    private val applyMutex = Mutex()
    private val refreshMutex = Mutex()
    private val streamScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var streamJob: Job? = null

    private val _streamingDeltas = MutableStateFlow<Map<String, String>>(emptyMap())
    val streamingDeltas: StateFlow<Map<String, String>> = _streamingDeltas.asStateFlow()

    private val _serverNotices = MutableStateFlow<List<ServerNotice>>(emptyList())
    val serverNotices: StateFlow<List<ServerNotice>> = _serverNotices.asStateFlow()

    /** Removes [ServerNotice]s up to and including [seq] once the UI has shown them. */
    suspend fun dismissServerNotice(seq: Long) {
        withContext(ioDispatcher) {
            applyMutex.withLock {
                _serverNotices.update { notices -> notices.filterNot { it.seq <= seq } }
            }
        }
    }

    /**
     * Applies the events newer than the persisted last seq and returns the sorted batch that was
     * actually applied (empty when everything was already applied). [onEventsApplied] is invoked
     * with the applied events that still warrant local notifications.
     */
    suspend fun apply(events: List<Event>): List<Event> {
        if (events.isEmpty()) return emptyList()
        return withContext<List<Event>>(ioDispatcher) {
            applyMutex.withLock {
                val currentLastSeq = settingsRepository.getLastSeq()
                val sortedBatch = events
                    .asSequence()
                    .filter { it.seq > currentLastSeq }
                    .sortedBy { it.seq }
                    .distinctBy { it.seq }
                    .toList()

                val skippedCount = events.size - sortedBatch.size
                if (skippedCount > 0) {
                    log.info(
                        TAG,
                        "Skipped $skippedCount duplicate/stale event(s) (lastSeq=$currentLastSeq)",
                    )
                }
                if (sortedBatch.isEmpty()) return@withLock emptyList()

                val nextDeltas = _streamingDeltas.value.toMutableMap()
                val nextNotices = _serverNotices.value.toMutableList()
                val noticeCountBefore = nextNotices.size

                database.withTransaction {
                    eventDao.insertAll(sortedBatch.map { it.toEntity() })

                    for (event in sortedBatch) {
                        when (event.kind) {
                            EventKinds.TASK_CREATED, EventKinds.TASK_UPDATED -> {
                                applyTaskEvent(event)
                            }

                            EventKinds.APPROVAL_REQUESTED, EventKinds.APPROVAL_RESOLVED -> {
                                applyApprovalEvent(event)
                            }

                            EventKinds.CHAT_MESSAGE -> {
                                applyChatMessageEvent(event, nextDeltas)
                            }

                            EventKinds.CHAT_DELTA -> {
                                applyChatDeltaEvent(event, nextDeltas)
                            }

                            EventKinds.BRIEF_POSTED -> {
                                applyBriefPostedEvent(event)
                            }

                            EventKinds.SERVER_NOTICE -> {
                                val text = event.data.string("text")?.trim()
                                if (!text.isNullOrEmpty()) {
                                    nextNotices.add(
                                        ServerNotice(
                                            seq = event.seq,
                                            id = event.id,
                                            level = event.data.string("level") ?: "info",
                                            text = text,
                                            ts = event.ts,
                                        ),
                                    )
                                }
                            }

                            else -> {
                                // Stored in EventEntity; otherwise ignored.
                            }
                        }
                    }

                    eventDao.trimToLatest(EventDao.MAX_EVENT_ROWS)
                }

                _streamingDeltas.value = nextDeltas.toMap()
                if (nextNotices.size > noticeCountBefore) {
                    while (nextNotices.size > MAX_SERVER_NOTICES) {
                        nextNotices.removeAt(0)
                    }
                    _serverNotices.value = nextNotices.sortedBy { it.seq }
                }
                val newLastSeq = sortedBatch.last().seq
                settingsRepository.setLastSeq(newLastSeq)
                log.info(
                    TAG,
                    "Applied ${sortedBatch.size} event(s): seq ${sortedBatch.first().seq}..$newLastSeq",
                )
                val notifiableEvents = filterStaleApprovalRequests(sortedBatch)
                if (onEventsApplied != null && notifiableEvents.isNotEmpty()) {
                    try {
                        onEventsApplied.invoke(notifiableEvents)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        log.warn(
                            TAG,
                            "onEventsApplied failed: ${t::class.simpleName}: ${t.message ?: ""}",
                        )
                    }
                }
                sortedBatch
            }
        }
    }

    /**
     * A stale approval.requested carrying an approval the local database already resolved must
     * not look like a fresh pending approval to the notifier. Drop it here (and log the event)
     * before handing the batch to [onEventsApplied]; the notifier also checks the DB before
     * posting as a second line of defence.
     */
    private suspend fun filterStaleApprovalRequests(batch: List<Event>): List<Event> {
        if (batch.none { it.kind == EventKinds.APPROVAL_REQUESTED }) return batch
        val resolvedInBatch = batch.asSequence()
            .filter { it.kind == EventKinds.APPROVAL_RESOLVED }
            .mapNotNull { approvalIdFrom(it) }
            .toSet()
        return batch.filter { event ->
            if (event.kind != EventKinds.APPROVAL_REQUESTED) return@filter true
            val approvalId = approvalIdFrom(event) ?: return@filter true
            if (approvalId in resolvedInBatch) return@filter true
            val state = try {
                approvalDao.getById(approvalId)?.state
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                log.warn(TAG, "approval_state_lookup_failed approval_id=$approvalId error=${t::class.simpleName}")
                null
            }
            if (state != null && state != ApprovalState.PENDING) {
                log.info(TAG, "notify_skip_resolved approval_id=$approvalId")
                false
            } else {
                true
            }
        }
    }

    private fun approvalIdFrom(event: Event): String? {
        val payload = unwrapPayload(event.data, "approval")
        return payload.string("id") ?: payload.string("approval_id")
    }

    suspend fun addPendingChatMessage(message: ChatMessage) {
        withContext(ioDispatcher) {
            applyMutex.withLock {
                database.withTransaction {
                    chatMessageDao.upsert(message.toEntity(pending = true))
                }
            }
        }
    }

    suspend fun markPendingChatAccepted(pendingId: String, serverMessageId: String) {
        withContext(ioDispatcher) {
            applyMutex.withLock {
                database.withTransaction {
                    val existing = chatMessageDao.getPendingMessages()
                        .firstOrNull { it.id == pendingId } ?: return@withTransaction
                    if (pendingId != serverMessageId) {
                        chatMessageDao.deleteById(pendingId)
                    }
                    chatMessageDao.upsert(
                        existing.copy(
                            id = serverMessageId,
                            pending = false,
                        ),
                    )
                }
            }
        }
    }

    suspend fun upsertApproval(approval: Approval) {
        withContext(ioDispatcher) {
            applyMutex.withLock {
                database.withTransaction {
                    approvalDao.upsert(approval.toEntity())
                }
            }
        }
    }

    suspend fun upsertChatMessages(messages: List<ChatMessage>) {
        if (messages.isEmpty()) return
        withContext(ioDispatcher) {
            applyMutex.withLock {
                database.withTransaction {
                    val pendingIds = chatMessageDao.getPendingIds().toSet()
                    val briefIds = chatMessageDao.getByIds(messages.map { it.id })
                        .filter { it.role == ROLE_BRIEF }
                        .mapTo(mutableSetOf()) { it.id }
                    val filtered = messages
                        .filter { it.id !in pendingIds }
                        .map { message ->
                            val entity = message.toEntity(pending = false)
                            // The server stores the morning brief as a normal assistant message;
                            // chat history reloads must not downgrade the local brief card.
                            if (entity.id in briefIds && entity.role == "assistant") {
                                entity.copy(role = ROLE_BRIEF)
                            } else {
                                entity
                            }
                        }
                    if (filtered.isNotEmpty()) {
                        chatMessageDao.upsertAll(filtered)
                    }
                }
            }
        }
    }

    suspend fun clearCacheForReset() {
        withContext(ioDispatcher) {
            stop()
            applyMutex.withLock {
                database.withTransaction {
                    taskDao.clear()
                    approvalDao.clear()
                    chatMessageDao.clear()
                    eventDao.clear()
                }
                _streamingDeltas.value = emptyMap()
                _serverNotices.value = emptyList()
                settingsRepository.setLastSeq(0L)
                log.info(TAG, "Cleared Room cache and reset lastSeq=0")
            }
        }
    }

    /**
     * Refreshes once. Offline, the fetch is skipped quietly; pass [failWhenOffline] when the user
     * asked for the refresh, so they learn that nothing was fetched ([OfflineException]).
     */
    suspend fun refresh(failWhenOffline: Boolean = false) {
        syncEventsAndStartStream(foreground = false, failWhenOffline = failWhenOffline)
    }

    suspend fun refreshOrStartStream() {
        syncEventsAndStartStream(foreground = true)
    }

    /**
     * Pulls the eventsSince backlog, then subscribes to the live stream. The live collector is
     * always restored, even when the pull fails (and in foreground mode the error is swallowed),
     * so one transient I/O failure cannot silently stop live updates. [refresh] still rethrows the
     * failure so pull-to-refresh can show it.
     */
    private suspend fun syncEventsAndStartStream(foreground: Boolean, failWhenOffline: Boolean = false) {
        withContext(ioDispatcher) {
            refreshMutex.withLock {
                streamJob?.cancel()

                var since = settingsRepository.getLastSeq()
                val startLabel = if (foreground) "Starting foreground sync" else "Starting sync refresh"
                log.info(TAG, startLabel + " from lastSeq=" + since)
                var failure: Throwable? = null
                if (!isOnline()) {
                    log.info(TAG, "sync_skip_events_offline lastSeq=" + since)
                    if (failWhenOffline) failure = OfflineException()
                } else {
                    try {
                        if (serverHistoryChanged(since)) {
                            log.warn(TAG, "sync_server_restored lastSeq=" + since + "; reloading everything")
                            clearCacheForReset()
                            since = 0L
                        }
                        while (true) {
                            val batch = agentApi.eventsSince(since)
                            if (batch.isEmpty()) break
                            apply(batch)
                            val updatedSeq = settingsRepository.getLastSeq()
                            if (updatedSeq <= since || batch.size < DEFAULT_EVENTS_PAGE_SIZE) break
                            since = updatedSeq
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: ApiException) {
                        failure = e
                        if (e.httpStatus == 401 || e.code == "unauthorized") {
                            log.warn(
                                TAG,
                                if (foreground) "Foreground sync unauthorized (401)" else "Sync refresh unauthorized (401)",
                            )
                        } else {
                            log.warn(
                                TAG,
                                (if (foreground) "Foreground" else "Sync refresh") +
                                    " eventsSince failed (" + e.code + "); starting stream",
                            )
                        }
                    } catch (t: Throwable) {
                        failure = t
                        log.warn(
                            TAG,
                            (if (foreground) "Foreground" else "Sync refresh") +
                                " eventsSince unreachable (" + t::class.simpleName + "); starting stream",
                        )
                    }
                }

                val resumeFrom = settingsRepository.getLastSeq()
                streamJob = streamScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    eventStream.events.collect { event ->
                        apply(listOf(event))
                    }
                }
                eventStream.start(resumeFrom)
                log.info(TAG, "Subscribed to EventStream at seq=" + resumeFrom)
                if (failure != null && !foreground) throw failure
            }
        }
    }

    /**
     * True when the server no longer has the event this phone applied last: its database was
     * restored from an older backup, so its numbering went back and new events would look old here.
     */
    private suspend fun serverHistoryChanged(lastSeq: Long): Boolean {
        if (lastSeq <= 0L) return false
        val local = eventDao.getBySeq(lastSeq) ?: return false
        val remote = agentApi.eventsSince(lastSeq - 1L, limit = 1).firstOrNull()
        return remote?.seq != lastSeq || remote.id != local.id
    }

    /**
     * True when the event a push names is stored here under the same seq. A push with an old seq
     * but a different event means the server was restored from a backup and must not be ignored.
     */
    suspend fun hasPushedEvent(payload: PushPayload): Boolean = withContext(ioDispatcher) {
        val local = eventDao.getBySeq(payload.seq) ?: return@withContext false
        val approvalId = payload.approvalId
        local.kind == payload.kind && local.taskId == payload.taskId &&
            (approvalId == null || local.dataJson.contains(approvalId))
    }

    suspend fun awaitLastAppliedSeq(): Long = withContext(ioDispatcher) {
        applyMutex.withLock {
            settingsRepository.getLastSeq()
        }
    }

    fun stop() {
        streamJob?.cancel()
        streamJob = null
        eventStream.stop()
        log.info(TAG, "Stopped EventStream")
    }

    private suspend fun applyTaskEvent(event: Event) {
        val payload = unwrapPayload(event.data, "task")
        val fullTask = decodeOrNull<Task>(payload)
        if (fullTask != null) {
            val existing = taskDao.getById(fullTask.id)
            if (existing == null || fullTask.updatedAt >= existing.updatedAt) {
                taskDao.upsert(fullTask.toEntity(lastEventSeq = event.seq))
            } else {
                taskDao.upsert(existing.copy(lastEventSeq = maxOf(existing.lastEventSeq, event.seq)))
            }
            return
        }

        val taskId = payload.string("id") ?: event.taskId ?: return
        val existing = taskDao.getById(taskId)?.toDomain() ?: return
        val incomingUpdatedAt = payload.string("updated_at") ?: event.ts
        if (incomingUpdatedAt < existing.updatedAt) {
            taskDao.upsert(existing.toEntity(lastEventSeq = event.seq))
            return
        }

        val merged = existing.copy(
            title = payload.string("title") ?: existing.title,
            state = payload["state"]?.let { decodeOrNull<TaskState>(it) } ?: existing.state,
            agent = payload.string("agent") ?: existing.agent,
            repo = if (payload.containsKey("repo")) payload.string("repo") else existing.repo,
            branch = if (payload.containsKey("branch")) payload.string("branch") else existing.branch,
            updatedAt = incomingUpdatedAt,
            needsYouReason = if (payload.containsKey("needs_you_reason")) {
                payload.string("needs_you_reason")
            } else {
                existing.needsYouReason
            },
            summary = if (payload.containsKey("summary")) payload.string("summary") else existing.summary,
            costUsd = payload["cost_usd"]?.jsonPrimitive?.doubleOrNull ?: existing.costUsd,
            parentTaskId = if (payload.containsKey("parent_task_id")) {
                payload.string("parent_task_id")
            } else {
                existing.parentTaskId
            },
            agentRole = if (payload.containsKey("agent_role")) {
                payload.string("agent_role")
            } else {
                existing.agentRole
            },
        )
        taskDao.upsert(merged.toEntity(lastEventSeq = event.seq))
    }

    private suspend fun applyApprovalEvent(event: Event) {
        val payload = unwrapPayload(event.data, "approval")
        val fullApproval = decodeOrNull<Approval>(payload)
        val isRequest = event.kind == EventKinds.APPROVAL_REQUESTED
        if (fullApproval != null) {
            val existing = approvalDao.getById(fullApproval.id)
            if (isRequest && existing != null && existing.state != ApprovalState.PENDING) {
                // Never let a stale request resurrect an approval that is already resolved locally.
                log.info(TAG, "Ignored stale approval request approval_id=" + fullApproval.id)
                return
            }
            approvalDao.upsert(fullApproval.toEntity())
            return
        }

        val approvalId = payload.string("id") ?: payload.string("approval_id") ?: return
        val existing = approvalDao.getById(approvalId)?.toDomain() ?: return
        if (isRequest && existing.state != ApprovalState.PENDING) {
            log.info(TAG, "Ignored stale approval request approval_id=" + approvalId)
            return
        }
        val merged = existing.copy(
            title = payload.string("title") ?: existing.title,
            kind = payload["kind"]?.let { decodeOrNull<ApprovalKind>(it) } ?: existing.kind,
            rawInput = if (payload.containsKey("raw_input")) {
                payload.string("raw_input")
            } else {
                existing.rawInput
            },
            locations = payload["locations"]?.let { decodeOrNull<List<Location>>(it) }
                ?: existing.locations,
            state = payload["state"]?.let { decodeOrNull<ApprovalState>(it) } ?: existing.state,
            decidedAt = if (payload.containsKey("decided_at")) {
                payload.string("decided_at")
            } else {
                existing.decidedAt
            },
            decidedBy = if (payload.containsKey("decided_by")) {
                payload.string("decided_by")
            } else {
                existing.decidedBy
            },
        )
        approvalDao.upsert(merged.toEntity())
    }

    private suspend fun applyChatMessageEvent(
        event: Event,
        deltas: MutableMap<String, String>,
    ) {
        val payload = unwrapPayload(event.data, "message")
        val msg = decodeOrNull<ChatMessage>(payload) ?: return
        val clientMsgId = payload.string("client_msg_id")

        val pendingList = chatMessageDao.getPendingMessages()
        val matchToClear = pendingList.firstOrNull { it.id == msg.id }
            ?: clientMsgId?.let { cid -> pendingList.firstOrNull { it.id == cid } }
            ?: pendingList.firstOrNull { it.role == msg.role && it.role == "user" && it.text == msg.text }

        if (matchToClear != null) {
            chatMessageDao.deleteById(matchToClear.id)
        }

        chatMessageDao.upsert(msg.toEntity(pending = false))

        deltas.remove(msg.id)
        clientMsgId?.let { deltas.remove(it) }
        payload.string("message_id")?.let { deltas.remove(it) }
    }

    private fun applyChatDeltaEvent(
        event: Event,
        deltas: MutableMap<String, String>,
    ) {
        val messageId = event.data.string("message_id")
            ?: event.data.string("id")
            ?: return
        val delta = event.data.string("delta")
            ?: event.data.string("text")
            ?: return
        deltas[messageId] = (deltas[messageId] ?: "") + delta
    }

    private suspend fun applyBriefPostedEvent(event: Event) {
        // contracts.md section 3: brief.posted carries {message: ChatMessage}. Older AI Studio
        // fixtures used a "brief" wrapper or flat fields, so keep those as fallbacks.
        val payload = (event.data["message"] as? JsonObject)
            ?: (event.data["brief"] as? JsonObject)
            ?: event.data
        val text = payload.string("markdown")
            ?: payload.string("text")
            ?: (payload["message"] as? JsonPrimitive)?.contentOrNull
            ?: payload.string("summary")
            ?: payload.string("body")
            ?: return
        if (text.isBlank()) return

        val createdAt = payload.string("created_at")
            ?: payload.string("date")?.let { date ->
                if (date.length == 10) "${date}T08:00:00Z" else date
            }
            ?: event.ts

        val briefId = payload.string("id") ?: "brief_${event.id}"
        val taskId = payload.string("task_id") ?: event.taskId

        chatMessageDao.upsert(
            ChatMessage(
                id = briefId,
                role = ROLE_BRIEF,
                text = text,
                createdAt = createdAt,
                taskId = taskId,
            ).toEntity(pending = false),
        )
    }

    private fun unwrapPayload(data: JsonObject, key: String): JsonObject {
        val nested = data[key]
        return if (nested is JsonObject) nested else data
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private inline fun <reified T> decodeOrNull(element: JsonElement): T? =
        runCatching { RafiqJson.decodeFromJsonElement<T>(element) }.getOrNull()

    companion object {
        private const val TAG = "SyncRepository"
        private const val DEFAULT_EVENTS_PAGE_SIZE = 500
        private const val MAX_SERVER_NOTICES = 20
        const val ROLE_BRIEF = "brief"
    }
}
