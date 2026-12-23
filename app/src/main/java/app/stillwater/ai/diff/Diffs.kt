package app.stillwater.ai.diff

import app.stillwater.ai.worktree.GitPlace
import app.stillwater.ai.worktree.GitPlaceLookup
import app.stillwater.ai.worktree.GitRunner
import app.stillwater.ai.worktree.ProcessGitRunner
import app.stillwater.ai.worktree.RepositoryLookup
import app.stillwater.ai.worktree.WorktreeEntity
import app.stillwater.ai.worktree.WorktreeRules
import app.stillwater.ai.worktree.WorktreeState
import app.stillwater.ai.worktree.Worktrees
import java.io.File

/** Where the changed-files viewer is looking: the chat's active worktree, or its sandbox folder itself. */
data class DiffScope(
    val folder: File,
    val sandboxId: String? = null,
    val branch: String? = null,
    val detached: Boolean = false,
    /** The active worktree record when the folder is a worktree; null for the sandbox folder. */
    val worktree: WorktreeEntity? = null,
    /** #164: the host whose folder this is; null for this phone. */
    val host: GitPlace? = null,
) {
    val isWorktree: Boolean get() = worktree != null
}

sealed interface ChangesOutcome {
    data class Loaded(val scope: DiffScope, val status: GitStatus) : ChangesOutcome
    data class Unavailable(val reason: String) : ChangesOutcome
    data class Failed(val reason: String) : ChangesOutcome
}

sealed interface FileDiffOutcome {
    data class Loaded(val diff: DiffFile) : FileDiffOutcome
    data class Unavailable(val reason: String) : FileDiffOutcome
    data class Failed(val reason: String) : FileDiffOutcome
}

/** The status args: porcelain v2 with branch headers, every untracked file (`-uall`) and NUL-delimited records. */
internal val STATUS_V2_ARGS = listOf("status", "--porcelain=v2", "--branch", "-uall", "-z")

/** The older Git fallback when porcelain v2 isn't supported. */
internal val STATUS_V1_ARGS = listOf("status", "--porcelain", "-uall", "-z")

/** Whether [path] is a safe relative repository path for a Git command (no absolute paths, `.`/`..`, separators). */
internal fun safeRelativeDiffPath(path: String): Boolean {
    if (path.isEmpty() || path.length > 4096) return false
    if (path.startsWith("/") || path.startsWith("\\")) return false
    if (path.endsWith("/")) return false
    if (path.any { it.isISOControl() }) return false
    return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
}

/**
 * Builds the `git diff` arguments for one [ChangedFile] without a shell. Staged entries diff the index against
 * HEAD (`--cached`, with `--find-renames`); unstaged entries diff the working tree against the index; an
 * untracked file is compared with `/dev/null` using `--no-index` (which exits 1 when it differs); a conflicted
 * file uses the plain working-tree diff, because `--cached` only prints `* Unmerged path` and `git diff` gives
 * the combined conflict diff. [ignoreWhitespace] adds `--ignore-all-space` for every kind.
 */
internal fun diffArgs(file: ChangedFile, ignoreWhitespace: Boolean): List<String> = buildList {
    add("diff")
    when {
        file.untracked -> add("--no-index")
        file.status == ChangeStatus.CONFLICT -> Unit
        file.staged && !file.unstaged -> add("--cached")
        else -> Unit
    }
    if (!file.untracked) add("--no-ext-diff")
    add("--no-color")
    add("--unified=3")
    if (!file.untracked && file.status != ChangeStatus.CONFLICT && file.staged && !file.unstaged) {
        add(if (file.status == ChangeStatus.COPIED) "--find-copies" else "--find-renames")
    }
    if (ignoreWhitespace) add("--ignore-all-space")
    add("--")
    if (file.untracked) add("/dev/null")
    // Git only detects a rename when both the old and new paths are in the pathspec; with the new path alone it
    // reports a whole new file instead of "rename from/to".
    renameOldPath(file)?.let { add(it) }
    add(file.path)
}

/** The validated old path for a staged/unstaged renamed or copied entry, when Git should pair both pathspecs. */
private fun renameOldPath(file: ChangedFile): String? =
    file.oldPath?.takeIf {
        it != file.path && (file.status == ChangeStatus.RENAMED || file.status == ChangeStatus.COPIED)
    }

/**
 * #104: reads a repository's changed files and per-file diffs through the [GitRunner] port, for the local
 * sandbox folder or the chat's active worktree. It never shells out and never reads a file itself: every path is
 * checked to be a plain relative path inside the resolved folder (canonical containment, so a symlink can't
 * escape), and every git command uses fixed separate arguments.
 *
 * **Scope.** The repository is read where the chat runs (#164): on this phone, or in the sandbox's folder on its
 * Termux or paired computer ([hostPlace]); a host that can't be used never falls back to the phone. A folder that
 * isn't a Git repository, or a device without Git, returns [ChangesOutcome.Unavailable] with a message instead of failing or crashing.
 * Internal worktree folders (`.worktrees/…`) are filtered out of the changed-files list.
 */
class Diffs(
    private val git: GitRunner = ProcessGitRunner(),
    private val worktrees: Worktrees? = null,
    /** Resolves a sandbox id (null = Default) to its folder; in the app, `Sandboxes::folderForChat`. */
    private val sandboxFolder: suspend (sandboxId: String?) -> File? = { null },
    private val maxDiffChars: Int = DiffParser.MAX_DIFF_CHARS,
    private val maxDiffLines: Int = DiffParser.MAX_DIFF_LINES,
    /** #164: the chat's folder and Git on its execution host; null when it runs on this phone. */
    private val hostPlace: suspend (chatId: String?, sandboxId: String?) -> GitPlaceLookup? = { _, _ -> null },
) {
    /**
     * Resolves the folder and loads the status. The folder is the chat's active worktree when it has one inside
     * its sandbox folder, otherwise the sandbox folder itself.
     */
    suspend fun loadChanges(chatId: String?, sandboxId: String?): ChangesOutcome {
        val folder = when (val choice = resolveFolder(chatId, sandboxId)) {
            is FolderChoice.Unavailable -> return ChangesOutcome.Unavailable(choice.reason)
            is FolderChoice.Ready -> choice
        }
        val git = folder.host?.git ?: git
        val repo = when (val check = checkRepo(git, folder.folder)) {
            is RepoCheck.Unavailable -> return ChangesOutcome.Unavailable(check.reason)
            is RepoCheck.Ready -> check.folder
        }
        val status = when (val read = readStatus(git, repo)) {
            is StatusRead.Ok -> read.status
            is StatusRead.Failed -> {
                if (read.unavailable) return ChangesOutcome.Unavailable(read.reason)
                return ChangesOutcome.Failed(read.reason)
            }
        }
        return ChangesOutcome.Loaded(
            scope = DiffScope(
                folder = repo,
                sandboxId = sandboxId,
                branch = status.branch,
                detached = status.detached,
                worktree = folder.record,
                host = folder.host,
            ),
            status = status,
        )
    }

    /**
     * Loads one file's diff in [scope]. [ignoreWhitespace] maps to `--ignore-all-space`. A path outside the
     * scope folder (including via a symlink) is refused before Git runs.
     */
    suspend fun loadDiff(
        scope: DiffScope,
        file: ChangedFile,
        ignoreWhitespace: Boolean = false,
    ): FileDiffOutcome {
        val git = scope.host?.git ?: git
        val folder = scope.folder
        if (scope.host == null && !folder.isDirectory) return FileDiffOutcome.Unavailable(SANDBOX_MISSING)
        for (path in listOfNotNull(file.path, renameOldPath(file))) {
            if (!safeRelativeDiffPath(path) || !git.contains(folder, path)) return FileDiffOutcome.Failed(BAD_PATH)
        }
        val root = if (scope.host != null) folder else runCatching { folder.canonicalFile }.getOrNull()
            ?: return FileDiffOutcome.Unavailable(SANDBOX_MISSING)
        val result = git.run(root, diffArgs(file, ignoreWhitespace))
        if (result.unavailable) return FileDiffOutcome.Unavailable(result.error ?: ProcessGitRunner.UNAVAILABLE)
        // `--no-index` exits 1 when the files differ; every other diff exits 0 even for a binary or empty diff.
        val accepted = if (file.untracked) setOf(0, 1) else setOf(0)
        if (result.exitCode !in accepted) return FileDiffOutcome.Failed(result.reason)
        if (file.untracked && result.stdout.isBlank() && result.stderr.isNotBlank()) {
            return FileDiffOutcome.Failed(result.reason)
        }
        val diff = DiffParser.parse(result.stdout, file.path, maxDiffChars, maxDiffLines)
        return FileDiffOutcome.Loaded(diff)
    }

    private suspend fun resolveFolder(chatId: String?, sandboxId: String?): FolderChoice {
        when (val found = hostPlace(chatId, sandboxId)) {
            null -> Unit
            is GitPlaceLookup.Gone -> return FolderChoice.Unavailable(found.reason)
            is GitPlaceLookup.Ready -> return onHost(found.place, chatId)
        }
        val sandboxDir = sandboxFolder(sandboxId) ?: return FolderChoice.Unavailable(SANDBOX_MISSING)
        val manager = worktrees
        if (manager == null || chatId == null) return FolderChoice.Ready(sandboxDir, null)
        val record = manager.record(chatId)?.takeIf { it.state == WorktreeState.ACTIVE }
        val active = manager.activeFolder(chatId, sandboxDir)
        val worktree = record?.takeIf { active != null }
        return FolderChoice.Ready(active ?: sandboxDir, worktree)
    }

    /** The chat's active worktree on [place]'s host, or the sandbox's folder there. */
    private suspend fun onHost(place: GitPlace, chatId: String?): FolderChoice {
        val record = chatId?.let { worktrees?.record(it) }?.takeIf { it.state == WorktreeState.ACTIVE && it.hostId == place.hostId }
            ?: return FolderChoice.Ready(place.folder, null, place)
        val folder = place.git.worktreeFolder(place.folder, record.path) ?: return FolderChoice.Unavailable(SANDBOX_MISSING)
        return FolderChoice.Ready(folder, record, place)
    }

    private suspend fun checkRepo(git: GitRunner, folder: File): RepoCheck = when (val found = git.repositoryAt(folder)) {
        is RepositoryLookup.Here -> RepoCheck.Ready(found.root)
        RepositoryLookup.InParent -> RepoCheck.Unavailable(REPOSITORY_OUTSIDE)
        RepositoryLookup.None -> RepoCheck.Unavailable(NOT_A_REPOSITORY)
        RepositoryLookup.NoFolder -> RepoCheck.Unavailable(SANDBOX_MISSING)
        is RepositoryLookup.Unavailable -> RepoCheck.Unavailable(found.reason)
    }

    private suspend fun readStatus(git: GitRunner, folder: File): StatusRead {
        val v2 = git.run(folder, STATUS_V2_ARGS)
        if (v2.unavailable) return StatusRead.Failed(unavailable = true, reason = v2.error ?: ProcessGitRunner.UNAVAILABLE)
        if (v2.ok) return StatusRead.Ok(visible(GitStatusParser.parsePorcelainV2(v2.stdout)))
        // An older Git doesn't know --porcelain=v2: try porcelain v1 and resolve the branch separately.
        val v1 = git.run(folder, STATUS_V1_ARGS)
        if (v1.unavailable) return StatusRead.Failed(unavailable = true, reason = v1.error ?: ProcessGitRunner.UNAVAILABLE)
        if (!v1.ok) return StatusRead.Failed(unavailable = false, reason = v1.reason)
        val branch = readBranch(git, folder)
        val parsed = GitStatusParser.parsePorcelainV1(v1.stdout, branch.name, branch.detached)
        return StatusRead.Ok(visible(parsed))
    }

    private suspend fun readBranch(git: GitRunner, folder: File): BranchInfo {
        val symbolic = git.run(folder, listOf("symbolic-ref", "--short", "HEAD"))
        if (symbolic.ok) {
            cleanBranch(symbolic.stdout)?.let { return BranchInfo(it, detached = false) }
        }
        val current = git.run(folder, listOf("branch", "--show-current"))
        if (current.ok) {
            val name = cleanBranch(current.stdout)
            return BranchInfo(name, detached = name == null)
        }
        return BranchInfo(null, detached = true)
    }

    private fun cleanBranch(raw: String): String? = raw.trim()
        .takeIf { it.isNotEmpty() && it.none { ch -> ch.isISOControl() } }

    /** Worktrees live inside the sandbox folder; don't list their internal folders as changes of the sandbox. */
    private fun visible(status: GitStatus): GitStatus =
        status.copy(files = status.files.filterNot { isInternalPath(it.path) })

    private fun isInternalPath(path: String): Boolean =
        path == WorktreeRules.WORKTREES_FOLDER || path.startsWith(WorktreeRules.WORKTREES_FOLDER + "/")

    private sealed interface FolderChoice {
        data class Ready(val folder: File, val record: WorktreeEntity?, val host: GitPlace? = null) : FolderChoice
        data class Unavailable(val reason: String) : FolderChoice
    }

    private sealed interface RepoCheck {
        data class Ready(val folder: File) : RepoCheck
        data class Unavailable(val reason: String) : RepoCheck
    }

    private sealed interface StatusRead {
        data class Ok(val status: GitStatus) : StatusRead
        data class Failed(val unavailable: Boolean, val reason: String) : StatusRead
    }

    private data class BranchInfo(val name: String?, val detached: Boolean)

    companion object {
        const val SANDBOX_MISSING = "This sandbox folder is missing."
        const val NOT_A_REPOSITORY = "This folder isn't a Git repository."
        const val REPOSITORY_OUTSIDE = "Changes need the sandbox or worktree folder itself to be the Git repository."
        const val BAD_PATH = "That changed file has an unsafe path."
    }
}
