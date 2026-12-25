package app.rafiq.data.ai

import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.ai.AiMessage
import app.rafiq.domain.ai.AiRole
import app.rafiq.domain.ai.AiToolCall
import app.rafiq.domain.ai.AiToolRisk

/**
 * Turns the stored assistant thread into a conversation that a model provider accepts.
 *
 * OpenAI and Anthropic both refuse a conversation where a tool call has no result, or a result
 * has no call, and they refuse it again on every retry. So every call sent from here is followed
 * by exactly one result, whatever happened to the app in between.
 */
object AssistantHistory {
    const val NOT_CONFIRMED = "The user did not confirm this."
    const val STOPPED = "This was stopped before it finished."

    /** The user confirmed the action, so it can have reached the server before it was cut off. */
    const val MAYBE_DONE =
        "The user confirmed this, but it was interrupted. It may already have happened. " +
            "Check the current state before you try it again."

    const val MAX_ROWS = 40

    fun isOpen(row: AssistantMessageEntity): Boolean =
        row.role == AssistantMessageRole.TOOL &&
            (row.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION || row.toolStatus == AssistantToolStatus.RUNNING)

    /** The same row with a final status and a result, or the row itself when it has one already. */
    fun close(row: AssistantMessageEntity): AssistantMessageEntity = when {
        !isOpen(row) -> row
        row.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION ->
            row.copy(text = NOT_CONFIRMED, toolStatus = AssistantToolStatus.CANCELLED)

        row.toolRisk == AiToolRisk.READ_ONLY.name ->
            row.copy(text = STOPPED, toolStatus = AssistantToolStatus.INTERRUPTED)

        else -> row.copy(text = MAYBE_DONE, toolStatus = AssistantToolStatus.INTERRUPTED)
    }

    /** Cards of the newest set of tool calls that still wait for the user. */
    fun hasWaitingCards(rows: List<AssistantMessageEntity>): Boolean {
        val lastRequest = rows.indexOfLast { callsOf(it).isNotEmpty() }
        return rows.drop(lastRequest + 1).any { it.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION }
    }

    /**
     * Rows that nothing will finish after a restart: tools that were running, and cards that the
     * user has already written past. A card that is still the newest thing can be answered.
     */
    fun abandoned(rows: List<AssistantMessageEntity>): List<AssistantMessageEntity> {
        val lastUser = rows.indexOfLast { it.role == AssistantMessageRole.USER }
        return rows.filterIndexed { index, row ->
            isOpen(row) && (row.toolStatus == AssistantToolStatus.RUNNING || index < lastUser)
        }
    }

    fun toMessages(rows: List<AssistantMessageEntity>, maxRows: Int = MAX_ROWS): List<AiMessage> {
        val recent = cutAtUserMessage(rows, maxRows)
        val messages = mutableListOf<AiMessage>()
        recent.forEachIndexed { index, row ->
            when (row.role) {
                AssistantMessageRole.USER ->
                    messages += AiMessage(role = AiRole.USER, content = row.text.orEmpty())

                AssistantMessageRole.ASSISTANT -> {
                    val calls = callsOf(row)
                    if (calls.isNotEmpty() || !row.text.isNullOrBlank()) {
                        messages += AiMessage(role = AiRole.ASSISTANT, content = row.text, toolCalls = calls)
                        messages += resultsFor(calls, recent, index)
                    }
                }
                // Tool rows are added right after the message that asked for them.
            }
        }
        return messages
    }

    /** Results must follow their call at once, in the same order, one for each call. */
    private fun resultsFor(
        calls: List<AiToolCall>,
        rows: List<AssistantMessageEntity>,
        requestIndex: Int,
    ): List<AiMessage> {
        if (calls.isEmpty()) return emptyList()
        // Some providers reuse call ids, so look only up to the next message that asks for tools.
        val answers = rows.drop(requestIndex + 1)
            .takeWhile { callsOf(it).isEmpty() }
            .filter { it.role == AssistantMessageRole.TOOL }
            .toMutableList()
        return calls.map { call ->
            val answer = answers.firstOrNull { it.toolCallId == call.id }?.also(answers::remove)
            AiMessage(
                role = AiRole.TOOL,
                content = answer?.let(::close)?.text ?: STOPPED,
                toolCallId = call.id,
                toolName = call.name,
            )
        }
    }

    /** Keeps at least [maxRows] rows and starts at a user message, so no call loses its result. */
    private fun cutAtUserMessage(
        rows: List<AssistantMessageEntity>,
        maxRows: Int,
    ): List<AssistantMessageEntity> {
        if (rows.size <= maxRows) return rows
        val cut = rows.size - maxRows
        val start = (cut downTo 0).firstOrNull { rows[it].role == AssistantMessageRole.USER } ?: 0
        return rows.drop(start)
    }

    private fun callsOf(row: AssistantMessageEntity): List<AiToolCall> {
        if (row.role != AssistantMessageRole.ASSISTANT) return emptyList()
        val raw = row.toolArgsJson ?: return emptyList()
        return runCatching { RafiqJson.decodeFromString<List<AiToolCall>>(raw) }.getOrDefault(emptyList())
    }
}
