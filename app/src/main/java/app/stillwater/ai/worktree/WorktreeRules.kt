package app.stillwater.ai.worktree

import java.io.File

/**
 * #84: the safe names and paths for worktrees. Branch names and the folder under the sandbox are validated
 * before they can reach `git`; nothing is passed through a shell. Worktree folders live in the hidden
 * `.worktrees/` folder inside the sandbox folder (which [app.stillwater.ai.workspace.SandboxFiles] hides), and
 * every resolved path is checked to stay inside the sandbox folder's canonical path.
 */
object WorktreeRules {
    /** The hidden folder inside a sandbox folder that holds its worktrees. */
    const val WORKTREES_FOLDER = ".worktrees"

    /** The prefix of a worktree's branch. */
    const val BRANCH_PREFIX = "wavepool/"

    private val safeId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
    private val safeBranch = Regex("[A-Za-z0-9][A-Za-z0-9._/_-]{0,127}")

    /** The chat id as a single safe path segment / branch suffix, or null when it can't be used. */
    fun safeChatId(chatId: String): String? = chatId.takeIf { safeId.matches(it) }

    fun validChatId(chatId: String): Boolean = safeId.matches(chatId)

    /** The branch a chat's worktree uses, or null for an unsafe chat id. */
    fun branchFor(chatId: String): String? = safeChatId(chatId)?.let { BRANCH_PREFIX + it }

    /** The worktree folder relative to the sandbox folder, or null for an unsafe chat id. */
    fun relativePathFor(chatId: String): String? =
        safeChatId(chatId)?.let { "$WORKTREES_FOLDER/$it" }

    /**
     * A branch name git can safely be given as a branch (never an option, no control characters, no `..`
     * or `@{`, no segments that start with `.` or end in `.lock`, no trailing `.` or `/`). Generated
     * `wavepool/<chatId>` names always pass when [validChatId] does.
     */
    fun validBranchName(name: String): Boolean {
        if (name.isEmpty() || name.length > 128) return false
        if (name.startsWith("-") || !safeBranch.matches(name)) return false
        if (name.startsWith("/") || name.endsWith("/") || name.endsWith(".") || name.endsWith(".lock")) return false
        if (".." in name || "@{" in name || "//" in name) return false
        return name.split('/').none { it.isEmpty() || it.startsWith(".") || it.endsWith(".lock") }
    }

    /** Whether [relative] is exactly `.worktrees/<safe chat id>`; the only path shape a record may hold. */
    fun validStoredPath(relative: String): Boolean {
        val segments = relative.split('/')
        return segments.size == 2 && segments[0] == WORKTREES_FOLDER && validChatId(segments[1])
    }

    /** The folder for [chatId] inside [sandboxDir], or null when the id or path is unsafe. */
    fun pathFor(sandboxDir: File, chatId: String): File? {
        val relative = relativePathFor(chatId) ?: return null
        return resolveInside(sandboxDir, relative)
    }

    /**
     * Resolves [relative] under [sandboxDir], refusing anything outside it after resolving symbolic links and
     * `..` segments. Returns null for a path that isn't a worktree path or leaves the sandbox folder.
     */
    fun resolveInside(sandboxDir: File, relative: String): File? {
        if (!validStoredPath(relative)) return null
        val root = runCatching { sandboxDir.canonicalFile }.getOrNull() ?: return null
        val target = runCatching { File(sandboxDir, relative).canonicalFile }.getOrNull() ?: return null
        if (target == root) return null
        return target.takeIf { it.path.startsWith(root.path + File.separator) }
    }

    /**
     * Maps `git merge-tree --write-tree <base> <branch>`'s exit code: 0 is clean, 1 is a conflict, anything
     * else (an older Git without that form, or a failure) is [WorktreeMergeStatus.UNKNOWN].
     */
    fun mergeStatusFromProbe(exitCode: Int): WorktreeMergeStatus = when (exitCode) {
        0 -> WorktreeMergeStatus.CLEAN
        1 -> WorktreeMergeStatus.CONFLICT
        else -> WorktreeMergeStatus.UNKNOWN
    }

    /**
     * A branch that points at the same commit as the base is fresh, not merged; a different revision that the
     * base branch already contains (`merge-base --is-ancestor`) is merged.
     */
    fun isMerged(sameRevision: Boolean, ancestor: Boolean): Boolean = !sameRevision && ancestor

    /** Whether git's output for a failed merge says it stopped on conflicts. */
    fun looksLikeConflict(output: String): Boolean {
        val lower = output.lowercase()
        return "conflict" in lower || "automatic merge failed" in lower
    }
}
