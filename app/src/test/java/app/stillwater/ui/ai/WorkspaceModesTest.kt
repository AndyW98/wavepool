package app.stillwater.ui.ai

import app.stillwater.ai.worktree.WorktreeEntity
import app.stillwater.ai.worktree.WorktreeMergeStatus
import app.stillwater.ai.worktree.WorktreeState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Pure JVM tests for #91's workspace modes: tab lists, defaults, mode-switch mapping and worktree scope. */
class WorkspaceModesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun record(
        chatId: String = "chat",
        state: WorktreeState = WorktreeState.ACTIVE,
        path: String = ".worktrees/$chatId",
    ) = WorktreeEntity(
        chatId = chatId,
        sandboxId = "sandbox",
        branch = "wavepool/$chatId",
        baseBranch = "main",
        path = path,
        createdAt = 1,
        updatedAt = 1,
        state = state,
        mergeStatus = WorktreeMergeStatus.CLEAN,
    )

    @Test fun `standard has files and browser, code adds changes tasks and terminal`() {
        assertEquals(listOf(WorkspaceTab.FILES, WorkspaceTab.BROWSER), tabsFor(WorkspaceMode.STANDARD))
        assertEquals(
            listOf(WorkspaceTab.FILES, WorkspaceTab.CHANGES, WorkspaceTab.TASKS, WorkspaceTab.TERMINAL),
            tabsFor(WorkspaceMode.CODE),
        )
        assertTrue(browserAvailable(WorkspaceMode.STANDARD))
        assertFalse(browserAvailable(WorkspaceMode.CODE))
    }

    @Test fun `both modes default to files and unknown saved values fall back`() {
        assertEquals(WorkspaceTab.FILES, defaultTab(WorkspaceMode.STANDARD))
        assertEquals(WorkspaceTab.FILES, defaultTab(WorkspaceMode.CODE))
        assertEquals(WorkspaceMode.STANDARD, WorkspaceMode.fromName(null))
        assertEquals(WorkspaceMode.STANDARD, WorkspaceMode.fromName("something-else"))
        assertEquals(WorkspaceMode.CODE, WorkspaceMode.fromName("CODE"))
        assertNull(WorkspaceTab.fromName(null))
        assertNull(WorkspaceTab.fromName("MISSING"))
        assertEquals(WorkspaceTab.TERMINAL, WorkspaceTab.fromName("TERMINAL"))
    }

    @Test fun `labels are user facing`() {
        assertEquals("Standard", WorkspaceMode.STANDARD.label)
        assertEquals("Code", WorkspaceMode.CODE.label)
        assertEquals("Files", WorkspaceTab.FILES.label)
        assertEquals("Browser", WorkspaceTab.BROWSER.label)
        assertEquals("Changes", WorkspaceTab.CHANGES.label)
        assertEquals("Tasks", WorkspaceTab.TASKS.label)
        assertEquals("Terminal", WorkspaceTab.TERMINAL.label)
        assertEquals(listOf("Standard", "Code"), WorkspaceMode.entries.map { it.label })
        assertTrue(WorkspaceMode.CODE.description.contains("Terminal"))
    }

    @Test fun `a tab stays when the new mode offers it and otherwise falls back to that mode's default`() {
        // Shared Files stays selected across modes.
        assertEquals(WorkspaceTab.FILES, tabFor(WorkspaceMode.CODE, WorkspaceTab.FILES))
        assertEquals(WorkspaceTab.FILES, tabFor(WorkspaceMode.STANDARD, WorkspaceTab.FILES))
        // Each mode keeps its own tabs when asked for them.
        assertEquals(WorkspaceTab.BROWSER, tabFor(WorkspaceMode.STANDARD, WorkspaceTab.BROWSER))
        assertEquals(WorkspaceTab.TERMINAL, tabFor(WorkspaceMode.CODE, WorkspaceTab.TERMINAL))
        assertEquals(WorkspaceTab.TASKS, tabFor(WorkspaceMode.CODE, WorkspaceTab.TASKS))
        // A tab from the other mode is invalid and falls back to Files.
        assertEquals(WorkspaceTab.FILES, tabFor(WorkspaceMode.CODE, WorkspaceTab.BROWSER))
        assertEquals(WorkspaceTab.FILES, tabFor(WorkspaceMode.STANDARD, WorkspaceTab.TERMINAL))
        assertEquals(WorkspaceTab.FILES, tabFor(WorkspaceMode.STANDARD, WorkspaceTab.CHANGES))
        assertEquals(WorkspaceTab.FILES, tabFor(WorkspaceMode.STANDARD, WorkspaceTab.TASKS))
        assertEquals(WorkspaceTab.FILES, tabFor(WorkspaceMode.CODE, null))
    }

    @Test fun `standard tab follows whether the sandbox browser is showing`() {
        assertEquals(WorkspaceTab.FILES, standardTabFor(browser = false))
        assertEquals(WorkspaceTab.BROWSER, standardTabFor(browser = true))
    }

    @Test fun `the worktree scope note names the branch and folder only for an active worktree`() {
        assertEquals("Worktree: wavepool/chat · .worktrees/chat", worktreeScopeLabel(record()))
        assertNull(worktreeScopeLabel(record(state = WorktreeState.MERGED)))
        assertNull(worktreeScopeLabel(record(state = WorktreeState.REMOVED)))
        assertNull(worktreeScopeLabel(null))
    }

    @Test fun `an active worktree resolves its folder inside the sandbox and refuses anything outside`() {
        val sandbox = temp.newFolder("sandbox")
        val expected = File(sandbox, ".worktrees/chat").canonicalFile
        assertEquals(expected, worktreeFolder(record(), sandbox)?.canonicalFile)
        assertNull("a merged worktree is not the terminal's folder", worktreeFolder(record(state = WorktreeState.MERGED), sandbox))
        assertNull("no sandbox folder means no worktree folder", worktreeFolder(record(), null))
        assertNull("a path that leaves the sandbox is refused", worktreeFolder(record(path = "../outside"), sandbox))
        assertNull("a path outside .worktrees is refused", worktreeFolder(record(path = "files"), sandbox))
    }
}
