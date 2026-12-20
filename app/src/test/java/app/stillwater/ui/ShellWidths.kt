package app.stillwater.ui

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass

/**
 * The widths the shell is checked at (#149, and #150's responsive QA builds on these): a phone or folded Fold in
 * portrait (compact), an unfolded Fold in portrait (medium), and a tablet or unfolded Fold in landscape (expanded).
 * Use [qualifiers] in `@Config(qualifiers = ...)` via the matching constant and pass [widthClass] to `StillwaterRoot`.
 */
enum class ShellWidth(val widthClass: WindowWidthSizeClass, val qualifiers: String) {
    COMPACT(WindowWidthSizeClass.Compact, COMPACT_QUALIFIERS),
    MEDIUM(WindowWidthSizeClass.Medium, MEDIUM_QUALIFIERS),
    EXPANDED(WindowWidthSizeClass.Expanded, EXPANDED_QUALIFIERS),
}

/** Phone portrait, or a folded Fold. */
const val COMPACT_QUALIFIERS = "w412dp-h900dp-port-mdpi"

/** An unfolded book-style foldable in portrait (600–840dp). */
const val MEDIUM_QUALIFIERS = "w673dp-h841dp-port-mdpi"

/** A large tablet, or an unfolded Fold, in landscape. */
const val EXPANDED_QUALIFIERS = "w1280dp-h800dp-land-mdpi"
