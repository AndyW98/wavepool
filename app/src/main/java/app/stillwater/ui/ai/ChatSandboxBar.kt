package app.stillwater.ui.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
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
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwMenu
import app.stillwater.ui.theme.Sw

/**
 * The sandbox a chat is bound to (#136): a null `sandboxId` (rows from before database 28) is Default. Null when the
 * chat's sandbox isn't listed: not loaded yet, or removed (see [sandboxRemoved]). Never another sandbox in its place.
 */
internal fun chatSandbox(chat: AiChatEntity, sandboxes: List<SandboxEntity>): SandboxEntity? =
    sandboxes.firstOrNull { it.id == (chat.sandboxId ?: Sandboxes.DEFAULT_ID) }

/**
 * #136: the chat's sandbox was deleted while the chat's row was still around. Such a chat is read-only. False while
 * the list hasn't loaded (it always holds Default once it has).
 */
internal fun sandboxRemoved(chat: AiChatEntity, sandboxes: List<SandboxEntity>): Boolean =
    sandboxes.isNotEmpty() && chatSandbox(chat, sandboxes) == null

/**
 * The chat's sandbox at the top of the conversation: its name and a one-line summary of what the assistant may do
 * there. A chat is bound to its sandbox for life (#136), so this is information, not a switch: its options start a
 * **New chat in another sandbox…** or open the sandbox's settings. A chat whose sandbox was removed says so, is
 * read-only, and offers **Continue in a new chat**.
 */
@Composable
internal fun ChatSandboxBar(
    chat: AiChatEntity,
    sandboxes: List<SandboxEntity>,
    enabled: Boolean,
    /** The chat's unsent draft is not empty: offer to bring it along. */
    hasDraft: Boolean,
    onNewChatIn: (sandboxId: String, carryDraft: Boolean) -> Unit,
    onNewSandbox: (carryDraft: Boolean) -> Unit,
    onContinue: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    if (sandboxRemoved(chat, sandboxes)) {
        Column(Modifier.padding(start = 12.dp, bottom = 4.dp)) {
            Text(SANDBOX_REMOVED, style = MaterialTheme.typography.bodyMedium, color = Sw.Danger)
            Text(
                SANDBOX_REMOVED_NOTE, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
            )
            TextButton(onClick = onContinue) { Text(CONTINUE_IN_NEW_CHAT) }
        }
        return
    }
    val current = chatSandbox(chat, sandboxes) ?: return
    var open by remember { mutableStateOf(false) }
    var picking by rememberSaveable(chat.id) { mutableStateOf(false) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Sandbox: ${current.name}",
                Modifier.weight(1f).padding(start = 12.dp),
                style = MaterialTheme.typography.bodyMedium, color = Sw.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box {
                IconButton(enabled = enabled, onClick = { open = true }) {
                    Icon(Icons.Rounded.MoreHoriz, "Sandbox options", tint = Sw.TextDim)
                }
                SwMenu(open, onDismissRequest = { open = false }) {
                    SwMenuItem(NEW_CHAT_IN_ANOTHER_SANDBOX, onClick = { open = false; picking = true })
                    SwMenuItem("Sandbox settings", onClick = { open = false; onOpenSettings() })
                }
            }
        }
        Text(
            sandboxSummary(current), Modifier.padding(start = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = Sw.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (current.onDeviceOnly) OnDeviceOnlyBadge()
    }
    if (picking) NewChatInSandboxDialog(
        current, sandboxes, hasDraft, onDismiss = { picking = false },
        onPick = { id, carry -> picking = false; onNewChatIn(id, carry) },
        onNewSandbox = { carry -> picking = false; onNewSandbox(carry) },
    )
}

/** #136: picks where **New chat in another sandbox…** starts the new chat. This chat stays where it is. */
@Composable
private fun NewChatInSandboxDialog(
    current: SandboxEntity,
    sandboxes: List<SandboxEntity>,
    hasDraft: Boolean,
    onDismiss: () -> Unit,
    onPick: (sandboxId: String, carryDraft: Boolean) -> Unit,
    onNewSandbox: (carryDraft: Boolean) -> Unit,
) {
    var carry by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New chat in another sandbox") },
        text = {
            Column {
                Text(
                    "This chat stays in ${current.name}. The new chat starts empty, and nothing this chat was " +
                        "allowed to do is copied.",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
                )
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    sandboxes.filter { it.id != current.id }.forEach { sandbox ->
                        SwMenuItem(
                            sandbox.name, supporting = sandboxSummary(sandbox),
                            onClick = { onPick(sandbox.id, hasDraft && carry) },
                        )
                    }
                    SwMenuItem("New sandbox…", onClick = { onNewSandbox(hasDraft && carry) })
                }
                if (hasDraft) Row(
                    Modifier.fillMaxWidth().toggleable(carry, role = Role.Checkbox, onValueChange = { carry = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(carry, onCheckedChange = null)
                    Text(CARRY_DRAFT, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

internal const val NEW_CHAT_IN_ANOTHER_SANDBOX = "New chat in another sandbox…"
internal const val SANDBOX_REMOVED = "Sandbox removed"
internal const val SANDBOX_REMOVED_NOTE = "This chat is read-only: its sandbox was deleted, so it can't send or use tools."
internal const val CONTINUE_IN_NEW_CHAT = "Continue in a new chat"
internal const val CARRY_DRAFT = "Bring the unsent message"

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
