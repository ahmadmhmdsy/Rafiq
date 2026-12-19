package app.rafiq.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Container-width breakpoints matching Material 3 canonical adaptive classes.
 * Computed from BoxWithConstraints.maxWidth (never LocalConfiguration).
 */
enum class RafiqWindowSize {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

fun rafiqWindowSizeFor(maxWidth: Dp): RafiqWindowSize = when {
    maxWidth >= 840.dp -> RafiqWindowSize.EXPANDED
    maxWidth >= 600.dp -> RafiqWindowSize.MEDIUM
    else -> RafiqWindowSize.COMPACT
}
