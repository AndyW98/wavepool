package app.stillwater.ai.worktree

import java.io.File

/** The result of one `git` run. [error] is set when git couldn't be run at all (missing, timed out). */
data class GitResult(
    val exitCode: Int,
    val stdout: String = "",
    val stderr: String = "",
    val error: String? = null,
) {
    /** True only when git ran and exited successfully. */
    val ok: Boolean get() = error == null && exitCode == 0

    /** True when git itself wasn't available (missing binary, timed out, blocked by the OS). */
    val unavailable: Boolean get() = error != null

    /** A short human-readable reason when the run didn't succeed. */
    val reason: String
        get() = error
            ?: stderr.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
            ?: stdout.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
            ?: "git exited with code $exitCode."
}

/**
 * #84: the one port for running Git for worktrees. Arguments are passed separately (never through a shell),
 * so a branch or path can't become a shell command. The real implementation is [ProcessGitRunner]; tests
 * use a fake. A directory and args are always given explicitly.
 */
interface GitRunner {
    suspend fun run(dir: File, args: List<String>): GitResult

    /** Whether [dir] is a folder where this runner's Git works; null when that couldn't be found out. */
    suspend fun isFolder(dir: File): Boolean? = dir.isDirectory

    /** Whether anything is at [path]; null when that couldn't be found out (an unreachable host). */
    suspend fun exists(path: File): Boolean? = path.exists()

    /** Makes sure [dir]'s parent folder is there for `git worktree add`; false when it can't be made. */
    suspend fun makeParent(dir: File): Boolean = dir.parentFile?.let { it.exists() || it.mkdirs() } ?: true

    /** The worktree folder [relative] (a [WorktreeRules.validStoredPath]) inside [sandboxDir], or null when it would leave it. */
    fun worktreeFolder(sandboxDir: File, relative: String): File? = WorktreeRules.resolveInside(sandboxDir, relative)

    /** Whether the repository file [path] stays inside [root] (no symbolic link out of it). */
    fun contains(root: File, path: String): Boolean {
        val base = runCatching { root.canonicalFile }.getOrNull() ?: return false
        val target = runCatching { File(base, path).canonicalFile }.getOrNull() ?: return false
        return target.path.startsWith(base.path + File.separator)
    }

    /** Whether [dir] itself is the top folder of a Git repository. */
    suspend fun repositoryAt(dir: File): RepositoryLookup {
        if (!dir.isDirectory) return RepositoryLookup.NoFolder
        val top = run(dir, listOf("rev-parse", "--show-toplevel"))
        if (top.unavailable) return RepositoryLookup.Unavailable(top.reason)
        val raw = top.stdout.trim()
        if (!top.ok || raw.isEmpty()) return RepositoryLookup.None
        val root = runCatching { File(raw).canonicalFile }.getOrNull() ?: return RepositoryLookup.None
        val folder = runCatching { dir.canonicalFile }.getOrNull() ?: return RepositoryLookup.None
        return if (root == folder) RepositoryLookup.Here(folder) else RepositoryLookup.InParent
    }

    /** Why a worktree just made at [dir] can't be used by chats; null when it can. The worktree is then undone. */
    suspend fun worktreeProblem(dir: File): String? = null
}

/** What [GitRunner.repositoryAt] found. */
sealed interface RepositoryLookup {
    /** The folder is the repository's top folder, [root]. */
    data class Here(val root: File) : RepositoryLookup

    /** The folder sits inside a larger repository. */
    data object InParent : RepositoryLookup
    data object None : RepositoryLookup
    data object NoFolder : RepositoryLookup

    /** Git can't be used there: it's missing, or its host can't be reached. */
    data class Unavailable(val reason: String) : RepositoryLookup
}
