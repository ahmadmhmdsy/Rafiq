package app.rafiq.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.rafiq.ui.theme.RafiqMonoFamily
import app.rafiq.ui.theme.RafiqTheme

/**
 * Determines the reading direction from the first strong directional character
 * (Unicode Bidirectional Algorithm P2/P3 rule), so mixed Arabic/English text
 * stays natural regardless of the app's UI locale.
 */
fun firstStrongDirection(text: String): LayoutDirection? {
    var index = 0
    while (index < text.length) {
        val cp = text.codePointAt(index)
        when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE -> return LayoutDirection.Rtl

            Character.DIRECTIONALITY_LEFT_TO_RIGHT,
            Character.DIRECTIONALITY_LEFT_TO_RIGHT_EMBEDDING,
            Character.DIRECTIONALITY_LEFT_TO_RIGHT_OVERRIDE -> return LayoutDirection.Ltr
        }
        index += Character.charCount(cp)
    }
    return null
}

@Composable
fun BidiDirectionBlock(
    text: String,
    content: @Composable () -> Unit,
) {
    val fallback = LocalLayoutDirection.current
    val resolved = remember(text, fallback) { firstStrongDirection(text) ?: fallback }
    CompositionLocalProvider(LocalLayoutDirection provides resolved) {
        content()
    }
}

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class BulletList(val items: List<String>) : MarkdownBlock
    data class NumberedList(val items: List<Pair<String, String>>) : MarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
}

fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    if (markdown.isBlank()) return emptyList()
    val lines = markdown.replace("\r\n", "\n").split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            i++
            continue
        }

        // Fenced code block
        if (trimmed.startsWith("```")) {
            val lang = trimmed.removePrefix("```").trim().takeIf { it.isNotEmpty() }
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size && lines[i].trim().startsWith("```")) {
                i++
            }
            blocks.add(MarkdownBlock.CodeBlock(language = lang, code = codeLines.joinToString("\n")))
            continue
        }

        // ATX Heading (#, ##, ###, ...)
        val headingMatch = HEADING_REGEX.matchEntire(trimmed)
        if (headingMatch != null) {
            val level = headingMatch.groupValues[1].length.coerceIn(1, 4)
            val headingText = headingMatch.groupValues[2].trim()
            blocks.add(MarkdownBlock.Heading(level = level, text = headingText))
            i++
            continue
        }

        // Bullet list (- item or * item)
        if (BULLET_REGEX.matches(line)) {
            val items = mutableListOf<String>()
            while (i < lines.size && BULLET_REGEX.matches(lines[i])) {
                val match = BULLET_REGEX.matchEntire(lines[i])!!
                items.add(match.groupValues[1].trim())
                i++
            }
            blocks.add(MarkdownBlock.BulletList(items))
            continue
        }

        // Numbered list (1. item)
        if (NUMBERED_REGEX.matches(line)) {
            val items = mutableListOf<Pair<String, String>>()
            while (i < lines.size && NUMBERED_REGEX.matches(lines[i])) {
                val match = NUMBERED_REGEX.matchEntire(lines[i])!!
                items.add(match.groupValues[1] to match.groupValues[2].trim())
                i++
            }
            blocks.add(MarkdownBlock.NumberedList(items))
            continue
        }

        // Paragraph: collect contiguous normal text lines
        val paraLines = mutableListOf<String>()
        while (i < lines.size) {
            val cur = lines[i]
            val curTrim = cur.trim()
            if (curTrim.isEmpty() ||
                curTrim.startsWith("```") ||
                HEADING_REGEX.matches(curTrim) ||
                BULLET_REGEX.matches(cur) ||
                NUMBERED_REGEX.matches(cur)
            ) {
                break
            }
            paraLines.add(cur)
            i++
        }
        if (paraLines.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paraLines.joinToString("\n")))
        }
    }
    return blocks
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = RafiqTheme.tokens.text,
    baseStyle: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val tokens = RafiqTheme.tokens
    val inlineCodeStyle = remember(tokens) {
        SpanStyle(
            fontFamily = RafiqMonoFamily,
            background = tokens.surfaceElevated,
            color = tokens.primary,
        )
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val headingStyle = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }.copy(
                        fontWeight = FontWeight.SemiBold,
                        textDirection = TextDirection.Content,
                    )
                    BidiDirectionBlock(block.text) {
                        Text(
                            text = buildInlineMarkdown(block.text, inlineCodeStyle),
                            style = headingStyle,
                            color = textColor,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    BidiDirectionBlock(block.text) {
                        Text(
                            text = buildInlineMarkdown(block.text, inlineCodeStyle),
                            style = baseStyle.copy(textDirection = TextDirection.Content),
                            color = textColor,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                is MarkdownBlock.BulletList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        block.items.forEach { item ->
                            BidiDirectionBlock(item) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "•",
                                        style = baseStyle,
                                        color = tokens.primary,
                                    )
                                    Text(
                                        text = buildInlineMarkdown(item, inlineCodeStyle),
                                        style = baseStyle.copy(textDirection = TextDirection.Content),
                                        color = textColor,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                is MarkdownBlock.NumberedList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        block.items.forEach { (num, item) ->
                            BidiDirectionBlock(item) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "$num.",
                                        style = baseStyle.copy(fontWeight = FontWeight.Medium),
                                        color = tokens.primary,
                                    )
                                    Text(
                                        text = buildInlineMarkdown(item, inlineCodeStyle),
                                        style = baseStyle.copy(textDirection = TextDirection.Content),
                                        color = textColor,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    LtrBlock {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.small,
                            color = tokens.background,
                            border = BorderStroke(1.dp, tokens.border),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (!block.language.isNullOrBlank()) {
                                    Text(
                                        text = block.language,
                                        style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                                    )
                                }
                                Text(
                                    text = block.code,
                                    style = tokens.codeTextStyle.copy(
                                        color = tokens.text,
                                        textDirection = TextDirection.Ltr,
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildInlineMarkdown(
    text: String,
    inlineCodeStyle: SpanStyle,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("`", i) -> {
                val end = text.indexOf('`', startIndex = i + 1)
                if (end > i + 1) {
                    val code = text.substring(i + 1, end)
                    withStyle(inlineCodeStyle) {
                        append("\u2066")
                        append(code)
                        append("\u2069")
                    }
                    i = end + 1
                } else {
                    append('`')
                    i++
                }
            }

            text.startsWith("**", i) -> {
                val end = text.indexOf("**", startIndex = i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }

            text.startsWith("*", i) -> {
                val end = text.indexOf('*', startIndex = i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append('*')
                    i++
                }
            }

            else -> {
                append(text[i])
                i++
            }
        }
    }
}

private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+)$""")
private val BULLET_REGEX = Regex("""^\s*[-*]\s+(.+)$""")
private val NUMBERED_REGEX = Regex("""^\s*(\d+)\.\s+(.+)$""")
