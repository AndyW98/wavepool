package app.stillwater.ui.reader

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How the reader lays pages out. SCROLL is the original continuous scroll. */
enum class ReadingMode(val label: String) {
    SCROLL("Scroll"),
    HALF_PAGE("Half pages"),
    TWO_UP("Two pages"),
}

/** What is on screen at one [PageSequencer] step. Page numbers are 0-based. */
sealed interface PageView {
    /** One page (SCROLL: the page at the top). */
    data class Single(val page: Int) : PageView

    /** Half-page mode: the top half of [top] above the bottom half of [bottom]. Equal pages mean one whole page. */
    data class Halves(val top: Int, val bottom: Int) : PageView

    /** Two-up mode: [left] and, unless the page count is odd and this is the last spread, [right]. */
    data class Spread(val left: Int, val right: Int?) : PageView
}

/**
 * The order pages are shown in for each [ReadingMode], as plain numbers. A step is one turn.
 *
 * - SCROLL: step n is page n.
 * - HALF_PAGE: step 2n shows page n whole (top half over bottom half). Turning replaces the half you've
 *   finished: step 2n+1 shows the top of page n+1 over the bottom of page n. The next turn replaces the
 *   bottom half, giving step 2n+2. So a document of N pages takes 2N-1 steps.
 * - TWO_UP: step n shows pages 2n and 2n+1 (pages 1-2, then 3-4, ...). An odd last page is shown alone.
 *
 * Steps never go before the first or past the last.
 */
class PageSequencer(pageCount: Int, val mode: ReadingMode) {
    val pageCount: Int = pageCount.coerceAtLeast(1)

    val stepCount: Int = when (mode) {
        ReadingMode.SCROLL -> this.pageCount
        ReadingMode.HALF_PAGE -> 2 * this.pageCount - 1
        ReadingMode.TWO_UP -> (this.pageCount + 1) / 2
    }

    fun clamp(step: Int): Int = step.coerceIn(0, stepCount - 1)

    /** The step that shows [page] (in HALF_PAGE, with it whole). */
    fun stepFor(page: Int): Int {
        val p = page.coerceIn(0, pageCount - 1)
        return clamp(
            when (mode) {
                ReadingMode.SCROLL -> p
                ReadingMode.HALF_PAGE -> 2 * p
                ReadingMode.TWO_UP -> p / 2
            },
        )
    }

    /** The page the reader is on at [step]: the one being finished (HALF_PAGE) or the left one (TWO_UP). */
    fun pageOf(step: Int): Int = when (mode) {
        ReadingMode.SCROLL -> clamp(step)
        ReadingMode.HALF_PAGE -> clamp(step) / 2
        ReadingMode.TWO_UP -> clamp(step) * 2
    }

    fun view(step: Int): PageView {
        val s = clamp(step)
        return when (mode) {
            ReadingMode.SCROLL -> PageView.Single(s)
            ReadingMode.HALF_PAGE -> {
                val page = s / 2
                PageView.Halves(top = if (s % 2 == 0) page else page + 1, bottom = page)
            }
            ReadingMode.TWO_UP -> PageView.Spread(s * 2, (s * 2 + 1).takeIf { it < pageCount })
        }
    }

    fun next(step: Int): Int = clamp(clamp(step) + 1)
    fun previous(step: Int): Int = clamp(clamp(step) - 1)
    fun turn(step: Int, turn: PageTurn): Int = if (turn == PageTurn.NEXT) next(step) else previous(step)
}

/**
 * Where each page is split in half-page mode, as a fraction of the page's height (the top part ends there).
 * Pages never moved sit at the middle. Kept inside [MIN]..[MAX] so neither half can vanish.
 */
class HalfDividers private constructor(private val byPage: Map<Int, Float>) {
    fun get(page: Int): Float = byPage[page] ?: DEFAULT

    fun with(page: Int, fraction: Float): HalfDividers {
        val f = fraction.coerceIn(MIN, MAX)
        return HalfDividers(if (f == DEFAULT) byPage - page else byPage + (page to f))
    }

    /** `page:fraction` pairs separated by commas; only pages that were moved. */
    fun encode(): String = byPage.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }

    override fun equals(other: Any?) = other is HalfDividers && other.byPage == byPage
    override fun hashCode() = byPage.hashCode()

    companion object {
        const val DEFAULT = 0.5f
        const val MIN = 0.2f
        const val MAX = 0.8f
        val None = HalfDividers(emptyMap())

        /** Reads [encode]'s format, skipping anything malformed. */
        fun decode(text: String?): HalfDividers {
            if (text.isNullOrBlank()) return None
            val map = text.split(',').mapNotNull { pair ->
                val parts = pair.split(':')
                if (parts.size != 2) return@mapNotNull null
                val page = parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
                val fraction = parts[1].toFloatOrNull()?.takeIf { it.isFinite() && it != DEFAULT } ?: return@mapNotNull null
                page to fraction.coerceIn(MIN, MAX)
            }.toMap()
            return HalfDividers(map)
        }
    }
}

/** Whether two pages fit side by side: the screen is wider than it is tall (landscape, or an unfolded Fold). */
fun twoUpFits(widthPx: Int, heightPx: Int): Boolean = widthPx > heightPx

/** The layout actually used: TWO_UP falls back to scrolling when the screen is too narrow for it. */
fun effectiveMode(chosen: ReadingMode, widthPx: Int, heightPx: Int): ReadingMode =
    if (chosen == ReadingMode.TWO_UP && !twoUpFits(widthPx, heightPx)) ReadingMode.SCROLL else chosen

/**
 * The reading layout, remembered on this device (small preferences, no database): the chosen mode for all
 * documents, and each document's half-page dividers under [fileKey].
 */
class ReaderLayoutPrefs(context: Context, fileKey: String) {
    private val prefs = context.getSharedPreferences("reader_layout", Context.MODE_PRIVATE)
    private val dividerKey = "dividers:$fileKey"
    private val _mode = MutableStateFlow(
        runCatching { ReadingMode.valueOf(prefs.getString("mode", "")!!) }.getOrDefault(ReadingMode.SCROLL),
    )
    private val _dividers = MutableStateFlow(HalfDividers.decode(prefs.getString(dividerKey, null)))
    val mode: StateFlow<ReadingMode> = _mode.asStateFlow()
    val dividers: StateFlow<HalfDividers> = _dividers.asStateFlow()

    fun setMode(mode: ReadingMode) { prefs.edit().putString("mode", mode.name).apply(); _mode.value = mode }

    fun setDivider(page: Int, fraction: Float) {
        val next = _dividers.value.with(page, fraction)
        prefs.edit().putString(dividerKey, next.encode()).apply()
        _dividers.value = next
    }
}
