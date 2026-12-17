package app.stillwater.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.stillwater.ui.theme.Sw
import app.stillwater.versions.InkLayer
import app.stillwater.versions.VersionNode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.roundToInt

/** Taps in the left part of the screen turn back; anywhere else turns forward. */
private const val TAP_BACK_ZONE = 0.3f

/**
 * Half-page and two-page layouts: a turn replaces what you've finished instead of scrolling ([PageSequencer]
 * decides what is on screen). Pages are the same [Page]s as in the scrolling layout, only cropped or laid
 * side by side, so ink is captured and drawn in the same page coordinates as always: a crop only moves and
 * clips the page, it never rescales the ink canvas.
 *
 * Turns come from pedals and keys ([pageTurnKeys], so `swapPageTurn` applies) and from taps while not drawing.
 */
@Composable
internal fun <S> PagedPages(
    vm: PdfReaderViewModel<S>, ready: ReaderState.Ready, version: VersionNode?, draft: InkLayer<S>, ink: PageInk<S>?,
    swapPageTurn: Boolean, mode: ReadingMode, dividers: HalfDividers,
    overlay: PageOverlay? = null, follow: androidx.compose.runtime.State<FollowRequest?>? = null,
    /** A turn that can't move: forward at the end (reported as the last page) or back at the start (page one). */
    onEdge: ((forward: Boolean, page: Int, pageCount: Int) -> Unit)? = null,
    onDivider: (Int, Float) -> Unit,
) {
    val seq = remember(ready.pageCount, mode) { PageSequencer(ready.pageCount, mode) }
    var step by remember(seq) { mutableIntStateOf(seq.stepFor(ready.currentPage)) }
    // Playing along: turn when the music reaches a line that isn't on screen (forwards only; see PlayAlongFollow).
    val request = follow?.value
    LaunchedEffect(request, seq) {
        val r = request ?: return@LaunchedEffect
        PlayAlongFollow.turnFor(seq, step, r.page, r.y, dividers, r.jump)?.let { step = it }
    }
    LaunchedEffect(seq) { snapshotFlow { step }.distinctUntilChanged().collect { vm.onPageVisible(seq.pageOf(it)) } }
    val turn: (PageTurn) -> Unit = { t ->
        val next = seq.turn(step, t)
        if (next != step) step = next
        else onEdge?.invoke(t == PageTurn.NEXT, if (t == PageTurn.NEXT) ready.pageCount - 1 else 0, ready.pageCount)
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Sw.Rail).clipToBounds().pageTurnKeys(swapPageTurn, turn),
    ) {
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        val zoom = rememberTransformableState { _, zoomChange, pan, _ ->
            scale = (scale * zoomChange).coerceIn(1f, 4f)
            val maxX = (scale - 1f) * widthPx / 2f
            val maxY = (scale - 1f) * heightPx / 2f
            offsetX = (offsetX + pan.x).coerceIn(-maxX, maxX)
            offsetY = (offsetY + pan.y).coerceIn(-maxY, maxY)
        }
        val tapsTurn = ink?.input != true
        Box(
            Modifier.fillMaxSize()
                .transformable(zoom, canPan = { scale > 1f })
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offsetX; translationY = offsetY }
                .then(
                    // While drawing, the canvas owns touches; turn with the pedal or keys.
                    if (tapsTurn) Modifier.pointerInput(Unit) {
                        detectTapGestures { at ->
                            turn(if (at.x < size.width * TAP_BACK_ZONE) PageTurn.PREVIOUS else PageTurn.NEXT)
                        }
                    } else Modifier,
                ),
        ) {
            when (val view = seq.view(step)) {
                is PageView.Single -> Unit // SCROLL is laid out by ScrollPages
                is PageView.Halves -> HalfStack(
                    vm, view, widthPx, version, draft, ink, dividers, onDivider, overlay,
                )
                is PageView.Spread -> FitLayout(vertical = false, geometry = remember { FitGeometry() }) {
                    SpreadPage(vm, view.left, widthPx / 2, version, draft, ink, overlay)
                    if (view.right != null) SpreadPage(vm, view.right, widthPx / 2, version, draft, ink, overlay)
                }
            }
        }
    }
}

@Composable
private fun <S> SpreadPage(
    vm: PdfReaderViewModel<S>, index: Int, widthPx: Int, version: VersionNode?, draft: InkLayer<S>, ink: PageInk<S>?,
    overlay: PageOverlay?,
) = Box(Modifier.fillMaxWidth()) {
    Page(vm, index, widthPx, version, draft.strokes[index].orEmpty(), draft.erased[index].orEmpty(), ink, overlay)
}

/**
 * Top part of [top] above a movable divider above the bottom part of [bottom]. Dragging the divider changes
 * the split of the page being finished ([PageView.Halves.bottom]) and is remembered for it.
 */
@Composable
private fun <S> HalfStack(
    vm: PdfReaderViewModel<S>, view: PageView.Halves, widthPx: Int, version: VersionNode?, draft: InkLayer<S>,
    ink: PageInk<S>?, dividers: HalfDividers, onDivider: (Int, Float) -> Unit, overlay: PageOverlay?,
) {
    val geometry = remember { FitGeometry() }
    val topDivider = dividers.get(view.top)
    val bottomDivider = dividers.get(view.bottom)
    val topRetry = remember(view.top) { mutableIntStateOf(0) }
    val bottomRetry = remember(view.bottom) { mutableIntStateOf(0) }
    geometry.topFraction = topDivider
    FitLayout(vertical = true, geometry = geometry) {
        Box(Modifier.fillMaxWidth().cropped(0f, topDivider)) {
            Page(vm, view.top, widthPx, version, draft.strokes[view.top].orEmpty(), draft.erased[view.top].orEmpty(), ink, overlay,
                retryAlignment = retryAt(topDivider / 2f), retry = topRetry)
        }
        DividerHandle(view.bottom, bottomDivider, geometry, onDivider)
        Box(Modifier.fillMaxWidth().cropped(bottomDivider, 1f)) {
            Page(vm, view.bottom, widthPx, version, draft.strokes[view.bottom].orEmpty(), draft.erased[view.bottom].orEmpty(), ink, overlay,
                retryAlignment = retryAt((1f + bottomDivider) / 2f), retry = if (view.bottom == view.top) topRetry else bottomRetry)
        }
    }
}

/** Places the retry button at the center of the visible crop, measured against the full page. */
private fun retryAt(pageFraction: Float) = Alignment { size, space, _ ->
    IntOffset((space.width - size.width) / 2, (space.height * pageFraction - size.height / 2f).roundToInt())
}

@Composable
private fun DividerHandle(page: Int, fraction: Float, geometry: FitGeometry, onDivider: (Int, Float) -> Unit) {
    val current by rememberUpdatedState(fraction)
    Box(
        Modifier.fillMaxWidth().height(DIVIDER_HEIGHT)
            .semantics { contentDescription = "Page divider: drag to move" }
            .pointerInput(page) {
                detectVerticalDragGestures { change, dy ->
                    change.consume()
                    // dy is in this layer's own pixels, the same as the page height measured by FitLayout.
                    val full = geometry.pageHeight
                    if (full > 0f) onDivider(page, current + dy / full)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(Sw.Accent))
        Box(Modifier.width(48.dp).height(6.dp).background(Sw.Accent, RoundedCornerShape(3.dp)))
    }
}

private val DIVIDER_HEIGHT = 20.dp

/** Filled in by [FitLayout] while measuring, read when a divider is dragged. */
private class FitGeometry {
    /** Divider fraction of the page in the top slot (set by the caller). */
    var topFraction = HalfDividers.DEFAULT

    /** The full height, in pixels, of a page at the stack's width. */
    var pageHeight = 0f
}

/** Shows only the part of the page from [from] to [to] (fractions of its height), keeping its width. */
private fun Modifier.cropped(from: Float, to: Float): Modifier = this.clipToBounds().layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val top = (placeable.height * from).roundToInt()
    val bottom = (placeable.height * to).roundToInt()
    layout(placeable.width, (bottom - top).coerceAtLeast(0)) { placeable.place(0, -top) }
}

/**
 * Lays [content] out in a column ([vertical]) or two side-by-side slots, each at full slot width, and shrinks
 * the lot (a visual scale of the layer, so touches and ink still map back) when it is taller than the screen.
 */
@Composable
private fun FitLayout(vertical: Boolean, geometry: FitGeometry, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier.fillMaxSize()) { measurables, c ->
        val w = c.maxWidth
        val h = c.maxHeight
        val slotW = if (vertical) w else w / 2
        val slot = Constraints(minWidth = slotW, maxWidth = slotW, minHeight = 0, maxHeight = Constraints.Infinity)
        val placeables = measurables.map { it.measure(slot) }
        val total = if (vertical) placeables.sumOf { it.height } else placeables.maxOfOrNull { it.height } ?: 0
        val contentW = if (vertical) slotW else slotW * 2
        val s = if (total > h && total > 0) h.toFloat() / total else 1f
        val x0 = ((w - contentW * s) / 2f).roundToInt()
        val y0 = ((h - total * s) / 2f).roundToInt()
        if (vertical && placeables.isNotEmpty()) geometry.pageHeight = placeables.first().height / geometry.topFraction
        layout(w, h) {
            var y = 0
            placeables.forEachIndexed { i, p ->
                val px = if (vertical) 0 else i * slotW
                p.placeWithLayer(x0 + (px * s).roundToInt(), y0 + ((if (vertical) y else 0) * s).roundToInt()) {
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin(0f, 0f)
                }
                if (vertical) y += p.height
            }
        }
    }
}
