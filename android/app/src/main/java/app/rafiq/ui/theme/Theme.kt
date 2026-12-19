package app.rafiq.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import app.rafiq.domain.ThemePreset

private val RafiqShapes = Shapes(
    extraSmall = RoundedCornerShape(RafiqDimens.RadiusChip),
    small = RoundedCornerShape(RafiqDimens.RadiusSmall),
    medium = RoundedCornerShape(RafiqDimens.RadiusCard),
    large = RoundedCornerShape(RafiqDimens.RadiusLarge),
    extraLarge = RoundedCornerShape(RafiqDimens.RadiusSheet),
)

@Composable
fun RafiqTheme(
    preset: ThemePreset = ThemePreset.NIGHT_DESK,
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val effectiveReducedMotion = remember(context, reducedMotion) {
        reducedMotion || isSystemReducedMotion(context)
    }

    val targetTokens = when (preset) {
        ThemePreset.NIGHT_DESK -> NightDeskTokens
        ThemePreset.DAY_DESK -> DayDeskTokens
        ThemePreset.SYSTEM_DYNAMIC -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val dynamicScheme = if (systemDark) {
                    dynamicDarkColorScheme(context)
                } else {
                    dynamicLightColorScheme(context)
                }
                val baseSemantic = if (systemDark) NightDeskTokens else DayDeskTokens
                AppThemeTokens(
                    isDark = systemDark,
                    background = dynamicScheme.background,
                    atmosphereGlow = dynamicScheme.primary.copy(alpha = if (systemDark) 0.09f else 0.06f),
                    surface = dynamicScheme.surface,
                    surfaceElevated = dynamicScheme.surfaceContainerHigh,
                    sheen = baseSemantic.sheen,
                    border = dynamicScheme.outlineVariant,
                    borderStrong = dynamicScheme.outline,
                    primary = dynamicScheme.primary,
                    onPrimary = dynamicScheme.onPrimary,
                    primaryContainer = dynamicScheme.primaryContainer,
                    onPrimaryContainer = dynamicScheme.onPrimaryContainer,
                    warning = baseSemantic.warning,
                    onWarning = baseSemantic.onWarning,
                    warningContainer = baseSemantic.warningContainer,
                    onWarningContainer = baseSemantic.onWarningContainer,
                    danger = dynamicScheme.error,
                    onDanger = dynamicScheme.onError,
                    dangerContainer = dynamicScheme.errorContainer,
                    onDangerContainer = dynamicScheme.onErrorContainer,
                    diffAddedBg = dynamicScheme.primary.copy(alpha = if (systemDark) 0.18f else 0.12f),
                    diffAddedBar = dynamicScheme.primary,
                    diffRemovedBg = dynamicScheme.error.copy(alpha = if (systemDark) 0.20f else 0.12f),
                    diffRemovedBar = dynamicScheme.error,
                    diffHunkBg = dynamicScheme.surfaceContainerHighest,
                    syntaxKeyword = baseSemantic.syntaxKeyword,
                    syntaxString = baseSemantic.syntaxString,
                    syntaxNumber = baseSemantic.syntaxNumber,
                    syntaxComment = baseSemantic.syntaxComment,
                    text = dynamicScheme.onSurface,
                    mutedText = dynamicScheme.onSurfaceVariant,
                    codeTextStyle = RafiqCodeTextStyle,
                )
            } else {
                if (systemDark) NightDeskTokens else DayDeskTokens
            }
        }
    }

    val animatedTokens = animateAppThemeTokens(
        target = targetTokens,
        reducedMotion = effectiveReducedMotion,
    )

    val colorScheme = if (
        preset == ThemePreset.SYSTEM_DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    ) {
        if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (animatedTokens.isDark) animatedTokens.toDarkColorScheme()
        else animatedTokens.toLightColorScheme()
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !targetTokens.isDark
                controller.isAppearanceLightNavigationBars = !targetTokens.isDark
            }
        }
    }

    CompositionLocalProvider(
        LocalAppThemeTokens provides animatedTokens,
        LocalReducedMotion provides effectiveReducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = RafiqTypography,
            shapes = RafiqShapes,
            content = content,
        )
    }
}

private fun AppThemeTokens.toDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    secondary = primary,
    onSecondary = onPrimary,
    tertiary = warning,
    onTertiary = onWarning,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = surfaceElevated,
    onSurfaceVariant = mutedText,
    surfaceContainer = surface,
    surfaceContainerHigh = surfaceElevated,
    outline = borderStrong,
    outlineVariant = border,
    error = danger,
    onError = onDanger,
    errorContainer = dangerContainer,
    onErrorContainer = onDangerContainer,
)

private fun AppThemeTokens.toLightColorScheme(): ColorScheme = lightColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    secondary = primary,
    onSecondary = onPrimary,
    tertiary = warning,
    onTertiary = onWarning,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = surfaceElevated,
    onSurfaceVariant = mutedText,
    surfaceContainer = surface,
    surfaceContainerHigh = surfaceElevated,
    outline = borderStrong,
    outlineVariant = border,
    error = danger,
    onError = onDanger,
    errorContainer = dangerContainer,
    onErrorContainer = onDangerContainer,
)
