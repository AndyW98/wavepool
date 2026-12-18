package app.stillwater.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.stillwater.ui.theme.Sw
import app.stillwater.ui.theme.SwBorder
import app.stillwater.ui.theme.SwRadius
import app.stillwater.ui.theme.SwSize
import app.stillwater.ui.theme.SwSpace

/*
 * The compact Wavepool controls. Each keeps a 48dp touch target while drawing a smaller, bordered shape,
 * and exposes a role and state to TalkBack. Colours come from Sw.*, sizes from SwSpace/SwRadius/SwSize.
 */

/** A card: card surface, 1dp hairline border, 10dp corners. The grouped container for settings rows. */
@Composable
fun SwCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = SwSpace.lg, vertical = SwSpace.md),
    spacing: androidx.compose.ui.unit.Dp = SwSpace.xs,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = Sw.Card, shape = SwRadius.card, border = BorderStroke(SwBorder.width, Sw.Border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(contentPadding), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

/**
 * A setting: title and optional supporting text on the left, a control on the right. Use [SwToggleRow] for
 * on/off settings so the whole row is the switch.
 */
@Composable
fun SwSettingRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = SwSize.minTouch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = SwSpace.md, top = SwSpace.xs, bottom = SwSpace.xs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Sw.Text)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted) }
        }
        trailing()
    }
}

/**
 * An on/off setting. The whole row toggles (one TalkBack stop: "title, subtitle, switch, on"), so the
 * touch target is the row, not just the switch thumb.
 */
@Composable
fun SwToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    SwSettingRow(
        title, subtitle = subtitle,
        modifier = modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    ) {
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/**
 * A segmented control for a short single choice (2–5 options). Each segment is a radio button in a
 * selectable group: 48dp tall to touch, drawn as a 36dp bordered track with the selected segment filled.
 */
@Composable
fun <T> SwSegmented(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Read by TalkBack before the options, e.g. "Double-tap to skip". */
    contentDescription: String? = null,
) {
    val track = Sw.Sidebar
    val border = Sw.Border
    val fill = Sw.AccentDeep
    val fillBorder = Sw.Accent.copy(alpha = .45f)
    Row(
        modifier
            .height(IntrinsicSize.Min)
            .semantics { contentDescription?.let { this.contentDescription = it } }
            .selectableGroup()
            .alpha(if (enabled) 1f else .5f)
            .drawBehind {
                val inset = (size.height - SwSize.control.toPx()).coerceAtLeast(0f) / 2
                val r = CornerRadius(SwRadius.md.toPx())
                drawRoundRect(track, Offset(0f, inset), Size(size.width, size.height - inset * 2), r)
                drawRoundRect(
                    border, Offset(0f, inset), Size(size.width, size.height - inset * 2), r,
                    style = Stroke(SwBorder.width.toPx()),
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                Modifier
                    .heightIn(min = SwSize.minTouch)
                    .widthIn(min = SwSize.minTouch)
                    .selectable(isSelected, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(option) })
                    .drawBehind {
                        if (!isSelected) return@drawBehind
                        val pad = 3.dp.toPx()
                        val inset = (size.height - SwSize.control.toPx()).coerceAtLeast(0f) / 2 + pad
                        val r = CornerRadius(SwRadius.sm.toPx())
                        val topLeft = Offset(pad, inset)
                        val box = Size(size.width - pad * 2, size.height - inset * 2)
                        drawRoundRect(fill, topLeft, box, r)
                        drawRoundRect(fillBorder, topLeft, box, r, style = Stroke(SwBorder.width.toPx()))
                    }
                    .padding(horizontal = SwSpace.md),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(option), maxLines = 1,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) Sw.Text else Sw.TextDim,
                )
            }
        }
    }
}

/**
 * The anchor of a compact select: "label · value ⌄" in a 36dp bordered pill with a 48dp touch target.
 * The label part is dimmed; the whole text is one node, so `"$label$separator$value"` is what tests and
 * TalkBack read, followed by the expanded/collapsed state.
 */
@Composable
fun SwSelectButton(
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    separator: String = " · ",
    enabled: Boolean = true,
    expanded: Boolean = false,
    /** Fill the available width (forms) instead of wrapping the text (toolbars). */
    fill: Boolean = false,
) {
    val text = buildAnnotatedString {
        if (label != null) {
            withStyle(SpanStyle(color = Sw.TextDim)) { append(label); append(separator) }
        }
        append(value)
    }
    Box(
        modifier
            .heightIn(min = SwSize.minTouch)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .clickable(enabled = enabled, role = Role.DropdownList, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .then(if (fill) Modifier.fillMaxWidth() else Modifier)
                .heightIn(min = SwSize.control)
                .border(SwBorder.width, if (expanded) Sw.BorderStrong else Sw.Border, SwRadius.control)
                .alpha(if (enabled) 1f else .5f)
                .padding(start = SwSpace.md, end = SwSpace.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = Sw.Text,
                modifier = if (fill) Modifier.weight(1f) else Modifier.weight(1f, fill = false),
            )
            Icon(
                Icons.Rounded.ExpandMore, null, tint = Sw.TextDim,
                modifier = Modifier.padding(start = SwSpace.xs).size(SwSize.icon),
            )
        }
    }
}

/** A compact select with its own menu: [SwSelectButton] plus a bordered drop-down holding [menu]. */
@Composable
fun SwSelect(
    value: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    separator: String = " · ",
    enabled: Boolean = true,
    fill: Boolean = false,
    menu: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier) {
        SwSelectButton(
            value, onClick = { onExpandedChange(true) }, label = label, separator = separator,
            enabled = enabled, expanded = expanded, fill = fill,
        )
        SwMenu(expanded, onDismissRequest = { onExpandedChange(false) }, content = menu)
    }
}

/** A single choice from [options] in a compact select; the selected row is checked. */
@Composable
fun <T> SwSelect(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    optionLabel: (T) -> String,
    modifier: Modifier = Modifier,
    label: String? = null,
    separator: String = " · ",
    value: String = optionLabel(selected),
    enabled: Boolean = true,
    fill: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    SwSelect(value, open, { open = it }, modifier, label, separator, enabled, fill) {
        options.forEach { option ->
            SwMenuItem(optionLabel(option), selected = option == selected, onClick = { open = false; onSelect(option) })
        }
    }
}

/** The drop-down surface for selects and overflow menus: elevated surface, hairline border, compact corners. */
@Composable
fun SwMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = expanded, onDismissRequest = onDismissRequest, modifier = modifier,
        shape = SwRadius.card, containerColor = Sw.Elevated,
        border = BorderStroke(SwBorder.width, Sw.Border),
        content = content,
    )
}

/**
 * A menu row. With [selected] non-null it is a choice: a check marks the selected one (others keep the
 * space so labels line up) and TalkBack hears "selected".
 */
@Composable
fun SwMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    supporting: String? = null,
    enabled: Boolean = true,
) {
    DropdownMenuItem(
        text = {
            Column {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim) }
            }
        },
        onClick = onClick,
        enabled = enabled,
        leadingIcon = selected?.let { isSelected ->
            {
                if (isSelected) Icon(Icons.Rounded.Check, null, tint = Sw.Accent, modifier = Modifier.size(SwSize.icon))
                else Spacer(Modifier.size(SwSize.icon))
            }
        },
        modifier = modifier.semantics { if (selected != null) this.selected = selected },
    )
}
