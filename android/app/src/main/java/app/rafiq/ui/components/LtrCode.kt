package app.rafiq.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.material3.Text
import app.rafiq.ui.theme.RafiqTheme

/**
 * Forces left-to-right layout direction for code, file paths, diffs, and tool inputs
 * even inside Arabic RTL screens.
 */
@Composable
fun LtrBlock(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        content()
    }
}

@Composable
fun LtrMonoText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = RafiqTheme.tokens.codeTextStyle,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val tokens = RafiqTheme.tokens
    LtrBlock {
        Text(
            text = text,
            modifier = modifier,
            color = style.color.takeOrElse { tokens.text },
            style = style,
            maxLines = maxLines,
            overflow = overflow,
        )
    }
}
