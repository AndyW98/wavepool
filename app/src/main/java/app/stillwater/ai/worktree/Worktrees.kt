package app.stillwater.ai.worktree

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** What [Worktrees.inspect] found in a directory: a Git repository ready for worktrees, or why not. */
sealed interface RepoInspection {
    /** [root] is the repository root (the sandbox folder itself); [branch] is its checked-out branch, if any. */
    data class Ready(val root: File, val branch: String?) : RepoInspection

    data class Unavailable(val reason: String) : RepoInspection
}

/**
 * #84: the result of a worktree action. [record] is the row after the action when one exists; [message] is
 * what the owner can be shown (a reason or a short confirmation), or null when there's nothing to say.
 */
sealed interface WorktreeOutcome {
    val record: WorktreeEntity?
    val message: String?

    val ok: Boolean get() = this is Done

    /** The action succeeded. */
    data class Done(override val record: WorktreeEntity?, override val message: String? = null) : WorktreeOutcome

    /** The action didn't run because it isn't allowed in the current state. */
    data class Refused(val reason: String, override val record: WorktreeEntity? = null) : WorktreeOutcome {
        override val message: String get() = reason
    }

    /** Git or the sandbox folder couldn't be used (for example Git isn't available on this device). */
    data class Unavailable(val reason: String, override val record: WorktreeEntity? = null) : WorktreeOutcome {
        override val message: String get() = reason
    }

    /** Git ran but failed. */
    data class Failed(val reason: String, override val record: WorktreeEntity? = null) : WorktreeOutcome {
        override val message: String get() = reason
    }
}

/**
 * #84: Git worktree operations for parallel chat tasks. A worktree lives inside its sandbox folder
 * (`<sandbox>/.worktrees/<chatId>`) on the branch `wavepool/<chatId>`; [sandboxFolder] resolves a sandbox id to
 * its folder (in the app, `Sandboxes.folderForChat`). Every Git command goes through [GitRunner] with separate
 * arguments, and only [WorktreeRules]-valid names and paths are passed to it.
 *
 * **Worktrees are not a security boundary.** They are hidden folders inside the sandbox folder, so the
 * sandbox's settings and approvals still apply to every tool call; [activeFolder] only ever returns a folder
 * inside the sandbox folder.
 *
 * Operations are serialised with one mutex, so two parallel tasks can't race `git worktree add`/`merge` on the
 * same repository. Only [merge] and [remove] change files outside a worktree, and both are explicit actions
 * that the UI confirms.
 */
class Worktrees(
    private val dao: WorktreeDao,
    private val git: GitRunner = ProcessGitRunner(),
    private val sandboxFolder: suspend (sandboxId: String) -> File? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    /** #164: a sandbox's folder and Git on an execution host. */
    private val hostPlace: suspend (hostId: String, sandboxId: String) -> GitPlaceLookup =
        { _, _ -> GitPlaceLookup.Gone(HOST_GONE) },
    /** #164: a chat's folder on its host changed, so a harness session opened in the old one can't go on. */
    private val onHostFolderChanged: suspend (chatId: String) -> Unit = {},
) {
    private val lock = Mutex()

    /** The sandbox's folder on [hostId] (null: this phone). */
    suspend fun place(hostId: String?, sandboxId: String): GitPlaceLookup =
        if (hostId != null) hostPlace(hostId, sandboxId)
        else sandboxFolder(sandboxId)?.let { GitPlaceLookup.Ready(GitPlace.phone(it, git)) } ?: GitPlaceLookup.Gone(SANDBOX_MISSING)

    fun observe(sandboxId: String): Flow<List<WorktreeEntity>> = dao.observeForSandbox(sandboxId)

    fun observeAll(): Flow<List<WorktreeEntity>> = dao.observeAll()

    fun observeChat(chatId: String): Flow<WorktreeEntity?> = dao.observeForChat(chatId)

    suspend fun list(sandboxId: String): List<WorktreeEntity> = dao.forSandbox(sandboxId)

    suspend fun record(chatId: String): WorktreeEntity? = dao.get(chatId)

    /**
     * The folder a chat's tools should use while its worktree is active: the worktree folder, but only when it
     * is inside [sandboxDir] and still exists. Null falls back to the sandbox folder itself.
     */
    suspend fun activeFolder(chatId: String, sandboxDir: File?): File? {
        val record = dao.get(chatId)?.takeIf { it.state == WorktreeState.ACTIVE && it.hostId == null } ?: return null
        val root = sandboxDir ?: return null
        val folder = WorktreeRules.resolveInside(root, record.path) ?: return null
        return folder.takeIf { it.isDirectory }
    }

    /**
     * #164: the folder an external harness (or the terminal) uses on [hostId] for a chat: its active worktree there, or
     * [sandboxDir]. Null when the worktree should be there but isn't, so work never lands in the shared folder by surprise.
     */
    suspend fun folderOnHost(chatId: String, hostId: String, sandboxDir: String): String? {
        val record = dao.get(chatId)?.takeIf { it.state == WorktreeState.ACTIVE && it.hostId == hostId } ?: return sandboxDir
        val place = (hostPlace(hostId, record.sandboxId) as? GitPlaceLookup.Ready)?.place ?: return null
        val folder = place.git.worktreeFolder(place.folder, record.path) ?: return null
        return folder.path.takeIf { place.git.isFolder(folder) == true }
    }

    /** Whether [dir] is a Git repository whose root is the folder itself, with Git available. */
    suspend fun available(dir: File): Boolean = inspect(dir) is RepoInspection.Ready

    /**
     * Checks [dir] for worktrees. The folder itself must be the repository root: if it sits inside a larger
     * repository, a worktree inside it could change files outside the sandbox folder, so that is refused.
     */
    suspend fun inspect(dir: File): RepoInspection = inspect(GitPlace.phone(dir, git))

    suspend fun inspect(place: GitPlace): RepoInspection = when (val found = place.git.repositoryAt(place.folder)) {
        is RepositoryLookup.Here -> RepoInspection.Ready(found.root, currentBranch(place.git, found.root))
        RepositoryLookup.InParent -> RepoInspection.Unavailable(REPOSITORY_NOT_SANDBOX)
        RepositoryLookup.None -> RepoInspection.Unavailable(NOT_A_REPOSITORY)
        RepositoryLookup.NoFolder -> RepoInspection.Unavailable(SANDBOX_MISSING)
        is RepositoryLookup.Unavailable -> RepoInspection.Unavailable(found.reason)
    }

    /**
     * Creates the chat's worktree on `wavepool/<chatId>` at `.worktrees/<chatId>`, branching from [baseBranch]
     * or the repository's current branch. The record is saved only after Git succeeds.
     */
    suspend fun createForChat(
        chatId: String,
        sandboxId: String,
        sandboxDir: File,
        baseBranch: String? = null,
    ): WorktreeOutcome = createForChat(chatId, sandboxId, GitPlace.phone(sandboxDir, git), baseBranch)

    suspend fun createForChat(
        chatId: String,
        sandboxId: String,
        place: GitPlace,
        baseBranch: String? = null,
    ): WorktreeOutcome = lock.withLock {
        val git = place.git
        val branch = WorktreeRules.branchFor(chatId)
            ?: return@withLock WorktreeOutcome.Refused("This chat can't be given a worktree branch.")
        val relative = WorktreeRules.relativePathFor(chatId)
            ?: return@withLock WorktreeOutcome.Refused("This chat can't be given a worktree folder.")
        val existing = dao.get(chatId)
        if (existing != null) {
            return@withLock if (existing.state == WorktreeState.ACTIVE) {
                WorktreeOutcome.Done(existing, "This chat already has a worktree.")
            } else {
                WorktreeOutcome.Refused("This chat's worktree was already ${existing.state.label.lowercase()}.", existing)
            }
        }
        val repo = when (val inspection = inspect(place)) {
            is RepoInspection.Unavailable -> return@withLock WorktreeOutcome.Unavailable(inspection.reason)
            is RepoInspection.Ready -> inspection
        }
        val base = baseBranch ?: repo.branch
        if (base == null) return@withLock WorktreeOutcome.Refused(NO_BRANCH)
        if (!WorktreeRules.validBranchName(base)) return@withLock WorktreeOutcome.Refused(UNSAFE_BRANCH)
        val target = git.worktreeFolder(place.folder, relative)
            ?: return@withLock WorktreeOutcome.Refused("The worktree folder would leave the sandbox.")
        when (git.exists(target)) {
            true -> return@withLock WorktreeOutcome.Refused("A folder already exists at $relative.")
            null -> return@withLock WorktreeOutcome.Unavailable(UNREACHABLE)
            false -> Unit
        }
        if (!git.makeParent(target)) {
            return@withLock WorktreeOutcome.Failed("Couldn't make the ${WorktreeRules.WORKTREES_FOLDER} folder.")
        }
        val added = git.run(repo.root, listOf("worktree", "add", "-b", branch, target.absolutePath, base))
        if (added.unavailable) return@withLock WorktreeOutcome.Unavailable(added.error ?: ProcessGitRunner.UNAVAILABLE)
        if (!added.ok) return@withLock WorktreeOutcome.Failed("Couldn't create the worktree: ${added.reason}")
        git.worktreeProblem(target)?.let { problem ->
            // The worktree was made a moment ago and holds nothing yet: undo it, branch included.
            git.run(repo.root, listOf("worktree", "remove", "--force", target.absolutePath))
            git.run(repo.root, listOf("branch", "-D", branch))
            return@withLock WorktreeOutcome.Refused(problem)
        }
        val now = clock()
        val record = WorktreeEntity(
            chatId = chatId,
            sandboxId = sandboxId,
            branch = branch,
            baseBranch = base,
            path = relative,
            createdAt = now,
            updatedAt = now,
            state = WorktreeState.ACTIVE,
            mergeStatus = WorktreeMergeStatus.CLEAN,
            hostId = place.hostId,
        )
        dao.upsert(record)
        if (place.hostId != null) onHostFolderChanged(chatId)
        WorktreeOutcome.Done(record, "Worktree ready on branch $branch.")
    }

    /**
     * Re-checks the worktree's branch against its base branch and saves the last merge status. An older Git
     * without `git merge-tree --write-tree` leaves the status [WorktreeMergeStatus.UNKNOWN].
     */
    suspend fun refresh(chatId: String): WorktreeOutcome = lock.withLock { refreshLocked(chatId) }

    /** Re-checks every active worktree in a sandbox; returns the first problem, or the last record after updating. */
    suspend fun refreshAll(sandboxId: String): WorktreeOutcome = lock.withLock {
        val active = dao.forSandbox(sandboxId).filter { it.state == WorktreeState.ACTIVE }
        var firstProblem: WorktreeOutcome? = null
        var last: WorktreeEntity? = null
        for (record in active) {
            val outcome = refreshLocked(record.chatId)
            last = outcome.record ?: last
            if (firstProblem == null && !outcome.ok) firstProblem = outcome
        }
        firstProblem ?: WorktreeOutcome.Done(last)
    }

    /**
     * Merges the worktree's branch into the base branch in the sandbox folder, with an explicit git merge
     * (never automatic conflict resolution). Refuses an uncommitted worktree, a detected conflict, or a
     * sandbox folder that isn't on the base branch. If git's merge fails anyway, it is aborted and the
     * failure is returned. On success the record becomes [WorktreeState.MERGED]; the folder and branch stay.
     */
    suspend fun merge(chatId: String): WorktreeOutcome = lock.withLock {
        val record = dao.get(chatId) ?: return@withLock WorktreeOutcome.Refused("This chat has no worktree.")
        when (record.state) {
            WorktreeState.REMOVED -> return@withLock WorktreeOutcome.Refused("This worktree was removed.", record)
            WorktreeState.MERGED -> return@withLock WorktreeOutcome.Refused(
                "This branch is already merged into ${record.baseBranch}.", record,
            )
            WorktreeState.ACTIVE -> Unit
        }
        val place = when (val found = place(record.hostId, record.sandboxId)) {
            is GitPlaceLookup.Gone -> return@withLock WorktreeOutcome.Unavailable(found.reason, record)
            is GitPlaceLookup.Ready -> found.place
        }
        val git = place.git
        val repo = when (val inspection = inspect(place)) {
            is RepoInspection.Unavailable -> return@withLock WorktreeOutcome.Unavailable(inspection.reason, record)
            is RepoInspection.Ready -> inspection
        }
        if (!WorktreeRules.validBranchName(record.branch) || !WorktreeRules.validBranchName(record.baseBranch)) {
            return@withLock WorktreeOutcome.Refused(UNSAFE_BRANCH, record)
        }
        val target = git.worktreeFolder(place.folder, record.path)
            ?: return@withLock WorktreeOutcome.Refused("The worktree folder would leave the sandbox.", record)
        val present = git.isFolder(target) ?: return@withLock WorktreeOutcome.Unavailable(UNREACHABLE, record)
        if (!present) {
            val updated = update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE)
            return@withLock WorktreeOutcome.Failed("The worktree folder is missing at ${record.path}.", updated)
        }
        val dirty = git.run(target, listOf("status", "--porcelain"))
        if (dirty.unavailable) return@withLock WorktreeOutcome.Unavailable(dirty.error ?: ProcessGitRunner.UNAVAILABLE, record)
        if (!dirty.ok) return@withLock WorktreeOutcome.Failed("Couldn't check the worktree: ${dirty.reason}", record)
        if (dirty.stdout.isNotBlank()) {
            return@withLock WorktreeOutcome.Refused("Commit or discard changes in the worktree before merging.", record)
        }
        val branchRevision = revision(git, repo.root, record.branch)
            ?: return@withLock WorktreeOutcome.Failed("The worktree branch ${record.branch} is missing.", record)
        val baseRevision = revision(git, repo.root, record.baseBranch)
            ?: return@withLock WorktreeOutcome.Failed("The base branch ${record.baseBranch} is missing.", record)
        if (currentBranch(git, repo.root) != record.baseBranch) {
            return@withLock WorktreeOutcome.Refused(
                "Check out ${record.baseBranch} in the sandbox folder before merging.", record,
            )
        }
        if (branchRevision == baseRevision) {
            return@withLock WorktreeOutcome.Refused("There are no new commits on ${record.branch} to merge.", record)
        }
        val ancestor = git.run(repo.root, listOf("merge-base", "--is-ancestor", record.branch, record.baseBranch))
        if (ancestor.unavailable) {
            return@withLock WorktreeOutcome.Unavailable(ancestor.error ?: ProcessGitRunner.UNAVAILABLE, record)
        }
        if (WorktreeRules.isMerged(branchRevision == baseRevision, ancestor.ok)) {
            val updated = update(record, WorktreeState.MERGED, WorktreeMergeStatus.MERGED)
            return@withLock WorktreeOutcome.Done(updated, "Already merged into ${record.baseBranch}.")
        }
        val probe = git.run(repo.root, listOf("merge-tree", "--write-tree", record.baseBranch, record.branch))
        if (probe.unavailable) return@withLock WorktreeOutcome.Unavailable(probe.error ?: ProcessGitRunner.UNAVAILABLE, record)
        val probed = WorktreeRules.mergeStatusFromProbe(probe.exitCode)
        if (probed == WorktreeMergeStatus.CONFLICT) {
            val updated = update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.CONFLICT)
            return@withLock WorktreeOutcome.Refused(
                "Resolve conflicts between ${record.baseBranch} and ${record.branch} before merging.", updated,
            )
        }
        val merged = git.run(repo.root, listOf("merge", "--no-edit", record.branch))
        if (merged.unavailable) return@withLock WorktreeOutcome.Unavailable(merged.error ?: ProcessGitRunner.UNAVAILABLE, record)
        if (!merged.ok) {
            git.run(repo.root, listOf("merge", "--abort"))
            val conflict = WorktreeRules.looksLikeConflict(merged.stderr + "\n" + merged.stdout)
            val nextStatus = if (conflict) WorktreeMergeStatus.CONFLICT else WorktreeMergeStatus.UNKNOWN
            val updated = update(record, WorktreeState.ACTIVE, nextStatus)
            return@withLock if (conflict) {
                WorktreeOutcome.Refused("Merging ${record.branch} into ${record.baseBranch} hit conflicts and was undone.", updated)
            } else {
                WorktreeOutcome.Failed("Couldn't merge ${record.branch} into ${record.baseBranch}: ${merged.reason}", updated)
            }
        }
        val updated = update(record, WorktreeState.MERGED, WorktreeMergeStatus.MERGED)
        WorktreeOutcome.Done(updated, "Merged ${record.branch} into ${record.baseBranch}.")
    }

    /**
     * Removes the worktree folder with `git worktree remove --force` and marks the record [WorktreeState.REMOVED].
     * The branch is deliberately kept (nothing is deleted automatically); a missing worktree still marks the
     * record removed. The UI confirms this first because uncommitted work in the folder is lost.
     */
    suspend fun remove(chatId: String): WorktreeOutcome = lock.withLock {
        val record = dao.get(chatId) ?: return@withLock WorktreeOutcome.Refused("This chat has no worktree.")
        if (record.state == WorktreeState.REMOVED) {
            return@withLock WorktreeOutcome.Done(record, "The worktree was already removed.")
        }
        val place = when (val found = place(record.hostId, record.sandboxId)) {
            is GitPlaceLookup.Gone -> {
                val updated = update(record, WorktreeState.REMOVED, record.mergeStatus)
                return@withLock WorktreeOutcome.Done(
                    updated,
                    if (record.hostId == null) "Removed the worktree. Branch ${record.branch} was kept."
                    else "That host was removed from Wave Pool, so the worktree is off this list. Its folder is still on the host.",
                )
            }
            is GitPlaceLookup.Ready -> found.place
        }
        val git = place.git
        val target = git.worktreeFolder(place.folder, record.path)
            ?: return@withLock WorktreeOutcome.Refused("The worktree folder would leave the sandbox.", record)
        // On a host, "not there" only counts once the repository itself answered.
        if (record.hostId != null) (inspect(place) as? RepoInspection.Unavailable)?.let {
            return@withLock WorktreeOutcome.Unavailable(it.reason, record)
        }
        val present = git.exists(target) ?: return@withLock WorktreeOutcome.Unavailable(UNREACHABLE, record)
        if (!present) {
            val updated = update(record, WorktreeState.REMOVED, record.mergeStatus)
            return@withLock WorktreeOutcome.Done(updated, "The worktree folder was already gone. Branch ${record.branch} was kept.")
        }
        val repo = when (val inspection = inspect(place)) {
            is RepoInspection.Unavailable -> return@withLock WorktreeOutcome.Unavailable(inspection.reason, record)
            is RepoInspection.Ready -> inspection
        }
        val removed = git.run(repo.root, listOf("worktree", "remove", "--force", target.absolutePath))
        if (removed.unavailable) {
            return@withLock WorktreeOutcome.Unavailable(removed.error ?: ProcessGitRunner.UNAVAILABLE, record)
        }
        if (!removed.ok) {
            // A stale registration or an older git: prune, then report if the folder is still there.
            git.run(repo.root, listOf("worktree", "prune"))
            if (git.exists(target) != false) {
                return@withLock WorktreeOutcome.Failed("Couldn't remove the worktree: ${removed.reason}", record)
            }
        }
        val updated = update(record, WorktreeState.REMOVED, record.mergeStatus)
        WorktreeOutcome.Done(updated, "Removed the worktree folder. Branch ${record.branch} was kept.")
    }

    private suspend fun refreshLocked(chatId: String): WorktreeOutcome {
        val record = dao.get(chatId) ?: return WorktreeOutcome.Refused("This chat has no worktree.")
        if (record.state != WorktreeState.ACTIVE) return WorktreeOutcome.Done(record)
        val place = when (val found = place(record.hostId, record.sandboxId)) {
            is GitPlaceLookup.Gone -> return WorktreeOutcome.Unavailable(
                found.reason, update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE),
            )
            is GitPlaceLookup.Ready -> found.place
        }
        val git = place.git
        val repo = when (val inspection = inspect(place)) {
            is RepoInspection.Unavailable -> return WorktreeOutcome.Unavailable(
                inspection.reason, update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE),
            )
            is RepoInspection.Ready -> inspection
        }
        if (!WorktreeRules.validBranchName(record.branch) || !WorktreeRules.validBranchName(record.baseBranch)) {
            val updated = update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE)
            return WorktreeOutcome.Unavailable(UNSAFE_BRANCH, updated)
        }
        val branchRevision = revision(git, repo.root, record.branch)
        val baseRevision = revision(git, repo.root, record.baseBranch)
        if (branchRevision == null || baseRevision == null) {
            val updated = update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE)
            return WorktreeOutcome.Unavailable(PROBE_UNAVAILABLE, updated)
        }
        if (branchRevision == baseRevision) {
            // A freshly created branch points at the base branch: nothing to merge yet.
            return WorktreeOutcome.Done(update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.CLEAN))
        }
        val ancestor = git.run(repo.root, listOf("merge-base", "--is-ancestor", record.branch, record.baseBranch))
        if (ancestor.unavailable) {
            return WorktreeOutcome.Unavailable(
                ancestor.error ?: ProcessGitRunner.UNAVAILABLE,
                update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE),
            )
        }
        if (WorktreeRules.isMerged(branchRevision == baseRevision, ancestor.ok)) {
            return WorktreeOutcome.Done(update(record, WorktreeState.MERGED, WorktreeMergeStatus.MERGED))
        }
        val probe = git.run(repo.root, listOf("merge-tree", "--write-tree", record.baseBranch, record.branch))
        if (probe.unavailable) {
            return WorktreeOutcome.Unavailable(
                probe.error ?: ProcessGitRunner.UNAVAILABLE,
                update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE),
            )
        }
        return WorktreeOutcome.Done(update(record, WorktreeState.ACTIVE, WorktreeRules.mergeStatusFromProbe(probe.exitCode)))
    }

    private suspend fun currentBranch(git: GitRunner, root: File): String? {
        val symbolic = git.run(root, listOf("symbolic-ref", "--short", "HEAD"))
        if (symbolic.ok) symbolic.stdout.trim().takeIf { WorktreeRules.validBranchName(it) }?.let { return it }
        val show = git.run(root, listOf("branch", "--show-current"))
        if (show.ok) show.stdout.trim().takeIf { WorktreeRules.validBranchName(it) }?.let { return it }
        return null
    }

    /** The commit a branch points at, or null when it doesn't exist or Git couldn't read it. */
    private suspend fun revision(git: GitRunner, root: File, branch: String): String? {
        if (!WorktreeRules.validBranchName(branch)) return null
        val result = git.run(root, listOf("rev-parse", "--verify", "--quiet", "refs/heads/$branch"))
        if (!result.ok) return null
        return result.stdout.trim().takeIf { it.isNotEmpty() }
    }

    private suspend fun update(record: WorktreeEntity, state: WorktreeState, status: WorktreeMergeStatus): WorktreeEntity {
        val at = clock()
        dao.updateStatus(record.chatId, state, status, at)
        if (record.hostId != null && state != record.state) onHostFolderChanged(record.chatId)
        return record.copy(state = state, mergeStatus = status, updatedAt = at)
    }

    companion object {
        const val NOT_A_REPOSITORY = "This sandbox folder isn't a Git repository."
        const val REPOSITORY_NOT_SANDBOX = "Worktrees need the sandbox folder itself to be the Git repository."
        const val SANDBOX_MISSING = "This sandbox folder is missing."
        const val HOST_GONE = "The host this sandbox ran on was removed. Choose where it runs under Runs on."
        const val UNREACHABLE = "The host didn't answer, so nothing was changed. Try again when it's running."
        const val NO_BRANCH = "Check out a branch in the sandbox folder first: a worktree branches from the current branch."
        const val UNSAFE_BRANCH = "That branch name can't be used for a worktree."
        const val PROBE_UNAVAILABLE = "Couldn't check this worktree: its branch or base branch may be gone."
    }
}
