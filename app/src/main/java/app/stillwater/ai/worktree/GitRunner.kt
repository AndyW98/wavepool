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
}
