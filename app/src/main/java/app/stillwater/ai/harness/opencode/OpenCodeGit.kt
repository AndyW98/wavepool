package app.stillwater.ai.harness.opencode

import app.stillwater.ai.worktree.GitPlace
import app.stillwater.ai.worktree.GitPlaceLookup
import app.stillwater.ai.worktree.GitResult
import app.stillwater.ai.worktree.GitRunner
import app.stillwater.ai.worktree.RepositoryLookup
import app.stillwater.ai.worktree.WorktreeRules
import app.stillwater.ai.worktree.Worktrees
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * #164: Git on an OpenCode host, in Termux or on a paired computer, through [OpenCodeApi.runProgram]: the program is
 * `git` with separate arguments that no shell parses, started from the workspace folder with `-C <folder>`.
 *
 * Hooks and the file system monitor are switched off, because both are commands a repository's own config can name.
 * Other config that names commands (filters, external diffs) stays the owner's: a chat can't write inside `.git`
 * ([OpenCodeEventMapper]). Folders passed as [File] are paths on the host; they are never opened on the phone.
 */
class OpenCodeGitRunner(
    private val host: OpenCodeHost,
    private val maxOutputChars: Int = 256 * 1024,
) : GitRunner {
    override suspend fun run(dir: File, args: List<String>): GitResult {
        if (args.any { arg -> arg.any { it.isISOControl() } }) return GitResult(-1, error = "A Git argument contained control characters.")
        val ran = program("git", listOf("--no-pager") + SAFE_CONFIG + listOf("-C", dir.path) + args)
        // One output stream: what a failed Git printed is its reason.
        return if (ran.error == null && ran.exitCode != 0) ran.copy(stderr = ran.stdout) else ran
    }

    override suspend fun isFolder(dir: File): Boolean? = test("-d", dir)

    override suspend fun exists(path: File): Boolean? = test("-e", path)

    /** `git worktree add` makes the parent folder itself. */
    override suspend fun makeParent(dir: File) = true

    override fun worktreeFolder(sandboxDir: File, relative: String): File? =
        File(sandboxDir, relative).takeIf { WorktreeRules.validStoredPath(relative) }

    /** The host's own `git status` named the path, and Git doesn't follow links out of a repository. */
    override fun contains(root: File, path: String) = true

    /** Asks for the folder's place in its repository, not the repository's path: that may differ by a symbolic link. */
    override suspend fun repositoryAt(dir: File): RepositoryLookup {
        val prefix = run(dir, listOf("rev-parse", "--show-prefix"))
        val said = prefix.stdout.trim()
        return when {
            prefix.unavailable -> RepositoryLookup.Unavailable(prefix.reason)
            prefix.ok -> if (said.isEmpty()) RepositoryLookup.Here(dir) else RepositoryLookup.InParent
            "cannot change to" in said -> RepositoryLookup.NoFolder
            "dubious ownership" in said -> RepositoryLookup.Unavailable(
                "Git on ${host.displayName} won’t use this folder because another user owns it.",
            )
            else -> RepositoryLookup.None
        }
    }

    /**
     * A worktree is a repository folder of its own to OpenCode, so only an `opencode.json` that is committed reaches it.
     * Without one its chats would have no permission rules, and Wave Pool would refuse every message.
     */
    override suspend fun worktreeProblem(dir: File): String? {
        val problems = try {
            OpenCodePermissions.boundaryProblems(host.api.agentRules(dir.path))
        } catch (e: IOException) {
            return "Couldn’t check the new worktree’s permission rules on ${host.displayName}: ${e.message}"
        }
        return if (problems.isEmpty()) null else NO_RULES
    }

    private suspend fun test(flag: String, path: File): Boolean? =
        program("test", listOf(flag, path.path)).takeIf { it.error == null }?.let { it.exitCode == 0 }

    private suspend fun program(command: String, args: List<String>): GitResult = try {
        val result = host.api.runProgram(host.workspaceRoot, command, args, ENVIRONMENT, maxOutputChars)
        GitResult(result.exitCode, stdout = result.output)
    } catch (e: CancellationException) {
        throw e
    } catch (_: ProgramNotStartedException) {
        GitResult(-1, error = "$command couldn’t be started on ${host.displayName}. Install Git there, then try again.")
    } catch (e: IOException) {
        GitResult(-1, error = "${host.displayName}: ${e.message}")
    }

    /**
     * Makes the sandbox's folder [dir] a repository of its own, so Changes and Tasks have something to work on: the
     * workspace's `opencode.json` is copied in first (a repository inside the workspace no longer inherits it), then
     * `git init` and one commit of the files already there. Null when it worked, else why not. The owner starts this.
     */
    suspend fun setUp(dir: File): String? {
        try {
            host.api.ensureFolder(host.workspaceRoot, dir.path)
        } catch (e: IOException) {
            return "${host.displayName}: ${e.message}"
        }
        when (val now = repositoryAt(dir)) {
            is RepositoryLookup.Here -> return "This folder is already a Git repository."
            is RepositoryLookup.Unavailable -> return now.reason
            else -> Unit
        }
        val copied = program("cp", listOf("-n", "--", "${host.workspaceRoot.trimEnd('/')}/$CONFIG", File(dir, CONFIG).path))
        if (copied.unavailable) return copied.reason
        val there = program("test", listOf("-f", File(dir, CONFIG).path))
        if (there.unavailable) return there.reason
        if (!there.ok) {
            return "Put $CONFIG with the recommended permissions in ${host.workspaceRoot} on ${host.displayName} first (Settings → AI → Hosts)."
        }
        val steps = buildList {
            add(listOf("init", "-q", "-b", "main"))
            add(listOf("add", "-A"))
        }
        steps.forEach { args -> run(dir, args).let { if (!it.ok) return "Git couldn’t set up the folder: ${it.reason}" } }
        // Merging and committing need a name. Only when the host has none is one set, for this repository alone.
        if (!run(dir, listOf("config", "user.email")).ok) {
            for ((key, value) in listOf("user.name" to "Wave Pool", "user.email" to "wavepool@localhost")) {
                run(dir, listOf("config", key, value)).let { if (!it.ok) return "Git couldn’t set up the folder: ${it.reason}" }
            }
        }
        val saved = run(dir, listOf("commit", "-q", "--no-gpg-sign", "-m", "Files when Git was set up"))
        return if (saved.ok) null else "Git couldn’t save the first version: ${saved.reason}"
    }

    companion object {
        const val CONFIG = "opencode.json"
        const val NO_RULES = "A parallel task needs the sandbox folder’s opencode.json, with Wave Pool’s recommended permissions, " +
            "committed to Git on the host. Commit it in the Terminal tab, then try again."
        private val SAFE_CONFIG = listOf("-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null", "-c", "core.safecrlf=false")
        private val ENVIRONMENT = mapOf(
            "GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0", "LC_ALL" to "C", "GIT_EDITOR" to "true", "TERM" to "dumb",
        )
    }
}

/** #164: finds the Git of the host a sandbox or chat runs on. */
class HostGit(
    /** The saved host by id, or null when it was removed. */
    private val hostOf: suspend (hostId: String) -> OpenCodeHost?,
) {
    suspend fun place(hostId: String, sandboxId: String, maxOutputChars: Int = 256 * 1024): GitPlaceLookup {
        val host = hostOf(hostId) ?: return GitPlaceLookup.Gone(Worktrees.HOST_GONE)
        val folder = File(host.workingDirFor(sandboxId))
        return GitPlaceLookup.Ready(GitPlace(hostId, host.displayName, folder, OpenCodeGitRunner(host, maxOutputChars)))
    }
}
