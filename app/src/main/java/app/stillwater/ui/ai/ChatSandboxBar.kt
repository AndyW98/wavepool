package app.stillwater.ui.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.settings.sandboxSummary
import app.stillwater.ui.theme.Sw

/** The sandbox a chat belongs to: a null `sandboxId` (or one no longer listed) is Default. */
internal fun chatSandbox(chat: AiChatEntity, sandboxes: List<SandboxEntity>): SandboxEntity? =
    sandboxes.firstOrNull { it.id == (chat.sandboxId ?: Sandboxes.DEFAULT_ID) }
        ?: sandboxes.firstOrNull { it.id == Sandboxes.DEFAULT_ID }

/**
 * The chat's sandbox at the top of the conversation: its name, a one-line summary of what the assistant may
 * do there, and a menu to move the chat to another sandbox (from the next message), make a new one, or open
 * Settings › AI › Sandboxes to change, rename or delete them.
 */
@Composable
internal fun ChatSandboxBar(
    chat: AiChatEntity,
    sandboxes: List<SandboxEntity>,
    enabled: Boolean,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val current = chatSandbox(chat, sandboxes) ?: return
    var open by remember { mutableStateOf(false) }
    Column {
        Box {
            TextButton(enabled = enabled, onClick = { open = true }) {
                Text("Sandbox: ${current.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.padding(start = 2.dp).size(18.dp))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                sandboxes.forEach { sandbox ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(sandbox.name)
                                Text(sandboxSummary(sandbox), style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                            }
                        },
                        leadingIcon = {
                            if (sandbox.id == current.id) Icon(Icons.Rounded.Check, "Current sandbox", tint = Sw.Accent)
                            else Spacer(Modifier.size(24.dp))
                        },
                        onClick = {
                            open = false
                            if (sandbox.id != current.id) onPick(sandbox.id)
                        },
                    )
                }
                HorizontalDivider(color = Sw.Hairline)
                DropdownMenuItem(text = { Text("New sandbox…") }, onClick = { open = false; onNew() })
                DropdownMenuItem(text = { Text("Sandbox settings") }, onClick = { open = false; onOpenSettings() })
            }
        }
        Text(
            sandboxSummary(current), Modifier.padding(start = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = Sw.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (current.onDeviceOnly) OnDeviceOnlyBadge()
    }
}

/** Shown in a chat whose sandbox allows only the on-device model (#24). */
@Composable
internal fun OnDeviceOnlyBadge() {
    Row(
        Modifier.padding(start = 12.dp, bottom = 4.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(16.dp), tint = Sw.Accent)
        Text(
            ON_DEVICE_CHAT_NOTE, Modifier.padding(start = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = Sw.Accent,
        )
    }
}

internal const val ON_DEVICE_CHAT_NOTE = "On-device model only: nothing in this chat is sent to a cloud model"
