package app.stillwater.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.stillwater.ui.theme.Sw

/**
 * Whether the reader's annotation toolbar is open. Opening it turns drawing on and closing it turns drawing off,
 * so there is one switch. It floats over the pages: nothing here feeds the pages' size, zoom or scroll.
 */
data class InkToolbarState(val open: Boolean = false) {
    fun toggled() = copy(open = !open)
    fun opened() = copy(open = true)
    fun closed() = copy(open = false)
}

/**
 * Whether ink is live: the toolbar is open on a document that can be drawn on and shown.
 */
fun inkActive(
    hasInk: Boolean, canDraw: Boolean, state: InkToolbarState, needsDevice: Boolean, inkLoading: Boolean,
): Boolean = hasInk && canDraw && state.open && !needsDevice && !inkLoading

/** The edge handle is offered wherever the toolbar could be used. */
fun handleVisible(hasInk: Boolean, canDraw: Boolean, needsDevice: Boolean): Boolean =
    hasInk && canDraw && !needsDevice

/** A small tab on a screen edge that shows or hides the toolbar. Sits over the page; takes no layout space. */
@Composable
internal fun BoxScope.ToolbarHandle(left: Boolean, open: Boolean, onToggle: () -> Unit) {
    val label = if (open) "Hide drawing tools" else "Show drawing tools"
    // The chevron points toward the edge when it will hide the toolbar, away from it when it will show it.
    val icon = if (left == open) Icons.Rounded.ChevronLeft else Icons.Rounded.ChevronRight
    val shape = if (left) RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp) else RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp)
    Box(
        Modifier
            .align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
            .alpha(if (open) 0.9f else 0.55f)
            .clip(shape)
            .background(Sw.Card)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onToggle)
            .padding(vertical = 18.dp, horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(20.dp), tint = Sw.TextDim) }
}
