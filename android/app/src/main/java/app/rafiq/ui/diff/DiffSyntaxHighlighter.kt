package app.rafiq.ui.diff

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import app.rafiq.ui.theme.AppThemeTokens

/**
 * Data-driven syntax rules keyed by file extension.
 * Adding support for another language only requires adding an entry here;
 * all colors come from [AppThemeTokens].
 */
data class SyntaxLanguageRule(
    val extensions: Set<String>,
    val keywords: Set<String>,
    val lineCommentPrefix: String? = "//",
)

object DiffSyntaxHighlighter {
    private val defaultRules: List<SyntaxLanguageRule> = listOf(
        SyntaxLanguageRule(
            extensions = setOf("kt", "kts", "java"),
            keywords = setOf(
                "package", "import", "class", "interface", "object", "fun", "val", "var",
                "return", "if", "else", "when", "for", "while", "override", "private",
                "public", "internal", "protected", "suspend", "data", "sealed", "enum",
                "companion", "const", "null", "true", "false", "this", "super", "try",
                "catch", "finally", "throw", "in", "is", "as", "by", "new", "void",
            ),
        ),
        SyntaxLanguageRule(
            extensions = setOf("ts", "tsx", "js", "jsx", "mjs"),
            keywords = setOf(
                "import", "export", "from", "const", "let", "var", "function", "return",
                "if", "else", "switch", "case", "for", "while", "async", "await", "class",
                "interface", "type", "extends", "implements", "new", "null", "undefined",
                "true", "false", "try", "catch", "finally", "throw",
            ),
        ),
        SyntaxLanguageRule(
            extensions = setOf("py"),
            keywords = setOf(
                "def", "class", "import", "from", "return", "if", "elif", "else", "for",
                "while", "with", "as", "async", "await", "try", "except", "finally",
                "raise", "None", "True", "False", "and", "or", "not", "in", "is", "pass",
            ),
            lineCommentPrefix = "#",
        ),
        SyntaxLanguageRule(
            extensions = setOf("sql"),
            keywords = setOf(
                "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET",
                "DELETE", "CREATE", "TABLE", "ALTER", "DROP", "INDEX", "JOIN", "LEFT",
                "RIGHT", "INNER", "ON", "AND", "OR", "NOT", "NULL", "PRIMARY", "KEY",
                "ORDER", "BY", "GROUP", "LIMIT", "AS",
                "select", "from", "where", "insert", "into", "values", "update", "set",
                "delete", "create", "table", "alter", "drop", "index", "join", "left",
                "right", "inner", "on", "and", "or", "not", "null", "primary", "key",
                "order", "by", "group", "limit", "as",
            ),
            lineCommentPrefix = "--",
        ),
        SyntaxLanguageRule(
            extensions = setOf("json", "yaml", "yml", "xml", "toml", "sh"),
            keywords = setOf("true", "false", "null", "if", "then", "fi", "for", "do", "done"),
            lineCommentPrefix = "#",
        ),
    )

    private val ruleByExtension: Map<String, SyntaxLanguageRule> = buildMap {
        defaultRules.forEach { rule ->
            rule.extensions.forEach { ext -> put(ext, rule) }
        }
    }

    private val tokenPattern = Regex("""("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b\d+(?:\.\d+)?\b|\b[A-Za-z_][A-Za-z0-9_]*\b)""")

    fun highlight(
        text: String,
        filePath: String?,
        tokens: AppThemeTokens,
    ): AnnotatedString {
        if (text.isEmpty() || text.length > MAX_HIGHLIGHT_LENGTH) {
            return AnnotatedString(text)
        }
        val ext = filePath?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val rule = ruleByExtension[ext] ?: return AnnotatedString(text)

        val builder = AnnotatedString.Builder(text)
        val commentPrefix = rule.lineCommentPrefix
        val commentIndex = if (commentPrefix != null) findCommentStart(text, commentPrefix) else -1
        val codeEnd = if (commentIndex >= 0) commentIndex else text.length

        if (commentIndex >= 0) {
            builder.addStyle(
                style = SpanStyle(color = tokens.syntaxComment, fontStyle = FontStyle.Italic),
                start = commentIndex,
                end = text.length,
            )
        }

        val codeSlice = text.substring(0, codeEnd)
        for (match in tokenPattern.findAll(codeSlice)) {
            val value = match.value
            val start = match.range.first
            val end = match.range.last + 1
            when {
                value.startsWith('"') || value.startsWith('\'') -> {
                    builder.addStyle(SpanStyle(color = tokens.syntaxString), start, end)
                }
                value.first().isDigit() -> {
                    builder.addStyle(SpanStyle(color = tokens.syntaxNumber), start, end)
                }
                value in rule.keywords -> {
                    builder.addStyle(
                        SpanStyle(color = tokens.syntaxKeyword, fontWeight = FontWeight.SemiBold),
                        start,
                        end,
                    )
                }
            }
        }
        return builder.toAnnotatedString()
    }

    private fun findCommentStart(text: String, prefix: String): Int {
        var inDouble = false
        var inSingle = false
        var i = 0
        while (i <= text.length - prefix.length) {
            val c = text[i]
            if (c == '\\' && (inDouble || inSingle)) {
                i += 2
                continue
            }
            if (c == '"' && !inSingle) inDouble = !inDouble
            else if (c == '\'' && !inDouble) inSingle = !inSingle
            else if (!inDouble && !inSingle && text.startsWith(prefix, i)) {
                return i
            }
            i++
        }
        return -1
    }

    private const val MAX_HIGHLIGHT_LENGTH = 500
}
