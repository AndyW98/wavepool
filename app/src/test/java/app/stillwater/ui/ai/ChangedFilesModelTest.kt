package app.stillwater.ui.ai

import app.stillwater.ai.diff.ChangeStatus
import app.stillwater.ai.diff.ChangedFile
import app.stillwater.ai.diff.ChangesOutcome
import app.stillwater.ai.diff.DiffFile
import app.stillwater.ai.diff.DiffHunk
import app.stillwater.ai.diff.DiffLine
import app.stillwater.ai.diff.DiffLineKind
import app.stillwater.ai.diff.DiffScope
import app.stillwater.ai.diff.FileDiffOutcome
import app.stillwater.ai.diff.GitStatus
import app.stillwater.ai.worktree.WorktreeEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the changed-files panel's model: counts, selection, fallbacks, rows and hunk navigation. */
class ChangedFilesModelTest {
    private fun file(
        path: String,
        status: ChangeStatus,
        staged: Boolean = false,
        unstaged: Boolean = false,
        oldPath: String? = null,
        untracked: Boolean = false,
    ) = ChangedFile(path, oldPath, status, staged, unstaged, untracked)

    @Test fun `status counts and summary follow the enum order and omit zeroes`() {
        val files = listOf(
            file("a.txt", ChangeStatus.ADDED, staged = true),
            file("b.txt", ChangeStatus.ADDED, unstaged = true, untracked = true),
            file("c.txt", ChangeStatus.MODIFIED, unstaged = true),
            file("d.txt", ChangeStatus.DELETED, unstaged = true),
            file("new.txt", ChangeStatus.RENAMED, staged = true, oldPath = "old.txt"),
            file("conflict.txt", ChangeStatus.CONFLICT, staged = true, unstaged = true),
        )

        assertEquals(
            listOf(
                StatusSummary(ChangeStatus.ADDED, 2),
                StatusSummary(ChangeStatus.MODIFIED, 1),
                StatusSummary(ChangeStatus.DELETED, 1),
                StatusSummary(ChangeStatus.RENAMED, 1),
                StatusSummary(ChangeStatus.CONFLICT, 1),
            ),
            statusCounts(files),
        )
        assertEquals("6 files · 2 added · 1 modified · 1 deleted · 1 renamed · 1 conflict", summaryLabel(files))
        assertEquals("1 file · 1 added", summaryLabel(listOf(file("only.txt", ChangeStatus.ADDED))))
        assertEquals(NO_CHANGES_MESSAGE, summaryLabel(emptyList()))

        val stagedOnly = ChangedFilesUiState(
            phase = ChangesPhase.READY,
            status = GitStatus(branch = "main", files = listOf(file("staged.txt", ChangeStatus.MODIFIED, staged = true))),
            side = DiffSide.UNSTAGED,
        )
        assertEquals("No unstaged changes.", stagedOnly.summaryLine)
        assertEquals(NO_CHANGES_MESSAGE, ChangedFilesUiState(phase = ChangesPhase.READY).summaryLine)
    }

    @Test fun `git status splits staged and unstaged and counts distinct paths`() {
        val bothStaged = file("both.txt", ChangeStatus.MODIFIED, staged = true)
        val bothUnstaged = file("both.txt", ChangeStatus.MODIFIED, unstaged = true)
        val untracked = file("new.txt", ChangeStatus.ADDED, unstaged = true, untracked = true)
        val status = GitStatus(
            branch = "main",
            files = listOf(bothStaged, bothUnstaged, untracked),
        )

        assertEquals(listOf(bothStaged), status.staged)
        assertEquals(listOf(bothUnstaged, untracked), status.unstaged)
        assertEquals(status.staged, status.filesFor(stagedSide = true))
        assertEquals(status.unstaged, status.filesFor(stagedSide = false))
        assertEquals(2, status.changedPaths)
        assertTrue(status.hasChanges)
        assertFalse(GitStatus().hasChanges)
    }

    @Test fun `switching side keeps a selection that exists there and otherwise selects the first file`() {
        val unstaged = file("a.txt", ChangeStatus.MODIFIED, unstaged = true)
        val staged = file("b.txt", ChangeStatus.MODIFIED, staged = true)
        val state = ChangedFilesUiState(
            phase = ChangesPhase.READY,
            status = GitStatus(branch = "main", files = listOf(unstaged, staged)),
            side = DiffSide.UNSTAGED,
            selectedKey = unstaged.key,
            diff = DiffPaneState.Ready(DiffFile(path = "a.txt")),
        )

        val stagedSide = state.withSide(DiffSide.STAGED)

        assertEquals(DiffSide.STAGED, stagedSide.side)
        assertEquals(staged.key, stagedSide.selectedKey)
        assertEquals(DiffPaneState.None, stagedSide.diff)
        assertFalse(stagedSide.loadingDiff)

        val back = stagedSide.withSide(DiffSide.UNSTAGED)
        assertEquals(DiffSide.UNSTAGED, back.side)
        assertEquals(unstaged.key, back.selectedKey)

        assertEquals("same side is a no-op", state, state.withSide(DiffSide.UNSTAGED))
    }

    @Test fun `side mapping covers staged, untracked and conflicting files`() {
        assertEquals(DiffSide.STAGED, sideFor(file("a", ChangeStatus.MODIFIED, staged = true)))
        assertEquals(DiffSide.UNSTAGED, sideFor(file("a", ChangeStatus.ADDED, unstaged = true, untracked = true)))
        assertEquals(DiffSide.UNSTAGED, sideFor(file("a", ChangeStatus.CONFLICT, staged = true, unstaged = true)))
    }

    @Test fun `loaded changes keep a surviving selection and clear a stale one`() {
        val scope = DiffScope(folder = File("/tmp/sandbox"), branch = "main")
        val first = file("a.txt", ChangeStatus.MODIFIED, unstaged = true)
        val second = file("b.txt", ChangeStatus.ADDED, unstaged = true, untracked = true)
        val status = GitStatus(branch = "main", files = listOf(first, second))
        val ready = DiffPaneState.Ready(DiffFile(path = "a.txt"))
        val state = ChangedFilesUiState(
            phase = ChangesPhase.READY,
            side = DiffSide.UNSTAGED,
            selectedKey = first.key,
            diff = ready,
        )

        val kept = state.withChanges(ChangesOutcome.Loaded(scope, status))
        assertEquals(ChangesPhase.READY, kept.phase)
        assertEquals("Sandbox folder · main · Local host (this phone)", kept.scopeLine)
        assertEquals(first.key, kept.selectedKey)
        assertEquals("same selection keeps the current diff while it reloads", ready, kept.diff)
        assertFalse(kept.refreshing)

        val removedSelection = state.copy(selectedKey = "unstaged:gone.txt", diff = ready)
        val cleared = removedSelection.withChanges(ChangesOutcome.Loaded(scope, status))
        assertEquals(first.key, cleared.selectedKey)
        assertEquals(DiffPaneState.None, cleared.diff)

        val unavailable = state.copy(refreshing = true).withChanges(ChangesOutcome.Unavailable("Git isn't available on this device."))
        assertEquals(ChangesPhase.UNAVAILABLE, unavailable.phase)
        assertEquals("Git isn't available on this device.", unavailable.message)
        assertNull(unavailable.scopeLine)
        assertNull(unavailable.selectedKey)
        assertTrue(unavailable.status.files.isEmpty())
        assertEquals(DiffPaneState.None, unavailable.diff)
        assertFalse(unavailable.refreshing)

        val failed = state.copy(refreshing = true).withChanges(ChangesOutcome.Failed("Couldn't read status."))
        assertEquals(ChangesPhase.ERROR, failed.phase)
        assertEquals("Couldn't read status.", failed.message)
        assertEquals(DiffPaneState.None, failed.diff)
        assertFalse(failed.refreshing)
    }

    @Test fun `scope line names worktree, sandbox, branch and detached HEAD`() {
        val sandbox = DiffScope(folder = File("/tmp/sandbox"), branch = "main")
        assertEquals(
            "Sandbox folder · main · Local host (this phone)",
            diffScopeLabel(sandbox, GitStatus(branch = "main")),
        )
        assertEquals(
            "Sandbox folder · detached HEAD · Local host (this phone)",
            diffScopeLabel(sandbox.copy(branch = null), GitStatus(detached = true)),
        )
        assertEquals(
            "Sandbox folder · branch unknown · Local host (this phone)",
            diffScopeLabel(sandbox.copy(branch = null), GitStatus()),
        )
        assertEquals(
            "Worktree wavepool/chat · base main · Local host (this phone)",
            diffScopeLabel(
                sandbox.copy(
                    branch = "wavepool/chat",
                    worktree = WorktreeEntity("chat", "s1", "wavepool/chat", "main", ".worktrees/chat", 1, 1),
                ),
                GitStatus(branch = "wavepool/chat"),
            ),
        )
        assertEquals(
            "Worktree detached HEAD · base main · Local host (this phone)",
            diffScopeLabel(
                sandbox.copy(
                    worktree = WorktreeEntity("chat", "s1", "wavepool/chat", "main", ".worktrees/chat", 1, 1),
                ),
                GitStatus(detached = true),
            ),
        )
    }

    @Test fun `diff pane state maps large, binary, ready and errors to safe fallbacks`() {
        val binary = DiffFile(path = "img.png", binary = true)
        val large = DiffFile(path = "big.txt", tooLarge = true)
        val ready = DiffFile(path = "a.txt")

        assertEquals(DiffPaneState.Binary("img.png"), diffPaneState(FileDiffOutcome.Loaded(binary)))
        assertEquals(DiffPaneState.Large("big.txt"), diffPaneState(FileDiffOutcome.Loaded(large)))
        assertEquals(DiffPaneState.Ready(ready), diffPaneState(FileDiffOutcome.Loaded(ready)))
        assertEquals(DiffPaneState.Unavailable("No Git."), diffPaneState(FileDiffOutcome.Unavailable("No Git.")))
        assertEquals(DiffPaneState.Failed("Bad diff."), diffPaneState(FileDiffOutcome.Failed("Bad diff.")))
        assertEquals(
            "large wins if both flags are set",
            DiffPaneState.Large("both.txt"),
            diffPaneState(FileDiffOutcome.Loaded(DiffFile(path = "both.txt", binary = true, tooLarge = true))),
        )
    }

    @Test fun `render items expose hunk header indexes for both views`() {
        val diff = DiffFile(
            path = "a.txt",
            hunks = listOf(
                DiffHunk(
                    oldStart = 1, oldCount = 2, newStart = 1, newCount = 2,
                    header = "@@ -1,2 +1,2 @@",
                    lines = listOf(
                        DiffLine(DiffLineKind.CONTEXT, "same", 1, 1),
                        DiffLine(DiffLineKind.DELETED, "old", 2, null),
                        DiffLine(DiffLineKind.ADDED, "new", null, 2),
                    ),
                ),
                DiffHunk(
                    oldStart = 5, oldCount = 1, newStart = 5, newCount = 1,
                    header = "@@ -5 +5 @@",
                    lines = listOf(DiffLine(DiffLineKind.DELETED, "gone", 5, null)),
                ),
            ),
        )

        val unified = unifiedItems(diff)
        assertEquals(6, unified.size)
        assertEquals(listOf(0, 4), hunkStartIndexes(unified))
        assertTrue(unified[0] is DiffRenderItem.HunkHeader)
        assertTrue(unified[1] is DiffRenderItem.UnifiedLine)
        assertEquals(0, (unified[0] as DiffRenderItem.HunkHeader).index)
        assertEquals(1, (unified[4] as DiffRenderItem.HunkHeader).index)

        val side = sideBySideItems(diff)
        assertEquals(5, side.size)
        assertEquals(listOf(0, 3), hunkStartIndexes(side))
        val pair = side[2] as DiffRenderItem.SideBySide
        assertEquals("old", pair.row.left?.text)
        assertEquals("new", pair.row.right?.text)
        val unpaired = side[4] as DiffRenderItem.SideBySide
        assertEquals("gone", unpaired.row.left?.text)
        assertNull(unpaired.row.right)
    }

    @Test fun `hunk navigation clamps at both ends and handles empty diffs`() {
        assertNull(nextHunkIndex(null, 0))
        assertNull(previousHunkIndex(null, 0))
        assertNull(nextHunkIndex(0, 0))
        assertNull(previousHunkIndex(1, 0))

        assertEquals(0, nextHunkIndex(null, 3))
        assertEquals(1, nextHunkIndex(0, 3))
        assertEquals(2, nextHunkIndex(1, 3))
        assertNull(nextHunkIndex(2, 3))

        assertNull(previousHunkIndex(null, 3))
        assertNull(previousHunkIndex(0, 3))
        assertEquals(0, previousHunkIndex(1, 3))
        assertEquals(1, previousHunkIndex(2, 3))
    }

    @Test fun `language is inferred from the file extension`() {
        assertEquals("kotlin", languageForPath("src/Main.kt"))
        assertEquals("python", languageForPath("scripts/run.py"))
        assertEquals("json", languageForPath("data.JSON"))
        assertEquals("bash", languageForPath("bin/install.sh"))
        assertNull(languageForPath("Makefile"))
        assertNull(languageForPath("dir.kt/file"))
        assertNull(languageForPath("notes.txt"))
    }
}
