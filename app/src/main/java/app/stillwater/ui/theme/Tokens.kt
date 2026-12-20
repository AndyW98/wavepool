package app.stillwater.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Layout tokens for the compact Wavepool design system. Colours stay in [SwPalette] / [Sw]; these are the
 * sizes every shared control in `ui/components` is built from, so screens line up without per-screen numbers.
 */
object SwSpace {
    /** Hairline gaps: an icon and its label inside a compact control. */
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object SwRadius {
    /** Segments inside a segmented control, menu rows. */
    val sm = 6.dp
    /** Compact controls: selects, segmented tracks, small buttons. */
    val md = 8.dp
    /** Cards and grouped rows. */
    val lg = 10.dp
    /** Sheets and dialogs. */
    val xl = 14.dp
    /** Top corners of bottom sheets and the chat bar. */
    val sheet = 16.dp
    /** The chat composer container. */
    val composer = 18.dp
    /** Sidebar sandbox tiles. */
    val tile = 12.dp

    val control = RoundedCornerShape(md)
    val segment = RoundedCornerShape(sm)
    val card = RoundedCornerShape(lg)
}

object SwBorder {
    /** Every control and card outline: a 1dp line in [Sw.Hairline] (resting) or [Sw.BorderStrong] (focus, open). */
    val width = 1.dp
    /** The warning edge on an approval sheet (a left bar). */
    val approvalBar = 3.dp
    /** The warning border of the in-chat approval card. */
    val approvalCard = 2.dp
}

object SwSize {
    /** Minimum touch target for anything tappable (Material / Android accessibility guidance). */
    val minTouch = 48.dp
    /** Visible height of a compact control; its touch target is still [minTouch]. */
    val control = 36.dp
    val icon = 18.dp
    /** Icons in the header and the composer. */
    val iconBar = 20.dp
}

/**
 * Motion tokens (proposals from `iteration-11-design.md`, to tune on a device). Every transition is
 * interruptible. When the system's animator scale is 0 (see `rememberReducedMotion()`), use [reduced] durations
 * or skip the animation: no slides or crossfades, state changes immediate.
 */
object SwMotion {
    /** Press and state feedback (ripple, toggle, segment colour change). */
    const val FEEDBACK_MS = 100
    /** Small state change: expand a task card, show a chip. */
    const val SMALL_MS = 150
    /** Sheet or sidebar enter. */
    const val ENTER_MS = 250
    /** Sheet or sidebar exit. */
    const val EXIT_MS = 200
    /** Content swap (Files and Browser, chat switch): crossfade, no slide. */
    const val SWAP_MS = 120

    val standard: Easing = FastOutSlowInEasing
    val emphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val emphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    fun <T> feedback(): TweenSpec<T> = tween(FEEDBACK_MS, easing = standard)
    fun <T> small(): TweenSpec<T> = tween(SMALL_MS, easing = standard)
    fun <T> enter(): TweenSpec<T> = tween(ENTER_MS, easing = emphasizedDecelerate)
    fun <T> exit(): TweenSpec<T> = tween(EXIT_MS, easing = emphasizedAccelerate)
    fun <T> swap(): TweenSpec<T> = tween(SWAP_MS, easing = LinearEasing)

    /** Workspace drag release: settles without overshoot. */
    fun <T> settle(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)

    /** Duration to use for [normalMs] under the owner's reduced-motion setting: 0 means "jump to the end". */
    fun duration(normalMs: Int, reduced: Boolean): Int = if (reduced) 0 else normalMs
}

/** WCAG 2.x contrast maths, used by the palette contrast tests and safe to call from UI code. */
object Contrast {
    /** WCAG AA for body text. */
    const val AA_BODY = 4.5
    /** WCAG AA for large text (18sp, or 14sp bold) and for control outlines/icons. */
    const val AA_LARGE = 3.0

    fun relativeLuminance(color: Color): Double {
        fun channel(c: Float): Double {
            val v = c.toDouble()
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    /** The contrast ratio between two opaque colours, from 1.0 (same) to 21.0 (black on white). */
    fun ratio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
