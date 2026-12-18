package app.stillwater.ui.theme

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

    val control = RoundedCornerShape(md)
    val segment = RoundedCornerShape(sm)
    val card = RoundedCornerShape(lg)
}

object SwBorder {
    /** Every control and card outline: a 1dp line in [Sw.Hairline] (resting) or [Sw.BorderStrong] (focus, open). */
    val width = 1.dp
}

object SwSize {
    /** Minimum touch target for anything tappable (Material / Android accessibility guidance). */
    val minTouch = 48.dp
    /** Visible height of a compact control; its touch target is still [minTouch]. */
    val control = 36.dp
    val icon = 18.dp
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
