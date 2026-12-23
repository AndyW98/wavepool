package app.stillwater.ui.ai

import app.stillwater.ai.worktree.WorktreeEntity
import app.stillwater.ai.worktree.WorktreeRules
import app.stillwater.ai.worktree.WorktreeState
import java.io.File

/**
 * #91: the two ways a chat's workspace (`ProjectWorkspace`) can look. Standard is calm and chat-first: the
 * sandbox's files and its browser, as in Iteration 11. Code adds the worktrees task list (#84), the read-only
 * changed-files diff viewer (#104) and the owner's terminal (#105). Switching modes only changes which tabs are
 * offered; the chat session, thread, history, draft and approvals stay on the same chat, untouched.
 */
internal enum class WorkspaceMode(val label: String, val description: String) {
    STANDARD("Standard", "Files and browser"),
    CODE("Code", "Files, changes, tasks and terminal"),
    ;

    companion object {
        /** The mode saved under [name], falling back to Standard for unknown or missing values. */
        fun fromName(name: String?): WorkspaceMode = entries.firstOrNull { it.name == name } ?: STANDARD
    }
}

/** #91: one tab of the workspace. Not every tab belongs to every [WorkspaceMode] (see [tabsFor]). */
internal enum class WorkspaceTab(val label: String) {
    FILES("Files"),
    BROWSER("Browser"),
    CHANGES("Changes"),
    TASKS("Tasks"),
    TERMINAL("Terminal"),
    ;

    companion object {
        /** The tab saved under [name], or null for unknown or missing values. */
        fun fromName(name: String?): WorkspaceTab? = entries.firstOrNull { it.name == name }
    }
}

/** The tabs [mode] offers, in the order the workspace shows them. */
internal fun tabsFor(mode: WorkspaceMode): List<WorkspaceTab> = when (mode) {
    WorkspaceMode.STANDARD -> listOf(WorkspaceTab.FILES, WorkspaceTab.BROWSER)
    WorkspaceMode.CODE -> listOf(WorkspaceTab.FILES, WorkspaceTab.CHANGES, WorkspaceTab.TASKS, WorkspaceTab.TERMINAL)
}

/** Both modes open on Files: the sandbox folder, nearest the files the chat is about. */
internal fun defaultTab(mode: WorkspaceMode): WorkspaceTab = WorkspaceTab.FILES

/** Whether [mode] offers the sandbox browser (Standard only; Code never presents it). */
internal fun browserAvailable(mode: WorkspaceMode): Boolean = WorkspaceTab.BROWSER in tabsFor(mode)

/**
 * The tab to show in [mode]: [preferred] when that tab belongs to the mode, otherwise the mode's default. So a
 * tab that doesn't exist in the new mode (Standard's Browser or Code's Terminal) falls back to Files, while a
 * shared tab (Files) stays selected.
 */
internal fun tabFor(mode: WorkspaceMode, preferred: WorkspaceTab?): WorkspaceTab =
    preferred?.takeIf { it in tabsFor(mode) } ?: defaultTab(mode)

/** The Standard tab for whether the sandbox browser is showing, so the browser's existing state drives the tab. */
internal fun standardTabFor(browser: Boolean): WorkspaceTab =
    tabFor(WorkspaceMode.STANDARD, if (browser) WorkspaceTab.BROWSER else WorkspaceTab.FILES)

/** The scope note above Code mode's files for an active worktree, e.g. "Worktree: wavepool/<id> · .worktrees/<id>". */
internal fun worktreeScopeLabel(record: WorktreeEntity?): String? =
    record?.takeIf { it.state == WorktreeState.ACTIVE && it.hostId == null }?.let { "Worktree: ${it.branch} · ${it.path}" }

/**
 * The active worktree's folder inside [sandboxDir] for the terminal's starting folder (#91), or null when the
 * chat has no active worktree or the stored path would leave the sandbox folder. `TerminalAccess` still checks
 * that the folder exists before starting a shell.
 */
internal fun worktreeFolder(record: WorktreeEntity?, sandboxDir: File?): File? {
    val active = record?.takeIf { it.state == WorktreeState.ACTIVE && it.hostId == null } ?: return null
    val root = sandboxDir ?: return null
    return WorktreeRules.resolveInside(root, active.path)
}

internal const val WORKSPACE_MODE_TAG = "workspace-mode"
internal const val WORKTREE_SCOPE_TAG = app.stillwater.ui.files.FILE_SCOPE_TAG
