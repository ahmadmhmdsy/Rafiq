package app.rafiq.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import app.rafiq.ui.theme.rememberChevronRotation

/**
 * Draws a subtle atmospheric radial wash behind the top area of a screen or container.
 */
fun Modifier.rafiqAtmosphereWash(glowColor: Color): Modifier = drawBehind {
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(glowColor, Color.Transparent),
            center = Offset(x = size.width * 0.5f, y = 0f),
            radius = maxOf(size.width, size.height) * 0.55f,
        ),
    )
}

/**
 * Draws a delicate top hairline sheen on elevated dark cards for tactile depth.
 */
fun Modifier.rafiqTopSheen(sheenColor: Color): Modifier = drawWithContent {
    drawContent()
    drawLine(
        color = sheenColor,
        start = Offset(x = 12f, y = 0.5f),
        end = Offset(x = (size.width - 12f).coerceAtLeast(12f), y = 0.5f),
        strokeWidth = 1f,
    )
}

/**
 * Draws a rounded RTL-aware start-edge status stripe inside a card surface.
 */
fun Modifier.rafiqAccentStripe(
    color: Color,
    width: Dp = RafiqDimens.AccentStripeWidth,
    verticalInset: Dp = RafiqDimens.AccentStripeInset,
): Modifier = drawWithContent {
    drawContent()
    val strokePx = width.toPx()
    val insetPx = verticalInset.toPx()
    val barHeight = (size.height - insetPx * 2f).coerceAtLeast(0f)
    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - strokePx else 0f
    drawRoundRect(
        color = color,
        topLeft = Offset(x = left, y = insetPx),
        size = Size(width = strokePx, height = barHeight),
        cornerRadius = CornerRadius(strokePx, strokePx),
    )
}

/**
 * Adds a gentle spring press scale linked to a shared [interactionSource].
 * Automatically disabled when reduced motion is active.
 */
fun Modifier.rafiqPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = RafiqMotionTokens.PRESS_SCALE,
): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (!reduced && isPressed) pressedScale else 1f,
        animationSpec = RafiqMotionTokens.snappySpring(),
        label = "press_scale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Subtle animated shimmer brush for skeleton loading placeholders.
 */
fun Modifier.rafiqShimmer(): Modifier = composed {
    val tokens = RafiqTheme.tokens
    val reduced = LocalReducedMotion.current
    if (reduced) {
        return@composed background(tokens.surfaceElevated)
    }
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shift by transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = RafiqMotionTokens.SHIMMER_PERIOD_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer_shift",
    )
    drawBehind {
        val baseColor = tokens.surfaceElevated
        val highlight = tokens.sheen.copy(alpha = if (tokens.isDark) 0.14f else 0.55f)
        drawRect(color = baseColor)
        val width = size.width
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(Color.Transparent, highlight, Color.Transparent),
                start = Offset(x = width * (shift - 0.5f), y = 0f),
                end = Offset(x = width * (shift + 0.5f), y = size.height),
            ),
        )
    }
}

/**
 * Status indicator dot that breathes gently when [active] and reduced motion is off.
 */
@Composable
fun BreathingStatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = RafiqDimens.StatusDotSmall,
    active: Boolean = true,
) {
    val reduced = LocalReducedMotion.current
    val shouldAnimate = active && !reduced
    val alpha = if (shouldAnimate) {
        val infinite = rememberInfiniteTransition(label = "status_dot_pulse")
        val anim by infinite.animateFloat(
            initialValue = 1f,
            targetValue = 0.38f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = RafiqMotionTokens.PULSE_PERIOD_MS),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "dot_alpha",
        )
        anim
    } else {
        1f
    }
    Box(
        modifier = modifier
            .size(size)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color),
    )
}

/**
 * Circular sweep progress indicator for approval expiration countdowns.
 */
@Composable
fun CountdownProgressRing(
    remainingSeconds: Long,
    modifier: Modifier = Modifier,
    totalWindowSeconds: Long = RafiqMotionTokens.DEFAULT_APPROVAL_WINDOW_SECONDS,
    size: Dp = RafiqDimens.CountdownRingSize,
    strokeWidth: Dp = RafiqDimens.CountdownRingStroke,
) {
    val tokens = RafiqTheme.tokens
    val fraction = (remainingSeconds.toFloat() / totalWindowSeconds.coerceAtLeast(1L).toFloat())
        .coerceIn(0f, 1f)
    val sweepColor = if (remainingSeconds <= RafiqMotionTokens.URGENT_APPROVAL_SECONDS) {
        tokens.danger
    } else {
        tokens.warning
    }
    val trackColor = tokens.surfaceElevated

    Canvas(modifier = modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        val inset = strokePx / 2f
        val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        drawArc(
            color = sweepColor,
            startAngle = -90f,
            sweepAngle = 360f * fraction,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}

/**
 * Animated rotating chevron for expandable cards, sections, and diff files.
 */
@Composable
fun RotatingChevron(
    expanded: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val rotation = rememberChevronRotation(expanded = expanded)
    Icon(
        imageVector = Icons.Outlined.ExpandMore,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.rotate(rotation),
    )
}
