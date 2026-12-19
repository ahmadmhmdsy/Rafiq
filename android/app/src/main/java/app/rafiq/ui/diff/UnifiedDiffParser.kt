package app.rafiq.ui.diff

enum class DiffLineKind {
    CONTEXT,
    ADDITION,
    DELETION,
    NO_NEWLINE,
}

data class DiffLine(
    val kind: DiffLineKind,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val prefix: String,
    val content: String,
) {
    val displayText: String
        get() = when (kind) {
            DiffLineKind.NO_NEWLINE -> content
            else -> "$prefix$content"
        }
}

data class DiffHunk(
    val header: String,
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val lines: List<DiffLine>,
)

data class ParsedPatch(
    val hunks: List<DiffHunk>,
    val renameFrom: String? = null,
    val renameTo: String? = null,
    val isBinary: Boolean = false,
    val binaryNotice: String? = null,
    val isEmpty: Boolean = false,
    val changedLineCount: Int = 0,
    val maxLineLength: Int = 0,
)

object UnifiedDiffParser {

    private val HUNK_HEADER_REGEX = Regex(
        """^@@\s+-(\d+)(?:,(\d+))?\s+\+(\d+)(?:,(\d+))?\s+@@(.*)$""",
    )

    private val BINARY_FILES_REGEX = Regex(
        """^Binary files .+ and .+ differ$""",
    )

    fun parse(patch: String): ParsedPatch {
        if (patch.isBlank()) {
            return ParsedPatch(
                hunks = emptyList(),
                isEmpty = true,
            )
        }

        val normalized = patch.replace("\r\n", "\n").replace("\r", "\n")
        val rawLines = normalized.split('\n')

        val hunks = mutableListOf<DiffHunk>()
        var renameFrom: String? = null
        var renameTo: String? = null
        var isBinary = false
        var binaryNotice: String? = null
        var changedLineCount = 0
        var maxLineLength = 0

        var activeHeader: String? = null
        var oldStart = 0
        var oldCount = 0
        var newStart = 0
        var newCount = 0
        var curOld = 0
        var curNew = 0
        var remainingOld = 0
        var remainingNew = 0
        var activeLines = mutableListOf<DiffLine>()

        fun flushHunk() {
            val header = activeHeader ?: return
            hunks.add(
                DiffHunk(
                    header = header,
                    oldStart = oldStart,
                    oldCount = oldCount,
                    newStart = newStart,
                    newCount = newCount,
                    lines = activeLines.toList(),
                ),
            )
            activeHeader = null
            activeLines = mutableListOf()
        }

        for (index in rawLines.indices) {
            val line = rawLines[index]

            val hunkMatch = HUNK_HEADER_REGEX.matchEntire(line)
            if (hunkMatch != null) {
                flushHunk()
                oldStart = hunkMatch.groupValues[1].toInt()
                oldCount = hunkMatch.groupValues[2].toIntOrNull() ?: 1
                newStart = hunkMatch.groupValues[3].toInt()
                newCount = hunkMatch.groupValues[4].toIntOrNull() ?: 1
                curOld = oldStart
                curNew = newStart
                remainingOld = oldCount
                remainingNew = newCount
                activeHeader = line
                maxLineLength = maxOf(maxLineLength, line.length)
                continue
            }

            if (activeHeader == null) {
                when {
                    line.startsWith("rename from ") -> {
                        renameFrom = unquoteGitPath(line.removePrefix("rename from ").trim())
                    }

                    line.startsWith("rename to ") -> {
                        renameTo = unquoteGitPath(line.removePrefix("rename to ").trim())
                    }

                    BINARY_FILES_REGEX.matches(line) || line == "GIT binary patch" -> {
                        isBinary = true
                        binaryNotice = line
                    }
                }
                continue
            }

            // Inside an active hunk
            when {
                line.startsWith("+") -> {
                    val content = line.substring(1)
                    val diffLine = DiffLine(
                        kind = DiffLineKind.ADDITION,
                        oldLineNumber = null,
                        newLineNumber = curNew,
                        prefix = "+",
                        content = content,
                    )
                    curNew++
                    if (remainingNew > 0) remainingNew--
                    changedLineCount++
                    activeLines.add(diffLine)
                    maxLineLength = maxOf(maxLineLength, diffLine.displayText.length)
                }

                line.startsWith("-") -> {
                    val content = line.substring(1)
                    val diffLine = DiffLine(
                        kind = DiffLineKind.DELETION,
                        oldLineNumber = curOld,
                        newLineNumber = null,
                        prefix = "-",
                        content = content,
                    )
                    curOld++
                    if (remainingOld > 0) remainingOld--
                    changedLineCount++
                    activeLines.add(diffLine)
                    maxLineLength = maxOf(maxLineLength, diffLine.displayText.length)
                }

                line.startsWith(" ") -> {
                    val content = line.substring(1)
                    val diffLine = DiffLine(
                        kind = DiffLineKind.CONTEXT,
                        oldLineNumber = curOld,
                        newLineNumber = curNew,
                        prefix = " ",
                        content = content,
                    )
                    curOld++
                    curNew++
                    if (remainingOld > 0) remainingOld--
                    if (remainingNew > 0) remainingNew--
                    activeLines.add(diffLine)
                    maxLineLength = maxOf(maxLineLength, diffLine.displayText.length)
                }

                line.startsWith("\\") -> {
                    val diffLine = DiffLine(
                        kind = DiffLineKind.NO_NEWLINE,
                        oldLineNumber = null,
                        newLineNumber = null,
                        prefix = "\\",
                        content = line,
                    )
                    activeLines.add(diffLine)
                    maxLineLength = maxOf(maxLineLength, diffLine.displayText.length)
                }

                line.isEmpty() -> {
                    val isTrailingNewline = index == rawLines.lastIndex
                    if (!isTrailingNewline && (remainingOld > 0 || remainingNew > 0)) {
                        val diffLine = DiffLine(
                            kind = DiffLineKind.CONTEXT,
                            oldLineNumber = curOld,
                            newLineNumber = curNew,
                            prefix = " ",
                            content = "",
                        )
                        curOld++
                        curNew++
                        if (remainingOld > 0) remainingOld--
                        if (remainingNew > 0) remainingNew--
                        activeLines.add(diffLine)
                    }
                }

                BINARY_FILES_REGEX.matches(line) || line == "GIT binary patch" -> {
                    flushHunk()
                    isBinary = true
                    binaryNotice = line
                }

                line.startsWith("diff --git ") -> {
                    flushHunk()
                }
            }
        }

        flushHunk()

        val isEmpty = !isBinary && hunks.isEmpty()
        return ParsedPatch(
            hunks = hunks,
            renameFrom = renameFrom,
            renameTo = renameTo,
            isBinary = isBinary,
            binaryNotice = binaryNotice,
            isEmpty = isEmpty,
            changedLineCount = changedLineCount,
            maxLineLength = maxLineLength,
        )
    }

    private fun unquoteGitPath(raw: String): String {
        if (raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"')) {
            return raw.substring(1, raw.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        return raw
    }
}
