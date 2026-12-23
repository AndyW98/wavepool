package app.stillwater.ui.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.theme.Sw

/**
 * #84: the callbacks `WorktreesPanel` needs, supplied by whatever mounts it (#91). Keeping them in one value
 * keeps the panel independent of `ProjectWorkspace` and the view model.
 */
internal data class WorktreesActions(
    val onRefresh: (chatId: String) -> Unit = {},
    val onNewParallelTask: (fromChatId: String) -> Unit = {},
    val onMerge: (chatId: String) -> Unit = {},
    val onRemove: (chatId: String) -> Unit = {},
    val onOpenChat: (chatId: String) -> Unit = {},
)

/**
 * #84: a standalone panel for parallel tasks' Git worktrees. It shows the current chat's worktree (branch,
 * folder, merge status), lets the owner refresh, start a parallel task, and merge or remove the worktree
 * (each destructive action after an `AlertDialog` confirmation), and lists the other tasks' worktrees in the
 * same sandbox with their live activity. Everything it shows comes from the pure [WorktreesUiState].
 *
 * Worktrees are folders inside the sandbox folder, **not a security boundary**: the panel says so, and the
 * sandbox's settings, approvals and activity log still apply to every tool call.
 */
@Composable
internal fun WorktreesPanel(
    state: WorktreesUiState,
    actions: WorktreesActions,
    modifier: Modifier = Modifier,
) {
    var confirmMerge by rememberSaveable(state.chatId) { mutableStateOf(false) }
    var confirmRemove by rememberSaveable(state.chatId) { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().testTag("worktrees-panel").verticalScroll(rememberScrollState()),
    ) {
        SectionLabel("Worktrees")
        Text(
            "Each parallel task works in its own folder and branch inside this sandbox. " +
                "Worktrees are not a security boundary: this sandbox's settings and approvals still apply.",
            Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
        )
        val current = state.current
        when {
            !state.supported -> Text(
                state.unsupportedReason ?: WORKTREES_NEED_GIT,
                Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim,
            )
            current == null -> {
                Column(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(NOT_A_PARALLEL_TASK, style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim)
                    if (state.chatId != null) {
                        TextButton(
                            enabled = !state.busy,
                            modifier = Modifier.testTag("worktree-new-parallel-task"),
                            onClick = { actions.onNewParallelTask(state.chatId) },
                        ) { Text("Start a parallel task") }
                    }
                }
            }
            else -> CurrentWorktree(
                current, state.busy,
                onRefresh = { actions.onRefresh(current.chatId) },
                onNewParallelTask = { actions.onNewParallelTask(current.chatId) },
                onMerge = { confirmMerge = true },
                onRemove = { confirmRemove = true },
            )
        }
        state.message?.let { message ->
            Text(
                message,
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("worktree-message"),
                style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
            )
        }
        val others = state.others
        if (others.isNotEmpty()) {
            SectionLabel("Other parallel tasks")
            Column(
                Modifier.padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                others.forEach { item -> WorktreeRow(item, actions) }
            }
        }
    }

    val mergeItem = state.current
    if (confirmMerge && mergeItem != null) {
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text("Merge ${mergeItem.branch}?") },
            text = {
                Text(
                    "This merges ${mergeItem.branch} into ${mergeItem.baseBranch} in the sandbox folder. " +
                        "The worktree folder and branch stay until you remove them.",
                )
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag("worktree-merge-confirm"),
                    onClick = {
                        confirmMerge = false
                        actions.onMerge(mergeItem.chatId)
                    },
                ) { Text("Merge") }
            },
            dismissButton = { TextButton(onClick = { confirmMerge = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
    val removeItem = state.current
    if (confirmRemove && removeItem != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove this worktree?") },
            text = {
                Text(
                    "This deletes the worktree folder ${removeItem.path}, including uncommitted work in it. " +
                        "The branch ${removeItem.branch} is kept.",
                )
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag("worktree-remove-confirm"),
                    onClick = {
                        confirmRemove = false
                        actions.onRemove(removeItem.chatId)
                    },
                ) { Text("Remove", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

@Composable
private fun CurrentWorktree(
    item: WorktreeItem,
    busy: Boolean,
    onRefresh: () -> Unit,
    onNewParallelTask: () -> Unit,
    onMerge: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp).testTag("worktree-current")
            .semantics { contentDescription = "Worktree ${item.branch}, ${item.statusLine}" },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            item.branch, style = MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(item.statusLine, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
        Text(
            "Folder: ${item.path}", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        item.mergeBlockedReason?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.Warning)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (item.canRefresh) {
                TextButton(
                    enabled = !busy,
                    modifier = Modifier.testTag("worktree-refresh"),
                    onClick = onRefresh,
                ) { Text("Refresh") }
            }
            TextButton(
                enabled = !busy && item.canMerge,
                modifier = Modifier.testTag("worktree-merge"),
                onClick = onMerge,
            ) { Text("Merge") }
            if (item.canRemove) {
                TextButton(
                    enabled = !busy,
                    modifier = Modifier.testTag("worktree-remove"),
                    onClick = onRemove,
                ) { Text("Remove", color = Sw.Danger) }
            }
        }
        TextButton(
            enabled = !busy,
            modifier = Modifier.testTag("worktree-new-parallel-task"),
            onClick = onNewParallelTask,
        ) { Text("Start another parallel task") }
    }
}

@Composable
private fun WorktreeRow(item: WorktreeItem, actions: WorktreesActions) {
    Surface(
        color = Sw.CardHigh,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().testTag("worktree-${item.chatId}"),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { actions.onOpenChat(item.chatId) }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    item.chatTitle, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    item.branch, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${item.badge} · ${item.path}", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            item.activity?.let { activity ->
                Text(
                    activity.label, style = MaterialTheme.typography.labelMedium,
                    color = if (activity == ChatActivity.NEEDS_APPROVAL) Sw.Warning else Sw.Accent,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

internal const val WORKTREES_NEED_GIT = "Worktrees need Git and a Git repository in the sandbox folder."
internal const val NOT_A_PARALLEL_TASK = "No worktree for this chat."
