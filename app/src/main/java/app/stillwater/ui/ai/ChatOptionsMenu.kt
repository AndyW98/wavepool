package app.stillwater.ui.ai

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ui.components.SwMenu
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.theme.Sw

/** What a chat row's options can ask for after the menu closes. */
internal enum class ChatOptionDialog { RENAME, EXPORT, DELETE }

/**
 * #156: the options of one chat in the sandbox sidebar, opened by its ⋮ button or by long-pressing the row: the same
 * actions as the chat's own ⋮ menu that make sense without opening it. A chat never moves to another sandbox (#136),
 * so there is no such action. Deleting asks first; a running chat can't be deleted until it stops.
 */
@Composable
internal fun ChatOptionsMenu(
    vm: ChatViewModel,
    chat: AiChatEntity,
    running: Boolean,
    expanded: Boolean,
    onDismiss: () -> Unit,
) {
    var dialog by rememberSaveable(chat.id) { mutableStateOf<ChatOptionDialog?>(null) }
    SwMenu(expanded = expanded, onDismissRequest = onDismiss) {
        SwMenuItem("Rename chat", onClick = { onDismiss(); dialog = ChatOptionDialog.RENAME })
        SwMenuItem(if (chat.pinned) "Unpin chat" else "Pin chat", onClick = { onDismiss(); vm.pin(chat.id, !chat.pinned) })
        SwMenuItem("Export", onClick = { onDismiss(); dialog = ChatOptionDialog.EXPORT })
        SwMenuItem(
            "Delete chat", enabled = !running, supporting = if (running) "Stop it first" else null,
            onClick = { onDismiss(); dialog = ChatOptionDialog.DELETE },
        )
    }
    when (dialog) {
        ChatOptionDialog.RENAME ->
            EditChatTextDialog("Rename chat", chat.title, "Title", "Save", singleLine = true, onDismiss = { dialog = null }) {
                vm.rename(chat.id, it)
                dialog = null
            }
        ChatOptionDialog.EXPORT -> {
            val data by produceState<Pair<List<app.stillwater.ai.data.AiMessageEntity>, app.stillwater.ai.data.AiConnectionEntity?>?>(null, chat.id) {
                value = vm.exportData(chat)
            }
            data?.let { (messages, connection) -> ChatExportDialog(chat, messages, connection, vm::customInstructions) { dialog = null } }
        }
        ChatOptionDialog.DELETE -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Delete this chat?") },
            text = { Text("This removes \"${chat.title}\" from this device.") },
            confirmButton = {
                TextButton(onClick = { dialog = null; vm.deleteChat(vm.sessionFor(chat.id)) }) { Text("Delete", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
        null -> Unit
    }
}
