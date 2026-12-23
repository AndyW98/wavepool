package app.stillwater.ui.ai

import app.stillwater.ai.diff.ChangeStatus
import app.stillwater.ai.diff.ChangedFile
import app.stillwater.ai.diff.ChangesOutcome
import app.stillwater.ai.diff.DiffFile
import app.stillwater.ai.diff.DiffHunk
import app.stillwater.ai.diff.DiffLine
import app.stillwater.ai.diff.DiffScope
import app.stillwater.ai.diff.FileDiffOutcome
import app.stillwater.ai.diff.GitStatus
import app.stillwater.ai.diff.SideBySideRow
import app.stillwater.ai.diff.sideBySideRows

internal const val SIDE_BY_SIDE_MIN_WIDTH_DP = 600
internal const val LARGE_DIFF_MESSAGE = "Diff too large to show."
internal const val BINARY_FILE_MESSAGE = "Binary file: no text diff to show."
internal const val NO_CHANGES_MESSAGE = "No uncommitted changes."
internal const val SIDE_BY_SIDE_NEEDS_WIDTH = "Side-by-side view needs a wider screen."
internal const val REFRESH_INTERVAL_MS = 4_000L

/** #164: a host is asked less often: each check starts programs there, over the network or in Termux. */
internal const val HOST_REFRESH_INTERVAL_MS = 20_000L

/** The two views of the index: working tree vs index, or index vs HEAD. */
internal enum class DiffSide(val label: String) {
    UNSTAGED("Unstaged"),
    STAGED("Staged"),
}

/** Which side of [ChangedFile.staged] a file belongs to when it is opened from elsewhere. */
internal fun sideFor(file: ChangedFile): DiffSide =
    if (file.staged && !file.unstaged) DiffSide.STAGED else DiffSide.UNSTAGED

internal enum class ChangesPhase { LOADING, READY, UNAVAILABLE, ERROR }

/** The right-hand (diff) pane's state: safe fallbacks for large/binary files and errors never render raw bytes. */
internal sealed interface DiffPaneState {
    data object None : DiffPaneState
    data object Loading : DiffPaneState
    data class Ready(val file: DiffFile) : DiffPaneState
    data class Large(val path: String) : DiffPaneState
    data class Binary(val path: String) : DiffPaneState
    data class Unavailable(val reason: String) : DiffPaneState
    data class Failed(val reason: String) : DiffPaneState
}

internal data class StatusSummary(val status: ChangeStatus, val count: Int)

/** Everything the changed-files panel shows, kept pure so it can be tested without Compose. */
internal data class ChangedFilesUiState(
    val phase: ChangesPhase = ChangesPhase.LOADING,
    val message: String? = null,
    val scopeLine: String? = null,
    val status: GitStatus = GitStatus(),
    val side: DiffSide = DiffSide.UNSTAGED,
    val selectedKey: String? = null,
    val ignoreWhitespace: Boolean = false,
    val sideBySide: Boolean = false,
    val diff: DiffPaneState = DiffPaneState.None,
    val loadingDiff: Boolean = false,
    val refreshing: Boolean = false,
) {
    val files: List<ChangedFile> get() = status.filesFor(side == DiffSide.STAGED)
    val stagedCount: Int get() = status.staged.size
    val unstagedCount: Int get() = status.unstaged.size
    val totalCount: Int get() = status.changedPaths
    val selected: ChangedFile? get() = files.firstOrNull { it.key == selectedKey } ?: files.firstOrNull()
    val counts: List<StatusSummary> get() = statusCounts(files)
    val summaryLine: String
        get() = when {
            !hasChanges -> NO_CHANGES_MESSAGE
            else -> summaryLabel(files, if (side == DiffSide.STAGED) "No staged changes." else "No unstaged changes.")
        }
    val hasChanges: Boolean get() = status.hasChanges
    val hunkCount: Int get() = (diff as? DiffPaneState.Ready)?.file?.hunks?.size ?: 0
}

/** Counts for the summary line, in [ChangeStatus] order; statuses with no files are omitted. */
internal fun statusCounts(files: List<ChangedFile>): List<StatusSummary> {
    val counts = files.groupingBy { it.status }.eachCount()
    return ChangeStatus.entries.mapNotNull { status ->
        counts[status]?.takeIf { it > 0 }?.let { StatusSummary(status, it) }
    }
}

internal fun summaryLabel(files: List<ChangedFile>, emptyMessage: String = NO_CHANGES_MESSAGE): String {
    if (files.isEmpty()) return emptyMessage
    val noun = if (files.size == 1) "file" else "files"
    val counts = statusCounts(files).joinToString(" · ") { "${it.count} ${it.status.label.lowercase()}" }
    return "${files.size} $noun · $counts"
}

/** The header line naming the worktree or sandbox folder, its branch and where its Git runs. */
internal fun diffScopeLabel(scope: DiffScope, status: GitStatus): String {
    val host = scope.host?.name ?: "Local host (this phone)"
    val record = scope.worktree
    if (record != null) {
        val branch = if (status.detached) "detached HEAD" else status.branch ?: record.branch
        return "Worktree $branch · base ${record.baseBranch} · $host"
    }
    val statusBranch = status.branch
    val scopeBranch = scope.branch
    val branch = when {
        status.detached || scope.detached -> "detached HEAD"
        !statusBranch.isNullOrBlank() -> statusBranch
        !scopeBranch.isNullOrBlank() -> scopeBranch
        else -> "branch unknown"
    }
    return "Sandbox folder · $branch · $host"
}

/** Switches side and keeps the selection only when the same entry exists on the new side. */
internal fun ChangedFilesUiState.withSide(side: DiffSide): ChangedFilesUiState {
    if (side == this.side) return this
    val next = status.filesFor(side == DiffSide.STAGED)
    val keep = selectedKey?.takeIf { key -> next.any { it.key == key } }
    return copy(
        side = side,
        selectedKey = keep ?: next.firstOrNull()?.key,
        diff = DiffPaneState.None,
        loadingDiff = false,
    )
}

/**
 * Applies a status result. A selected file that still exists stays selected (its diff reloads when the status
 * version changes); a different selection clears the old diff so it can never show another file's contents.
 */
internal fun ChangedFilesUiState.withChanges(outcome: ChangesOutcome): ChangedFilesUiState = when (outcome) {
    is ChangesOutcome.Loaded -> {
        val next = outcome.status.filesFor(side == DiffSide.STAGED)
        val keep = selectedKey?.takeIf { key -> next.any { it.key == key } }
        val nextKey = keep ?: next.firstOrNull()?.key
        copy(
            phase = ChangesPhase.READY,
            message = null,
            scopeLine = diffScopeLabel(outcome.scope, outcome.status),
            status = outcome.status,
            selectedKey = nextKey,
            diff = if (nextKey != selectedKey) DiffPaneState.None else diff,
            loadingDiff = if (nextKey != selectedKey) false else loadingDiff,
            refreshing = false,
        )
    }
    is ChangesOutcome.Unavailable -> copy(
        phase = ChangesPhase.UNAVAILABLE,
        message = outcome.reason,
        scopeLine = null,
        status = GitStatus(),
        selectedKey = null,
        diff = DiffPaneState.None,
        loadingDiff = false,
        refreshing = false,
    )
    is ChangesOutcome.Failed -> copy(
        phase = ChangesPhase.ERROR,
        message = outcome.reason,
        scopeLine = null,
        status = GitStatus(),
        selectedKey = null,
        diff = DiffPaneState.None,
        loadingDiff = false,
        refreshing = false,
    )
}

/** Maps a diff load to the pane state, preferring the safe large/binary fallbacks over rendering lines. */
internal fun diffPaneState(outcome: FileDiffOutcome): DiffPaneState = when (outcome) {
    is FileDiffOutcome.Loaded -> {
        val diff = outcome.diff
        when {
            diff.tooLarge -> DiffPaneState.Large(diff.path)
            diff.binary -> DiffPaneState.Binary(diff.path)
            else -> DiffPaneState.Ready(diff)
        }
    }
    is FileDiffOutcome.Unavailable -> DiffPaneState.Unavailable(outcome.reason)
    is FileDiffOutcome.Failed -> DiffPaneState.Failed(outcome.reason)
}

/** One row rendered by the diff list, unified or side-by-side, with hunk headers carrying their index. */
internal sealed interface DiffRenderItem {
    data class HunkHeader(val index: Int, val hunk: DiffHunk) : DiffRenderItem
    data class UnifiedLine(val line: DiffLine) : DiffRenderItem
    data class SideBySide(val row: SideBySideRow) : DiffRenderItem
}

internal fun unifiedItems(diff: DiffFile): List<DiffRenderItem> = buildList {
    diff.hunks.forEachIndexed { index, hunk ->
        add(DiffRenderItem.HunkHeader(index, hunk))
        hunk.lines.forEach { add(DiffRenderItem.UnifiedLine(it)) }
    }
}

internal fun sideBySideItems(diff: DiffFile): List<DiffRenderItem> = buildList {
    diff.hunks.forEachIndexed { index, hunk ->
        add(DiffRenderItem.HunkHeader(index, hunk))
        sideBySideRows(hunk).forEach { add(DiffRenderItem.SideBySide(it)) }
    }
}

/** The item index of each hunk header, for scrolling to a hunk in the list. */
internal fun hunkStartIndexes(items: List<DiffRenderItem>): List<Int> =
    items.mapIndexedNotNull { index, item -> if (item is DiffRenderItem.HunkHeader) index else null }

/** The next hunk index for the Next button; null when there is none (or already at the last hunk). */
internal fun nextHunkIndex(current: Int?, count: Int): Int? {
    if (count <= 0) return null
    if (current == null) return 0
    return (current + 1).takeIf { it < count }
}

/** The previous hunk index for the Previous button; null at the start (or before any hunk was selected). */
internal fun previousHunkIndex(current: Int?, count: Int): Int? {
    if (count <= 0 || current == null || current <= 0) return null
    return current - 1
}

/** The highlighter language label for a file path, or null for a plain monospaced view. */
internal fun languageForPath(path: String): String? {
    val name = path.substringAfterLast('/')
    val extension = if ('.' in name) name.substringAfterLast('.').lowercase() else ""
    return when (extension) {
        "kt", "kts" -> "kotlin"
        "java" -> "java"
        "js", "mjs", "cjs" -> "javascript"
        "jsx" -> "jsx"
        "ts" -> "typescript"
        "tsx" -> "tsx"
        "py" -> "python"
        "rb" -> "ruby"
        "sh", "bash", "zsh" -> "bash"
        "c", "h" -> "c"
        "cpp", "cc", "cxx", "hpp" -> "cpp"
        "cs" -> "csharp"
        "go" -> "go"
        "rs" -> "rust"
        "swift" -> "swift"
        "sql" -> "sql"
        "json" -> "json"
        "yml", "yaml" -> "yaml"
        "toml" -> "toml"
        else -> null
    }
}
