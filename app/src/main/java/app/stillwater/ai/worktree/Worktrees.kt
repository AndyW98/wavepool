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
) {
    private val lock = Mutex()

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
        val record = dao.get(chatId)?.takeIf { it.state == WorktreeState.ACTIVE } ?: return null
        val root = sandboxDir ?: return null
        val folder = WorktreeRules.resolveInside(root, record.path) ?: return null
        return folder.takeIf { it.isDirectory }
    }

    /** Whether [dir] is a Git repository whose root is the folder itself, with Git available. */
    suspend fun available(dir: File): Boolean = inspect(dir) is RepoInspection.Ready

    /**
     * Checks [dir] for worktrees. The folder itself must be the repository root: if it sits inside a larger
     * repository, a worktree inside it could change files outside the sandbox folder, so that is refused.
     */
    suspend fun inspect(dir: File): RepoInspection {
        if (!dir.isDirectory) return RepoInspection.Unavailable(SANDBOX_MISSING)
        val top = git.run(dir, listOf("rev-parse", "--show-toplevel"))
        if (top.unavailable) return RepoInspection.Unavailable(top.error ?: ProcessGitRunner.UNAVAILABLE)
        if (!top.ok) return RepoInspection.Unavailable(NOT_A_REPOSITORY)
        val root = runCatching { File(top.stdout.trim()).canonicalFile }.getOrNull()
        val folder = runCatching { dir.canonicalFile }.getOrNull()
        if (root == null || folder == null) return RepoInspection.Unavailable(NOT_A_REPOSITORY)
        if (root != folder) return RepoInspection.Unavailable(REPOSITORY_NOT_SANDBOX)
        return RepoInspection.Ready(root, currentBranch(root))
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
    ): WorktreeOutcome = lock.withLock {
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
        val repo = when (val inspection = inspect(sandboxDir)) {
            is RepoInspection.Unavailable -> return@withLock WorktreeOutcome.Unavailable(inspection.reason)
            is RepoInspection.Ready -> inspection
        }
        val base = baseBranch ?: repo.branch
        if (base == null) return@withLock WorktreeOutcome.Refused(NO_BRANCH)
        if (!WorktreeRules.validBranchName(base)) return@withLock WorktreeOutcome.Refused(UNSAFE_BRANCH)
        val target = WorktreeRules.pathFor(sandboxDir, chatId)
            ?: return@withLock WorktreeOutcome.Refused("The worktree folder would leave the sandbox.")
        if (target.exists()) return@withLock WorktreeOutcome.Refused("A folder already exists at $relative.")
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return@withLock WorktreeOutcome.Failed("Couldn't make the ${WorktreeRules.WORKTREES_FOLDER} folder.")
        }
        val added = git.run(repo.root, listOf("worktree", "add", "-b", branch, target.absolutePath, base))
        if (added.unavailable) return@withLock WorktreeOutcome.Unavailable(added.error ?: ProcessGitRunner.UNAVAILABLE)
        if (!added.ok) return@withLock WorktreeOutcome.Failed("Couldn't create the worktree: ${added.reason}")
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
        )
        dao.upsert(record)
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
        val root = sandboxFolder(record.sandboxId)
            ?: return@withLock WorktreeOutcome.Unavailable(SANDBOX_MISSING, record)
        val repo = when (val inspection = inspect(root)) {
            is RepoInspection.Unavailable -> return@withLock WorktreeOutcome.Unavailable(inspection.reason, record)
            is RepoInspection.Ready -> inspection
        }
        if (!WorktreeRules.validBranchName(record.branch) || !WorktreeRules.validBranchName(record.baseBranch)) {
            return@withLock WorktreeOutcome.Refused(UNSAFE_BRANCH, record)
        }
        val target = WorktreeRules.resolveInside(root, record.path)
            ?: return@withLock WorktreeOutcome.Refused("The worktree folder would leave the sandbox.", record)
        if (!target.isDirectory) {
            val updated = update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE)
            return@withLock WorktreeOutcome.Failed("The worktree folder is missing at ${record.path}.", updated)
        }
        val dirty = git.run(target, listOf("status", "--porcelain"))
        if (dirty.unavailable) return@withLock WorktreeOutcome.Unavailable(dirty.error ?: ProcessGitRunner.UNAVAILABLE, record)
        if (!dirty.ok) return@withLock WorktreeOutcome.Failed("Couldn't check the worktree: ${dirty.reason}", record)
        if (dirty.stdout.isNotBlank()) {
            return@withLock WorktreeOutcome.Refused("Commit or discard changes in the worktree before merging.", record)
        }
        val branchRevision = revision(repo.root, record.branch)
            ?: return@withLock WorktreeOutcome.Failed("The worktree branch ${record.branch} is missing.", record)
        val baseRevision = revision(repo.root, record.baseBranch)
            ?: return@withLock WorktreeOutcome.Failed("The base branch ${record.baseBranch} is missing.", record)
        if (currentBranch(repo.root) != record.baseBranch) {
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
        val root = sandboxFolder(record.sandboxId)
        if (root == null) {
            val updated = update(record, WorktreeState.REMOVED, record.mergeStatus)
            return@withLock WorktreeOutcome.Done(updated, "Removed the worktree. Branch ${record.branch} was kept.")
        }
        val target = WorktreeRules.resolveInside(root, record.path)
            ?: return@withLock WorktreeOutcome.Refused("The worktree folder would leave the sandbox.", record)
        if (!target.exists()) {
            val updated = update(record, WorktreeState.REMOVED, record.mergeStatus)
            return@withLock WorktreeOutcome.Done(updated, "The worktree folder was already gone. Branch ${record.branch} was kept.")
        }
        val repo = when (val inspection = inspect(root)) {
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
            if (target.exists()) {
                return@withLock WorktreeOutcome.Failed("Couldn't remove the worktree: ${removed.reason}", record)
            }
        }
        val updated = update(record, WorktreeState.REMOVED, record.mergeStatus)
        WorktreeOutcome.Done(updated, "Removed the worktree folder. Branch ${record.branch} was kept.")
    }

    private suspend fun refreshLocked(chatId: String): WorktreeOutcome {
        val record = dao.get(chatId) ?: return WorktreeOutcome.Refused("This chat has no worktree.")
        if (record.state != WorktreeState.ACTIVE) return WorktreeOutcome.Done(record)
        val root = sandboxFolder(record.sandboxId)
            ?: return WorktreeOutcome.Unavailable(
                SANDBOX_MISSING, update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE),
            )
        val repo = when (val inspection = inspect(root)) {
            is RepoInspection.Unavailable -> return WorktreeOutcome.Unavailable(
                inspection.reason, update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE),
            )
            is RepoInspection.Ready -> inspection
        }
        if (!WorktreeRules.validBranchName(record.branch) || !WorktreeRules.validBranchName(record.baseBranch)) {
            val updated = update(record, WorktreeState.ACTIVE, WorktreeMergeStatus.UNAVAILABLE)
            return WorktreeOutcome.Unavailable(UNSAFE_BRANCH, updated)
        }
        val branchRevision = revision(repo.root, record.branch)
        val baseRevision = revision(repo.root, record.baseBranch)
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

    private suspend fun currentBranch(root: File): String? {
        val symbolic = git.run(root, listOf("symbolic-ref", "--short", "HEAD"))
        if (symbolic.ok) symbolic.stdout.trim().takeIf { WorktreeRules.validBranchName(it) }?.let { return it }
        val show = git.run(root, listOf("branch", "--show-current"))
        if (show.ok) show.stdout.trim().takeIf { WorktreeRules.validBranchName(it) }?.let { return it }
        return null
    }

    /** The commit a branch points at, or null when it doesn't exist or Git couldn't read it. */
    private suspend fun revision(root: File, branch: String): String? {
        if (!WorktreeRules.validBranchName(branch)) return null
        val result = git.run(root, listOf("rev-parse", "--verify", "--quiet", "refs/heads/$branch"))
        if (!result.ok) return null
        return result.stdout.trim().takeIf { it.isNotEmpty() }
    }

    private suspend fun update(record: WorktreeEntity, state: WorktreeState, status: WorktreeMergeStatus): WorktreeEntity {
        val at = clock()
        dao.updateStatus(record.chatId, state, status, at)
        return record.copy(state = state, mergeStatus = status, updatedAt = at)
    }

    companion object {
        const val NOT_A_REPOSITORY = "This sandbox folder isn't a Git repository."
        const val REPOSITORY_NOT_SANDBOX = "Worktrees need the sandbox folder itself to be the Git repository."
        const val SANDBOX_MISSING = "This sandbox folder is missing."
        const val NO_BRANCH = "Check out a branch in the sandbox folder first: a worktree branches from the current branch."
        const val UNSAFE_BRANCH = "That branch name can't be used for a worktree."
        const val PROBE_UNAVAILABLE = "Couldn't check this worktree: its branch or base branch may be gone."
    }
}
