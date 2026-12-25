package app.rafiq.data.push

import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.domain.hiddenCharacterCount
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The first line of a command, for an alert. [hasMore] means that it isn't the whole command. */
data class CommandPreview(val firstLine: String, val hasMore: Boolean)

private const val MAX_LINE = 200

/** The start of a "command" value on its own line, also when the server cut the JSON around it. */
private val COMMAND_START = Regex("\"command\"\\s*:\\s*\"((?:[^\"\\\\\\n]++|\\\\.)*+)(\"?)")

/** Null unless this approval is for running a command whose text is known. */
fun Approval.commandPreview(): CommandPreview? {
    if (OLD_BEHAVIOUR) return null
    if (kind != ApprovalKind.EXECUTE) return null
    val raw = rawInput?.takeIf { it.isNotBlank() } ?: return null
    val (command, whole) = commandText(raw) ?: return null
    val lines = command.trim().lines()
    val line = lines.first().withoutControlCharacters().trim()
    if (line.isEmpty()) return null
    return CommandPreview(
        firstLine = if (line.length > MAX_LINE) line.take(MAX_LINE).trimEnd() + "…" else line,
        hasMore = !whole || lines.size > 1 || line.length > MAX_LINE || hiddenCharacterCount() != null,
    )
}

/** The command and whether it is complete. The server sends the agent's input as text or as JSON. */
private fun commandText(raw: String): Pair<String, Boolean>? {
    if (!raw.trimStart().startsWith("{")) return raw to true
    val json = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
    if (json != null) {
        return when (val value = json["command"]) {
            is JsonPrimitive -> value.contentOrNull?.let { it to true }
            is JsonArray -> value.joinToString(" ") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } to true
            else -> null
        }
    }
    val match = COMMAND_START.find(raw) ?: return null
    val text = runCatching { Json.parseToJsonElement("\"" + match.groupValues[1] + "\"") }.getOrNull()
    return (text as? JsonPrimitive)?.contentOrNull?.let { it to match.groupValues[2].isNotEmpty() }
}

/** Invisible characters can make a command read differently from what it runs. */
private fun String.withoutControlCharacters(): String = map { c ->
    when {
        c == '\t' -> ' '
        Character.isISOControl(c) || Character.getType(c) == Character.FORMAT.toInt() -> '\uFFFD'
        else -> c
    }
}.joinToString("")
