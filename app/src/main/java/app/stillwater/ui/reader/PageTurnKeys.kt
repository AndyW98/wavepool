package app.stillwater.ui.reader

import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch

enum class PageTurn { NEXT, PREVIOUS }

/** Which hardware keys turn pages. Bluetooth page-turn pedals present themselves as a keyboard. */
object PageTurnKeys {
    /** The page turn for [keyCode], or null when the key isn't a page-turn key. [swapped] reverses the directions. */
    fun actionFor(keyCode: Int, swapped: Boolean): PageTurn? {
        val turn = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> PageTurn.NEXT
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP -> PageTurn.PREVIOUS
            else -> return null
        }
        if (!swapped) return turn
        return if (turn == PageTurn.NEXT) PageTurn.PREVIOUS else PageTurn.NEXT
    }

    /** The page to show after [turn] from [current]; never before the first or past the last. */
    fun target(current: Int, pageCount: Int, turn: PageTurn): Int =
        (current + if (turn == PageTurn.NEXT) 1 else -1).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
}

/**
 * Turns pages on key presses while this node (or a child) has focus, so text fields and dialogs
 * keep their own keys. Only the initial key-down counts: a held key's repeats are ignored.
 * [current] reads the page in view; [goTo] shows a page.
 */
@Composable
internal fun Modifier.pageTurnKeys(
    pageCount: Int, swapped: Boolean, current: () -> Int, goTo: suspend (Int) -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    return pageTurnKeys(swapped) { turn ->
        val from = current()
        val to = PageTurnKeys.target(from, pageCount, turn)
        if (to != from) scope.launch { goTo(to) }
    }
}

/**
 * The same key handling for layouts that step by more than a page (half pages, two pages): [onTurn] gets the
 * direction, already reversed when [swapped], and the layout decides what a turn means.
 */
@Composable
internal fun Modifier.pageTurnKeys(swapped: Boolean, onTurn: (PageTurn) -> Unit): Modifier {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    return this.focusRequester(focus).focusable().onPreviewKeyEvent { event ->
        val turn = PageTurnKeys.actionFor(event.key.nativeKeyCode, swapped) ?: return@onPreviewKeyEvent false
        // Consume repeats and key-ups of our keys too, so they don't scroll or click anything.
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) onTurn(turn)
        true
    }
}

internal suspend fun LazyListState.showPage(index: Int) = scrollToItem(index)
