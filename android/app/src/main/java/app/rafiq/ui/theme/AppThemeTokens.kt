package app.rafiq.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import app.rafiq.core.contracts.TaskState

@Immutable
data class AppThemeTokens(
    val isDark: Boolean,
    val background: Color,
    val atmosphereGlow: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val sheen: Color,
    val border: Color,
    val borderStrong: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val danger: Color,
    val onDanger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
    val diffAddedBg: Color,
    val diffAddedBar: Color,
    val diffRemovedBg: Color,
    val diffRemovedBar: Color,
    val diffHunkBg: Color,
    val syntaxKeyword: Color,
    val syntaxString: Color,
    val syntaxNumber: Color,
    val syntaxComment: Color,
    val text: Color,
    val mutedText: Color,
    val codeTextStyle: TextStyle,
)

@Immutable
data class TaskStateStyle(
    val color: Color,
    val strikethrough: Boolean = false,
)

fun AppThemeTokens.taskStateStyle(state: TaskState): TaskStateStyle =
    when (state) {
        TaskState.WORKING -> TaskStateStyle(color = primary)
        TaskState.NEEDS_YOU -> TaskStateStyle(color = warning)
        TaskState.BLOCKED, TaskState.FAILED -> TaskStateStyle(color = danger)
        TaskState.DONE -> TaskStateStyle(color = mutedText)
        TaskState.CANCELLED -> TaskStateStyle(color = mutedText, strikethrough = true)
    }

val NightDeskTokens = AppThemeTokens(
    isDark = true,
    background = Color(0xFF0F1416),
    atmosphereGlow = Color(0x163DDC97),
    surface = Color(0xFF172024),
    surfaceElevated = Color(0xFF1E292E),
    sheen = Color(0x0EFFFFFF),
    border = Color(0xFF2B3940),
    borderStrong = Color(0xFF5E7580),
    primary = Color(0xFF3DDC97),
    onPrimary = Color(0xFF00201A),
    primaryContainer = Color(0xFF0D3829),
    onPrimaryContainer = Color(0xFF9DF4C9),
    warning = Color(0xFFF2B84B),
    onWarning = Color(0xFF261900),
    warningContainer = Color(0xFF2B2210),
    onWarningContainer = Color(0xFFF6C96E),
    danger = Color(0xFFF2685B),
    onDanger = Color(0xFF2B0704),
    dangerContainer = Color(0x24F2685B),
    onDangerContainer = Color(0xFFFFB5AE),
    diffAddedBg = Color(0xFF133829),
    diffAddedBar = Color(0xFF3DDC97),
    diffRemovedBg = Color(0xFF3E1B1C),
    diffRemovedBar = Color(0xFFF2685B),
    diffHunkBg = Color(0xFF1A252B),
    syntaxKeyword = Color(0xFF7CC7FF),
    syntaxString = Color(0xFF9DF4C9),
    syntaxNumber = Color(0xFFF6C96E),
    syntaxComment = Color(0xFF7A949E),
    text = Color(0xFFE6EDF0),
    mutedText = Color(0xFF8FA3AB),
    codeTextStyle = RafiqCodeTextStyle,
)

val DayDeskTokens = AppThemeTokens(
    isDark = false,
    background = Color(0xFFF7F8F6),
    atmosphereGlow = Color(0x120B7A55),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFEEF1EE),
    sheen = Color(0xCCFFFFFF),
    border = Color(0xFFD5DDD9),
    borderStrong = Color(0xFF7B8C85),
    primary = Color(0xFF0B7A55),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD4F3E5),
    onPrimaryContainer = Color(0xFF053826),
    warning = Color(0xFF8A5500),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFFF3DC),
    onWarningContainer = Color(0xFF5E3A00),
    danger = Color(0xFFB3261E),
    onDanger = Color(0xFFFFFFFF),
    dangerContainer = Color(0x1AB3261E),
    onDangerContainer = Color(0xFF7A1812),
    diffAddedBg = Color(0xFFE0F4EA),
    diffAddedBar = Color(0xFF0B7A55),
    diffRemovedBg = Color(0xFFFCE6E4),
    diffRemovedBar = Color(0xFFB3261E),
    diffHunkBg = Color(0xFFE9EEEC),
    syntaxKeyword = Color(0xFF0B5394),
    syntaxString = Color(0xFF0B7A55),
    syntaxNumber = Color(0xFF8A5500),
    syntaxComment = Color(0xFF6A7A80),
    text = Color(0xFF1A1F21),
    mutedText = Color(0xFF56656B),
    codeTextStyle = RafiqCodeTextStyle,
)

val LocalAppThemeTokens = staticCompositionLocalOf { NightDeskTokens }

val LocalReducedMotion = staticCompositionLocalOf { false }

fun isSystemReducedMotion(context: Context): Boolean = runCatching {
    val scale = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
    scale <= 0f
}.getOrDefault(false)

@Composable
fun animateAppThemeTokens(
    target: AppThemeTokens,
    reducedMotion: Boolean,
): AppThemeTokens {
    if (reducedMotion) return target
    val spec = tween<Color>(durationMillis = RafiqMotionTokens.THEME_CROSSFADE_MS)
    val bg by animateColorAsState(target.background, spec, label = "t_bg")
    val glow by animateColorAsState(target.atmosphereGlow, spec, label = "t_glow")
    val surface by animateColorAsState(target.surface, spec, label = "t_surface")
    val elev by animateColorAsState(target.surfaceElevated, spec, label = "t_elev")
    val border by animateColorAsState(target.border, spec, label = "t_border")
    val borderStrong by animateColorAsState(target.borderStrong, spec, label = "t_border_s")
    val primary by animateColorAsState(target.primary, spec, label = "t_primary")
    val onPrimary by animateColorAsState(target.onPrimary, spec, label = "t_on_primary")
    val primaryCont by animateColorAsState(target.primaryContainer, spec, label = "t_prim_c")
    val onPrimaryCont by animateColorAsState(target.onPrimaryContainer, spec, label = "t_on_prim_c")
    val warning by animateColorAsState(target.warning, spec, label = "t_warn")
    val warningCont by animateColorAsState(target.warningContainer, spec, label = "t_warn_c")
    val onWarningCont by animateColorAsState(target.onWarningContainer, spec, label = "t_on_warn_c")
    val danger by animateColorAsState(target.danger, spec, label = "t_danger")
    val dangerCont by animateColorAsState(target.dangerContainer, spec, label = "t_danger_c")
    val onDangerCont by animateColorAsState(target.onDangerContainer, spec, label = "t_on_danger_c")
    val text by animateColorAsState(target.text, spec, label = "t_text")
    val muted by animateColorAsState(target.mutedText, spec, label = "t_muted")
    return target.copy(
        background = bg,
        atmosphereGlow = glow,
        surface = surface,
        surfaceElevated = elev,
        border = border,
        borderStrong = borderStrong,
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryCont,
        onPrimaryContainer = onPrimaryCont,
        warning = warning,
        warningContainer = warningCont,
        onWarningContainer = onWarningCont,
        danger = danger,
        dangerContainer = dangerCont,
        onDangerContainer = onDangerCont,
        text = text,
        mutedText = muted,
    )
}

object RafiqTheme {
    val tokens: AppThemeTokens
        @Composable
        get() = LocalAppThemeTokens.current
}

fun AppThemeTokens.titleDecorationFor(state: TaskState): TextDecoration? =
    if (taskStateStyle(state).strikethrough) TextDecoration.LineThrough else null

object RafiqMotionTokens {
    const val STANDARD_FADE_MS = 200
    const val EXIT_FADE_MS = 140
    const val PUSH_SLIDE_MS = 260
    const val THEME_CROSSFADE_MS = 260
    const val PULSE_PERIOD_MS = 1200
    const val CURSOR_BLINK_MS = 520
    const val SHIMMER_PERIOD_MS = 1200
    const val CHART_BAR_DURATION_MS = 460
    const val CHART_BAR_STAGGER_MS = 50
    const val RECONNECT_TOAST_MS = 2200L
    const val COPY_FEEDBACK_MS = 1600L
    const val PRESS_SCALE = 0.98f
    const val SEND_READY_ROTATION = -12f
    const val SEND_READY_SCALE = 1.08f
    const val URGENT_APPROVAL_SECONDS = 300L
    const val DEFAULT_APPROVAL_WINDOW_SECONDS = 1800L
    const val ELAPSED_TICK_MS = 1000L

    fun <T> standardSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> snappySpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )
}

@Composable
fun rememberChevronRotation(expanded: Boolean): Float {
    val reduced = LocalReducedMotion.current
    val target = if (expanded) 180f else 0f
    if (reduced) return target
    val rotation by animateFloatAsState(
        targetValue = target,
        animationSpec = RafiqMotionTokens.standardSpring(),
        label = "chevron_rotation",
    )
    return rotation
}
