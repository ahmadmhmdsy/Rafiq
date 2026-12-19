package app.rafiq.ui.screens

import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ArtifactKind
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.TaskFileUtils
import app.rafiq.ui.components.parseApprovalKindOrOther
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

enum class PlanStepStatus {
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    CANCELLED,
}

data class PlanStep(
    val title: String,
    val status: PlanStepStatus,
)

enum class ToolCallStatus {
    RUNNING,
    DONE,
    FAILED,
    PENDING,
}

sealed interface TimelineItem {
    val key: String

    data class OutputMessage(
        override val key: String,
        val seq: Long,
        val role: String,
        val markdown: String,
        val ts: String,
    ) : TimelineItem

    data class ThinkingBlock(
        override val key: String,
        val seq: Long,
        val text: String,
        val ts: String,
    ) : TimelineItem

    data class PlanChecklist(
        override val key: String,
        val seq: Long,
        val steps: List<PlanStep>,
        val ts: String,
    ) : TimelineItem

    data class ToolCallRow(
        override val key: String,
        val seq: Long,
        val kind: ApprovalKind,
        val title: String,
        val status: ToolCallStatus,
        val detail: String?,
        val ts: String,
    ) : TimelineItem

    data class ApprovalCard(
        override val key: String,
        val seq: Long,
        val approvalId: String,
        val approval: Approval,
        val ts: String,
    ) : TimelineItem

    data class ReportCard(
        override val key: String,
        val seq: Long,
        val title: String?,
        val markdown: String,
        val ts: String,
    ) : TimelineItem

    data class StatusMilestone(
        override val key: String,
        val seq: Long,
        val isCreated: Boolean,
        val state: TaskState?,
        val note: String?,
        val ts: String,
    ) : TimelineItem

    data class ArtifactChip(
        override val key: String,
        val seq: Long,
        val path: String,
        val title: String?,
        val kind: ArtifactKind,
        val mimeType: String?,
        val sizeBytes: Long,
        val agent: String?,
        val ts: String,
    ) : TimelineItem

    data class PendingReply(
        override val key: String,
        val text: String,
        val ts: String,
    ) : TimelineItem
}

object TaskTimelineMapper {

    fun map(
        events: List<Event>,
        approvalsById: Map<String, Approval>,
        pendingReplies: List<TimelineItem.PendingReply>,
    ): List<TimelineItem> {
        val items = mutableListOf<TimelineItem>()
        val emittedApprovalIds = mutableSetOf<String>()

        for (event in events) {
            when (event.kind) {
                EventKinds.TASK_OUTPUT -> mapTaskOutput(event, items)
                EventKinds.TASK_TOOL_CALL -> mapToolCall(event, items)
                EventKinds.TASK_REPORT -> mapReport(event, items)
                EventKinds.TASK_ARTIFACT -> mapArtifact(event, items)
                EventKinds.APPROVAL_REQUESTED,
                EventKinds.APPROVAL_RESOLVED -> mapApproval(event, approvalsById, emittedApprovalIds, items)
                EventKinds.TASK_CREATED -> {
                    val task = decodeTaskPayload(event.data)
                    items.add(
                        TimelineItem.StatusMilestone(
                            key = "evt_${event.seq}_created",
                            seq = event.seq,
                            isCreated = true,
                            state = task?.state ?: TaskState.WORKING,
                            note = null,
                            ts = event.ts,
                        ),
                    )
                }
                EventKinds.TASK_UPDATED -> {
                    val task = decodeTaskPayload(event.data)
                    val state = task?.state ?: event.data["state"]?.let {
                        runCatching { RafiqJson.decodeFromJsonElement<TaskState>(it) }.getOrNull()
                    }
                    val note = task?.needsYouReason ?: task?.summary
                        ?: event.data.str("needs_you_reason")
                        ?: event.data.str("summary")
                    items.add(
                        TimelineItem.StatusMilestone(
                            key = "evt_${event.seq}_updated",
                            seq = event.seq,
                            isCreated = false,
                            state = state,
                            note = note,
                            ts = event.ts,
                        ),
                    )
                }
                EventKinds.BRIEF_POSTED, EventKinds.SERVER_NOTICE -> {
                    val text = event.data.str("markdown")
                        ?: event.data.str("text")
                        ?: event.data.str("message")
                    if (!text.isNullOrBlank()) {
                        items.add(
                            TimelineItem.OutputMessage(
                                key = "evt_${event.seq}_notice",
                                seq = event.seq,
                                role = "assistant",
                                markdown = text,
                                ts = event.ts,
                            ),
                        )
                    }
                }
            }
        }

        items.addAll(pendingReplies)
        return items
    }

    private fun mapTaskOutput(event: Event, out: MutableList<TimelineItem>) {
        val data = event.data
        val role = data.str("role") ?: "assistant"

        val parts = data["parts"] as? JsonArray
        if (parts != null && parts.isNotEmpty()) {
            parts.forEachIndexed { idx, element ->
                val obj = element as? JsonObject ?: return@forEachIndexed
                val partType = (obj.str("type") ?: obj.str("kind") ?: "text").lowercase()
                val key = "evt_${event.seq}_part_$idx"
                when (partType) {
                    "thought", "thinking" -> {
                        val thought = obj.str("text") ?: obj.str("thought") ?: obj.str("content")
                        if (!thought.isNullOrBlank()) {
                            out.add(TimelineItem.ThinkingBlock(key, event.seq, thought, event.ts))
                        }
                    }

                    "plan" -> {
                        val steps = parsePlanSteps(obj["steps"] ?: obj["items"] ?: obj["plan"])
                        if (steps.isNotEmpty()) {
                            out.add(TimelineItem.PlanChecklist(key, event.seq, steps, event.ts))
                        }
                    }

                    "tool_call", "tool" -> {
                        val kind = parseApprovalKindOrOther(obj.str("tool_kind") ?: obj.str("kind"))
                        val title = obj.str("title")
                            ?: obj.str("name")
                            ?: obj.str("command")
                            ?: obj.str("path")
                            ?: "Tool call"
                        val status = parseToolStatus(obj.str("status"))
                        val detail = obj.str("raw_input") ?: obj.str("output") ?: obj.str("path")
                        out.add(
                            TimelineItem.ToolCallRow(
                                key = key,
                                seq = event.seq,
                                kind = kind,
                                title = title,
                                status = status,
                                detail = detail,
                                ts = event.ts,
                            ),
                        )
                    }

                    else -> {
                        val text = obj.str("markdown") ?: obj.str("text") ?: obj.str("content")
                        if (!text.isNullOrBlank()) {
                            out.add(
                                TimelineItem.OutputMessage(
                                    key = key,
                                    seq = event.seq,
                                    role = obj.str("role") ?: role,
                                    markdown = text,
                                    ts = event.ts,
                                ),
                            )
                        }
                    }
                }
            }
            return
        }

        // Flat task.output fields
        val thought = data.str("thought") ?: data.str("thinking")
        if (!thought.isNullOrBlank()) {
            out.add(
                TimelineItem.ThinkingBlock(
                    key = "evt_${event.seq}_thought",
                    seq = event.seq,
                    text = thought,
                    ts = event.ts,
                ),
            )
        }

        val planSteps = parsePlanSteps(data["plan"] ?: data["steps"])
        if (planSteps.isNotEmpty()) {
            out.add(
                TimelineItem.PlanChecklist(
                    key = "evt_${event.seq}_plan",
                    seq = event.seq,
                    steps = planSteps,
                    ts = event.ts,
                ),
            )
        }

        val text = data.str("markdown") ?: data.str("text") ?: data.str("content")
        if (!text.isNullOrBlank()) {
            // The server emits {part_id, part, text} where part is "text", "thought" or "plan".
            // Older/fake payloads used part_type or kind; support all three.
            val partKind = data.str("part")?.lowercase()
                ?: data.str("part_type")?.lowercase()
                ?: data.str("kind")?.lowercase()
            when (partKind) {
                "thought", "thinking" -> out.add(
                    TimelineItem.ThinkingBlock(
                        key = "evt_${event.seq}_thought_text",
                        seq = event.seq,
                        text = text,
                        ts = event.ts,
                    ),
                )
                "plan" -> {
                    val steps = parsePlanLines(text)
                    if (steps.isNotEmpty()) {
                        out.add(
                            TimelineItem.PlanChecklist(
                                key = "evt_${event.seq}_plan_text",
                                seq = event.seq,
                                steps = steps,
                                ts = event.ts,
                            ),
                        )
                    } else {
                        out.add(
                            TimelineItem.OutputMessage(
                                key = "evt_${event.seq}_msg",
                                seq = event.seq,
                                role = role,
                                markdown = text,
                                ts = event.ts,
                            ),
                        )
                    }
                }
                else -> out.add(
                    TimelineItem.OutputMessage(
                        key = "evt_${event.seq}_msg",
                        seq = event.seq,
                        role = role,
                        markdown = text,
                        ts = event.ts,
                    ),
                )
            }
        }
    }

    private fun mapToolCall(event: Event, out: MutableList<TimelineItem>) {
        val data = event.data
        val kind = parseApprovalKindOrOther(data.str("kind") ?: data.str("tool_kind"))
        val title = data.str("title")
            ?: data.str("tool")
            ?: data.str("name")
            ?: data.str("command")
            ?: data.str("path")
            ?: "Tool call"
        val status = parseToolStatus(data.str("status"))
        val detail = data.str("raw_input") ?: data.str("command") ?: data.str("path")
        out.add(
            TimelineItem.ToolCallRow(
                key = "evt_${event.seq}_tool",
                seq = event.seq,
                kind = kind,
                title = title,
                status = status,
                detail = detail,
                ts = event.ts,
            ),
        )
    }

    private fun mapReport(event: Event, out: MutableList<TimelineItem>) {
        val data = event.data
        val title = data.str("title")
        val markdown = data.str("markdown")
            ?: data.str("body")
            ?: data.str("text")
            ?: data.str("summary")
            ?: return
        out.add(
            TimelineItem.ReportCard(
                key = "evt_${event.seq}_report",
                seq = event.seq,
                title = title,
                markdown = markdown,
                ts = event.ts,
            ),
        )
    }

    private fun mapArtifact(event: Event, out: MutableList<TimelineItem>) {
        val data = event.data
        val rawPath = data.str("path") ?: return
        val safePath = TaskFileUtils.validateSafeRelativePath(rawPath) ?: return
        val mimeType = data.str("mime_type") ?: TaskFileUtils.inferMimeType(safePath)
        val kind = data["kind"]?.let {
            runCatching { RafiqJson.decodeFromJsonElement<ArtifactKind>(it) }.getOrNull()
        } ?: TaskFileUtils.inferKind(safePath, mimeType)
        val sizeBytes = data["size_bytes"]?.jsonPrimitive?.longOrNull ?: 0L
        out.add(
            TimelineItem.ArtifactChip(
                key = "evt_${event.seq}_artifact_$safePath",
                seq = event.seq,
                path = safePath,
                title = data.str("title"),
                kind = kind,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                agent = data.str("agent"),
                ts = event.ts,
            ),
        )
    }

    private fun mapApproval(
        event: Event,
        approvalsById: Map<String, Approval>,
        emittedApprovalIds: MutableSet<String>,
        out: MutableList<TimelineItem>,
    ) {
        val payload = (event.data["approval"] as? JsonObject) ?: event.data
        val parsed = runCatching { RafiqJson.decodeFromJsonElement<Approval>(payload) }.getOrNull()
        val approvalId = parsed?.id
            ?: payload.str("id")
            ?: payload.str("approval_id")
            ?: "evt_${event.seq}"

        if (!emittedApprovalIds.add(approvalId)) {
            return
        }

        val live = approvalsById[approvalId]
        val approval = live ?: parsed ?: Approval(
            id = approvalId,
            taskId = event.taskId ?: payload.str("task_id").orEmpty(),
            agent = payload.str("agent").orEmpty(),
            title = payload.str("title") ?: "Approval",
            kind = parseApprovalKindOrOther(payload.str("kind")),
            rawInput = payload.str("raw_input"),
            locations = payload["locations"]?.let {
                runCatching { RafiqJson.decodeFromJsonElement<List<Location>>(it) }.getOrNull()
            }.orEmpty(),
            state = ApprovalState.PENDING,
            createdAt = payload.str("created_at") ?: event.ts,
            expiresAt = payload.str("expires_at") ?: event.ts,
        )
        out.add(
            TimelineItem.ApprovalCard(
                key = "appr_$approvalId",
                seq = event.seq,
                approvalId = approvalId,
                approval = approval,
                ts = event.ts,
            ),
        )
    }

    /** Server plan updates arrive as one text block with ACP "[status] step" lines. */
    private fun parsePlanLines(text: String): List<PlanStep> =
        text.lineSequence().mapNotNull { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@mapNotNull null
            val parsed = Regex("""^\[([A-Za-z_]+)]\s*(.*)${'$'}""").matchEntire(line)
            val title = (parsed?.groupValues?.getOrNull(2) ?: line).trim()
            if (title.isEmpty()) return@mapNotNull null
            val status = when (parsed?.groupValues?.getOrNull(1)?.lowercase()) {
                "completed", "done" -> PlanStepStatus.COMPLETED
                "in_progress", "working", "running" -> PlanStepStatus.IN_PROGRESS
                "cancelled", "skipped" -> PlanStepStatus.CANCELLED
                else -> PlanStepStatus.PENDING
            }
            PlanStep(title = title, status = status)
        }.toList()

    private fun parsePlanSteps(element: JsonElement?): List<PlanStep> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonObject -> {
                    val title = item.str("title")
                        ?: item.str("content")
                        ?: item.str("text")
                        ?: item.str("step")
                        ?: return@mapNotNull null
                    val done = item["done"]?.jsonPrimitive?.booleanOrNull
                        ?: item["completed"]?.jsonPrimitive?.booleanOrNull
                    val status = when {
                        done == true -> PlanStepStatus.COMPLETED
                        else -> when (item.str("status")?.lowercase()) {
                            "completed", "done" -> PlanStepStatus.COMPLETED
                            "in_progress", "working", "running" -> PlanStepStatus.IN_PROGRESS
                            "cancelled", "skipped" -> PlanStepStatus.CANCELLED
                            else -> PlanStepStatus.PENDING
                        }
                    }
                    PlanStep(title = title, status = status)
                }
                else -> {
                    val text = runCatching { item.jsonPrimitive.contentOrNull }.getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    PlanStep(title = text, status = PlanStepStatus.PENDING)
                }
            }
        }
    }

    private fun parseToolStatus(raw: String?): ToolCallStatus =
        when (raw?.trim()?.lowercase()) {
            "done", "completed", "success", "ok" -> ToolCallStatus.DONE
            "failed", "error" -> ToolCallStatus.FAILED
            "pending", "queued" -> ToolCallStatus.PENDING
            else -> ToolCallStatus.RUNNING
        }

    private fun decodeTaskPayload(data: JsonObject): Task? {
        val payload = (data["task"] as? JsonObject) ?: data
        return runCatching { RafiqJson.decodeFromJsonElement<Task>(payload) }.getOrNull()
    }

    private fun JsonObject.str(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
}
