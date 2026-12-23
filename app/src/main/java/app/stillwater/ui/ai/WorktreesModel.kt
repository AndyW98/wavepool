package app.stillwater.ui.ai

import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.worktree.WorktreeEntity
import app.stillwater.ai.worktree.WorktreeMergeStatus
import app.stillwater.ai.worktree.WorktreeState

/**
 * #84: the pure display model for the worktrees panel (`WorktreesPanel.kt`). A worktree is shown with its
 * branch, its folder inside the sandbox and its merge status; whether it can be refreshed, merged or removed is
 * pure logic here so it can be tested without Compose.
 */
internal data class WorktreeItem(
    val chatId: String,
    val chatTitle: String,
    val branch: String,
    val baseBranch: String,
    /** Relative to the sandbox folder, e.g. `.worktrees/<chatId>`. */
    val path: String,
    val state: WorktreeState,
    val mergeStatus: WorktreeMergeStatus,
    /** What the task's chat is doing right now (#93), if anything. */
    val activity: ChatActivity? = null,
    val current: Boolean = false,
) {
    val stateLabel: String get() = state.label
    val mergeLabel: String get() = mergeStatus.label

    /** The short status badge: a merged or removed worktree's state wins over its last probe. */
    val badge: String get() = when (state) {
        WorktreeState.MERGED -> WorktreeState.MERGED.label
        WorktreeState.REMOVED -> WorktreeState.REMOVED.label
        WorktreeState.ACTIVE -> mergeStatus.label
    }

    val canRefresh: Boolean get() = state == WorktreeState.ACTIVE
    val canRemove: Boolean get() = state != WorktreeState.REMOVED

    /** Merge needs an active, non-conflicting branch; an unknown probe (older git) may still try. */
    val canMerge: Boolean
        get() = state == WorktreeState.ACTIVE &&
            mergeStatus != WorktreeMergeStatus.CONFLICT &&
            mergeStatus != WorktreeMergeStatus.MERGED &&
            mergeStatus != WorktreeMergeStatus.UNAVAILABLE

    /** Why merging isn't offered now; null when [canMerge] is true. */
    val mergeBlockedReason: String?
        get() = when (state) {
            WorktreeState.MERGED -> "Already merged into $baseBranch."
            WorktreeState.REMOVED -> "This worktree was removed."
            WorktreeState.ACTIVE -> when (mergeStatus) {
                WorktreeMergeStatus.CONFLICT -> "Resolve conflicts before merging."
                WorktreeMergeStatus.MERGED -> "Already merged into $baseBranch."
                WorktreeMergeStatus.UNAVAILABLE -> "This worktree isn't available to merge."
                WorktreeMergeStatus.UNKNOWN, WorktreeMergeStatus.CLEAN -> null
            }
        }

    /** The line under the current chat's branch: state, merge status and base branch. */
    val statusLine: String
        get() = when (state) {
            WorktreeState.ACTIVE -> "${state.label} · $mergeLabel · base $baseBranch"
            WorktreeState.MERGED -> "Merged into $baseBranch"
            WorktreeState.REMOVED -> "Removed"
        }
}

/** Everything `WorktreesPanel` shows for one chat and the other parallel tasks in its sandbox. */
internal data class WorktreesUiState(
    val chatId: String? = null,
    val items: List<WorktreeItem> = emptyList(),
    val message: String? = null,
    val busy: Boolean = false,
    val supported: Boolean = true,
    /** #164: why Tasks can't work on the sandbox's host; null uses the panel's standard text. */
    val unsupportedReason: String? = null,
) {
    val current: WorktreeItem? get() = items.firstOrNull { it.chatId == chatId }

    /** The other tasks in the same sandbox that still have a worktree; removed ones are history only. */
    val others: List<WorktreeItem>
        get() = items.filter { it.chatId != chatId && it.state != WorktreeState.REMOVED }
}

/**
 * Builds the panel's state from the chat list, the sandbox's worktree records and the app's live tasks (#93).
 * [message], [busy] and [supported] come from the view model / worktree availability.
 */
internal fun worktreesUiState(
    chatId: String?,
    chats: List<AiChatEntity>,
    records: List<WorktreeEntity>,
    tasks: Map<String, LiveTask> = emptyMap(),
    message: String? = null,
    busy: Boolean = false,
    supported: Boolean = true,
    unsupportedReason: String? = null,
): WorktreesUiState {
    val titles = chats.associate { it.id to it.title }
    return WorktreesUiState(
        chatId = chatId,
        items = records.map { record ->
            WorktreeItem(
                chatId = record.chatId,
                chatTitle = titles[record.chatId] ?: "Chat",
                branch = record.branch,
                baseBranch = record.baseBranch,
                path = record.path,
                state = record.state,
                mergeStatus = record.mergeStatus,
                activity = chatActivity(tasks[record.chatId]),
                current = record.chatId == chatId,
            )
        },
        message = message,
        busy = busy,
        supported = supported,
        unsupportedReason = unsupportedReason,
    )
}
