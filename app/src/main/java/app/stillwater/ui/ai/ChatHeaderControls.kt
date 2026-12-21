package app.stillwater.ui.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.ContextBreakdown
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ui.components.SwMenu
import app.stillwater.ui.theme.Sw

/**
 * #158: the chat header's globe. One tap opens the sandbox's browser (the workspace's Browser tab). When the
 * browser can't open it stays visible but looks and reads as disabled, and a tap says why instead of doing
 * nothing; it never bypasses the sandbox's rules. [refusal] is null when the browser can open.
 */
@Composable
internal fun ChatBrowserGlobe(refusal: String?, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    var why by remember { mutableStateOf(false) }
    Box(modifier) {
        ChatIconTooltip("Sandbox browser") {
            IconButton(
                onClick = { if (refusal == null) onOpen() else why = true },
                modifier = Modifier.semantics {
                    contentDescription = "Sandbox browser"
                    if (refusal != null) {
                        disabled()
                        stateDescription = refusal
                    }
                },
            ) {
                Icon(
                    Icons.Outlined.Language, null,
                    tint = if (refusal == null) Sw.TextDim else Sw.TextMuted.copy(alpha = .6f),
                )
            }
        }
        SwMenu(expanded = why && refusal != null, onDismissRequest = { why = false }) {
            Text(
                refusal.orEmpty(), Modifier.widthIn(max = 260.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
            )
        }
    }
}

/** #161: what the composer's round button does right now. */
internal enum class SendState { SEND, DISABLED, STOP }

/** #161: a circular up-arrow Send (or Stop while a reply runs) in a 48dp target with a 36dp disc, inset from the edges. */
@Composable
internal fun ChatSendButton(state: SendState, onSend: () -> Unit, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val label = if (state == SendState.STOP) "Stop" else "Send"
    val active = state != SendState.DISABLED
    IconButton(
        onClick = if (state == SendState.STOP) onStop else onSend,
        enabled = active,
        modifier = modifier.size(48.dp).semantics {
            contentDescription = label
            if (state == SendState.DISABLED) stateDescription = "Type a message to send"
        },
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape)
                .background(if (active) Sw.Accent else Sw.Hairline),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (state == SendState.STOP) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward, null,
                Modifier.size(20.dp), tint = if (active) Sw.OnAccent else Sw.TextMuted,
            )
        }
    }
}

/** #160: the context wheel; a tap opens a compact table of what the app measures (see [contextTable]). */
@Composable
internal fun ChatContextWheel(
    breakdown: ContextBreakdown, limit: Int?, stagedImages: Int, last: AgentEvent.Context?,
) {
    var open by remember { mutableStateOf(false) }
    val table = contextTable(breakdown, limit, stagedImages, last)
    Box {
        IconButton(onClick = { open = true }) {
            val ratio = limit?.let { (breakdown.total.toDouble() / it).coerceIn(0.0, 1.0).toFloat() } ?: 0f
            CircularProgressIndicator(
                progress = { ratio },
                modifier = Modifier.size(22.dp).semantics {
                    contentDescription = "Context usage"
                    stateDescription = table.spoken()
                },
                color = if (ratio >= 0.9f) Sw.Warning else Sw.Accent,
                trackColor = Sw.Hairline,
                strokeWidth = 3.dp,
            )
        }
        SwMenu(expanded = open, onDismissRequest = { open = false }) {
            Column(Modifier.widthIn(min = 200.dp, max = 280.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Context usage", style = MaterialTheme.typography.titleSmall)
                table.warning?.let { Text(it, color = Sw.Warning, style = MaterialTheme.typography.bodySmall) }
                ContextRows(table.summary, Modifier.padding(top = 6.dp))
                Text("Breakdown", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelMedium, color = Sw.TextDim)
                ContextRows(table.breakdown)
                table.notes.forEach { Text(it, Modifier.padding(top = 6.dp), color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun ContextRows(rows: List<ContextRow>, modifier: Modifier = Modifier) {
    Column(modifier) {
        rows.forEach { row ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "${row.label}: ${row.value}" },
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(row.label, Modifier.padding(end = 12.dp), color = Sw.TextDim, style = MaterialTheme.typography.bodyMedium)
                Text(
                    row.value, textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium,
                    color = if (row.value == UNKNOWN) Sw.TextMuted else Sw.Text,
                )
            }
        }
    }
}

/** #158: why the sandbox browser can't open from the chat, or null when it can. Reuses the owner-browser rule (#26). */
internal fun browserEntryRefusal(
    supported: Boolean,
    sandboxName: String?,
    settings: app.stillwater.ai.sandbox.SandboxSettings?,
): String? = when {
    !supported -> BrowserActions.UNSUPPORTED
    sandboxName == null || settings == null -> "This chat’s sandbox is unavailable."
    else -> app.stillwater.ai.sandbox.SandboxPolicy.ownerBrowserRefusal(sandboxName, settings)
}
