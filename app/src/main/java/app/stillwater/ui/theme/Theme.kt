package app.stillwater.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val LocalSwPalette = staticCompositionLocalOf { Palettes.default }

/**
 * Theme tokens for the current [SwPalette]. Depth comes from stepped surfaces
 * (rail < sidebar < content < card < elevated), not shadows.
 */
object Sw {
    val Rail: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.rail
    val Sidebar: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.sidebar
    val Content: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.content
    val Card: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.card
    val CardHigh: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.cardHigh
    val Elevated: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.elevated
    val Hairline: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.hairline
    val Text: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.text
    val TextDim: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.textDim
    val TextMuted: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.textMuted
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.accent
    val AccentDeep: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.accentDeep
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.onAccent
    val Online: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.online
    val Offline: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.offline
    val Danger: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.danger
    val Warning: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.warning

    /** Resting outline of cards and compact controls (same as [Hairline]). */
    val Border: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.hairline
    /** Outline of an open, pressed or focused control: a step between the hairline and muted text. */
    val BorderStrong: Color @Composable @ReadOnlyComposable get() = LocalSwPalette.current.borderStrong
}

/**
 * The stronger outline (3:1 is the WCAG target for control boundaries). Palettes may set it explicitly; the
 * rest use a step between the hairline and muted text. `PaletteContrastTest` gates every palette.
 */
val SwPalette.borderStrong: Color get() = borderStrongOverride ?: lerp(hairline, textMuted, 0.55f)

private fun schemeFor(p: SwPalette): ColorScheme {
    val base = if (p.isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = p.accent, onPrimary = p.onAccent,
        primaryContainer = p.accentDeep, onPrimaryContainer = if (p.isDark) p.accent else p.text,
        secondary = p.textDim, onSecondary = p.rail,
        secondaryContainer = p.elevated, onSecondaryContainer = p.text,
        tertiary = p.warning,
        background = p.content, onBackground = p.text,
        surface = p.content, onSurface = p.text,
        surfaceVariant = p.card, onSurfaceVariant = p.textDim,
        surfaceContainerLowest = p.rail, surfaceContainerLow = p.sidebar,
        surfaceContainer = p.card, surfaceContainerHigh = p.cardHigh, surfaceContainerHighest = p.elevated,
        surfaceBright = p.elevated, surfaceDim = p.rail,
        inverseSurface = p.text, inverseOnSurface = p.rail,
        outline = p.textMuted, outlineVariant = p.hairline,
        error = p.danger, onError = if (p.isDark) p.rail else Color.White,
        scrim = Color(0xCC000000),
    )
}

private val base = Typography()

/**
 * Compact type scale (Linear/Primer-like): 14sp body with 20sp lines, 12sp captions, semibold titles.
 * Sizes stay in sp so the user's font scale still applies.
 */
private val typography = Typography(
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.2).sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 26.sp, letterSpacing = (-0.1).sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodyLarge = base.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodySmall = base.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = 0.sp),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(SwRadius.md),
    medium = RoundedCornerShape(SwRadius.lg),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

@Composable
fun StillwaterTheme(palette: SwPalette = Palettes.default, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSwPalette provides palette) {
        MaterialTheme(colorScheme = schemeFor(palette), typography = typography, shapes = shapes, content = content)
    }
}
