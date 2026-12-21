package app.stillwater.ui.ai

import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.Sandboxes

/**
 * The pure parts of the sandbox sidebar (#137): which sandbox it shows, which chats it lists, and what each tile and
 * row says. A sandbox is a channel; its chats are the project view (#136). Selecting a sandbox only changes what the
 * sidebar shows and where new chats go: it never moves a chat.
 */

/** Where the sidebar sits: over the chat on phones (hidden until opened), or docked beside it when there's room. */
internal enum class SidebarPlacement { OVERLAY, DOCKED }

/** What a chat is doing right now, from the app-wide live tasks (#93). */
internal enum class ChatActivity(val label: String) { RUNNING("Running"), NEEDS_APPROVAL("Needs approval") }

internal fun chatActivity(task: LiveTask?): ChatActivity? = when {
    task == null || !task.active -> null
    task.phase == TaskPhase.WAITING_FOR_APPROVAL -> ChatActivity.NEEDS_APPROVAL
    else -> ChatActivity.RUNNING
}

/** A sandbox tile's status dot: how many of its chats are running, and how many wait for an approval. */
internal data class SandboxStatus(val running: Int = 0, val needsApproval: Int = 0) {
    val any get() = running > 0 || needsApproval > 0
}

/** The sandbox a chat counts under: its own (a null `sandboxId` is Default). */
private fun AiChatEntity.boundSandboxId() = sandboxId ?: Sandboxes.DEFAULT_ID

internal fun sandboxStatuses(chats: List<AiChatEntity>, tasks: Map<String, LiveTask>): Map<String, SandboxStatus> {
    val result = mutableMapOf<String, SandboxStatus>()
    for (chat in chats) {
        val activity = chatActivity(tasks[chat.id]) ?: continue
        val id = chat.boundSandboxId()
        val now = result[id] ?: SandboxStatus()
        result[id] = when (activity) {
            ChatActivity.RUNNING -> now.copy(running = now.running + 1)
            ChatActivity.NEEDS_APPROVAL -> now.copy(needsApproval = now.needsApproval + 1)
        }
    }
    return result
}

/** The sandbox the sidebar shows: the one last selected if it still exists, else Default. */
internal fun sidebarSandbox(selectedId: String?, sandboxes: List<SandboxEntity>): SandboxEntity? =
    sandboxes.firstOrNull { it.id == (selectedId ?: Sandboxes.DEFAULT_ID) }
        ?: sandboxes.firstOrNull { it.id == Sandboxes.DEFAULT_ID }
        ?: sandboxes.firstOrNull()

/** One sandbox's conversations, as the panel lists them. [removed] are chats whose sandbox was deleted (#136). */
internal data class SandboxChats(
    val pinned: List<AiChatEntity>,
    val recent: List<AiChatEntity>,
    val removed: List<AiChatEntity> = emptyList(),
) {
    val isEmpty get() = pinned.isEmpty() && recent.isEmpty() && removed.isEmpty()
}

/**
 * The chats bound to [sandboxId], in the order they come (pinned first, then most recent). Chats whose sandbox was
 * removed have no tile of their own, so they're listed under Default as **Sandbox removed** (read-only).
 */
internal fun sandboxChats(sandboxId: String, chats: List<AiChatEntity>, sandboxes: List<SandboxEntity>): SandboxChats {
    val own = chats.filter { it.boundSandboxId() == sandboxId }
    val removed = if (sandboxId == Sandboxes.DEFAULT_ID) chats.filter { sandboxRemoved(it, sandboxes) } else emptyList()
    return SandboxChats(own.filter { it.pinned }, own.filterNot { it.pinned }, removed)
}

/** The letters on a sandbox tile: the first letter of its first two words ("Trip planning" → "TP"). */
internal fun sandboxInitials(name: String): String =
    name.split(Regex("\\s+")).mapNotNull { word -> word.firstOrNull { it.isLetterOrDigit() } }
        .take(2).joinToString("").uppercase().ifEmpty { "?" }

/** What TalkBack says after a tile's name: selected, and its status dot in words. */
internal fun sandboxTileState(selected: Boolean, status: SandboxStatus): String = listOfNotNull(
    if (selected) "Selected" else null,
    status.running.takeIf { it > 0 }?.let { if (it == 1) "1 chat running" else "$it chats running" },
    status.needsApproval.takeIf { it > 0 }?.let { if (it == 1) "1 approval waiting" else "$it approvals waiting" },
).joinToString(", ")

internal const val SANDBOXES = "Sandboxes"
internal const val SANDBOX_SETTINGS = "Sandbox settings"
internal const val NEW_SANDBOX = "New sandbox"
internal const val CLOSE_SANDBOXES = "Close sandboxes"
internal fun newChatInLabel(name: String) = "New chat in $name"
internal const val NEW_CHAT = "New chat"
internal const val CHAT_OPTIONS = "Chat options"
internal fun chatOptionsLabel(title: String) = "Chat options for $title"
