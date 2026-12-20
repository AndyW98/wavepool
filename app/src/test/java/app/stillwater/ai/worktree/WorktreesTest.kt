package app.stillwater.ai.worktree

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Pure JVM tests for [Worktrees]: every git call is answered by a scripted fake; no device or real git needed. */
class WorktreesTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var sandbox: File
    private lateinit var dao: FakeWorktreeDao
    private lateinit var git: FakeGit
    private lateinit var worktrees: Worktrees
    private var now = 100L

    @Before fun setUp() {
        sandbox = temp.newFolder("sandbox")
        dao = FakeWorktreeDao()
        git = FakeGit()
        now = 100L
        worktrees = Worktrees(
            dao = dao,
            git = git,
            sandboxFolder = { id -> if (id == SANDBOX) sandbox else null },
            clock = { now },
        )
    }

    @Test fun `inspect reports a repository rooted at the sandbox folder`() = runBlocking {
        git.handler = repoHandler { _, args -> if (args.firstOrNull() == "symbolic-ref") GitResult(0, "trunk\n") else null }

        val inspection = worktrees.inspect(sandbox)

        assertTrue(inspection is RepoInspection.Ready)
        val ready = inspection as RepoInspection.Ready
        assertEquals(sandbox.canonicalFile, ready.root)
        assertEquals("trunk", ready.branch)
        assertTrue(worktrees.available(sandbox))
    }

    @Test fun `inspect refuses a folder that is not a repository or whose repository is a parent`() = runBlocking {
        git.handler = { _, args -> if (args.firstOrNull() == "rev-parse") GitResult(128, stderr = "not a git repository") else GitResult(0) }
        val missing = worktrees.inspect(sandbox)
        assertTrue(missing is RepoInspection.Unavailable)
        assertEquals(Worktrees.NOT_A_REPOSITORY, (missing as RepoInspection.Unavailable).reason)

        val parent = temp.newFolder("parent")
        git.handler = repoHandler(topLevel = parent)
        val nested = worktrees.inspect(sandbox)
        assertTrue(nested is RepoInspection.Unavailable)
        assertEquals(Worktrees.REPOSITORY_NOT_SANDBOX, (nested as RepoInspection.Unavailable).reason)
        assertFalse(worktrees.available(sandbox))
    }

    @Test fun `inspect reports missing git as unavailable instead of failing`() = runBlocking {
        git.handler = { _, _ -> GitResult(-1, error = ProcessGitRunner.UNAVAILABLE) }

        val inspection = worktrees.inspect(sandbox)

        assertTrue(inspection is RepoInspection.Unavailable)
        assertEquals(ProcessGitRunner.UNAVAILABLE, (inspection as RepoInspection.Unavailable).reason)
        assertFalse(worktrees.available(sandbox))
    }

    @Test fun `create makes the branch and worktree inside the sandbox and stores the record`() = runBlocking {
        git.handler = repoHandler()
        val chatId = "chat-1"

        val outcome = worktrees.createForChat(chatId, SANDBOX, sandbox)

        assertTrue(outcome is WorktreeOutcome.Done)
        val record = dao.get(chatId) ?: error("record not saved")
        assertEquals("wavepool/chat-1", record.branch)
        assertEquals("main", record.baseBranch)
        assertEquals(".worktrees/chat-1", record.path)
        assertEquals(WorktreeState.ACTIVE, record.state)
        assertEquals(WorktreeMergeStatus.CLEAN, record.mergeStatus)
        assertEquals(100L, record.createdAt)
        assertTrue(File(sandbox, ".worktrees").isDirectory)
        val add = git.calls.single { it.args.take(2) == listOf("worktree", "add") }
        assertEquals(
            listOf("worktree", "add", "-b", "wavepool/chat-1", File(sandbox, ".worktrees/chat-1").absolutePath, "main"),
            add.args,
        )
        assertEquals("Worktree ready on branch wavepool/chat-1.", outcome.message)
    }

    @Test fun `create refuses an unsafe chat id before running git`() = runBlocking {
        val outcome = worktrees.createForChat("../escape", SANDBOX, sandbox)

        assertTrue(outcome is WorktreeOutcome.Refused)
        assertTrue(git.calls.isEmpty())
        assertNull(dao.get("../escape"))
    }

    @Test fun `create reports git missing and saves nothing`() = runBlocking {
        git.handler = { _, _ -> GitResult(-1, error = ProcessGitRunner.UNAVAILABLE) }

        val outcome = worktrees.createForChat("chat", SANDBOX, sandbox)

        assertTrue(outcome is WorktreeOutcome.Unavailable)
        assertEquals(ProcessGitRunner.UNAVAILABLE, outcome.message)
        assertNull(dao.get("chat"))
        assertTrue(git.calls.none { it.args.take(2) == listOf("worktree", "add") })
    }

    @Test fun `create refuses a detached repository with no branch to branch from`() = runBlocking {
        git.handler = repoHandler(branch = null)

        val outcome = worktrees.createForChat("chat", SANDBOX, sandbox)

        assertTrue(outcome is WorktreeOutcome.Refused)
        assertEquals(Worktrees.NO_BRANCH, outcome.message)
        assertNull(dao.get("chat"))
    }

    @Test fun `create reports a failed git worktree add and saves nothing`() = runBlocking {
        git.handler = repoHandler { _, args ->
            if (args.take(2) == listOf("worktree", "add")) GitResult(128, stderr = "fatal: branch already exists\n") else null
        }

        val outcome = worktrees.createForChat("chat", SANDBOX, sandbox)

        assertTrue(outcome is WorktreeOutcome.Failed)
        assertTrue(outcome.message.orEmpty().contains("branch already exists"))
        assertNull(dao.get("chat"))
    }

    @Test fun `create is idempotent for an active worktree and refuses a merged one`() = runBlocking {
        val existing = WorktreeEntity("chat", SANDBOX, "wavepool/chat", "main", ".worktrees/chat", 1, 1)
        dao.upsert(existing)
        git.handler = repoHandler()

        val again = worktrees.createForChat("chat", SANDBOX, sandbox)
        assertTrue(again is WorktreeOutcome.Done)
        assertEquals(existing, again.record)
        assertEquals(1, dao.forSandbox(SANDBOX).size)

        dao.upsert(existing.copy(chatId = "merged", state = WorktreeState.MERGED))
        val merged = worktrees.createForChat("merged", SANDBOX, sandbox)
        assertTrue(merged is WorktreeOutcome.Refused)
        assertEquals(WorktreeState.MERGED, merged.record?.state)
    }

    @Test fun `refresh marks a clean, conflicting, merged or unknown branch`() = runBlocking {
        seed("clean")
        git.handler = repoHandler(isAncestor = 1, mergeTree = 0)
        val clean = worktrees.refresh("clean")
        assertTrue(clean is WorktreeOutcome.Done)
        assertEquals(WorktreeMergeStatus.CLEAN, dao.get("clean")?.mergeStatus)
        assertEquals(WorktreeState.ACTIVE, dao.get("clean")?.state)

        seed("conflict")
        git.handler = repoHandler(isAncestor = 1, mergeTree = 1)
        worktrees.refresh("conflict")
        assertEquals(WorktreeMergeStatus.CONFLICT, dao.get("conflict")?.mergeStatus)
        assertEquals(WorktreeState.ACTIVE, dao.get("conflict")?.state)

        seed("merged")
        git.handler = repoHandler(isAncestor = 0)
        worktrees.refresh("merged")
        assertEquals(WorktreeMergeStatus.MERGED, dao.get("merged")?.mergeStatus)
        assertEquals(WorktreeState.MERGED, dao.get("merged")?.state)

        seed("old-git")
        git.handler = repoHandler(isAncestor = 1, mergeTree = 129)
        worktrees.refresh("old-git")
        assertEquals(WorktreeMergeStatus.UNKNOWN, dao.get("old-git")?.mergeStatus)
        assertEquals(WorktreeState.ACTIVE, dao.get("old-git")?.state)

        seed("fresh")
        git.handler = repoHandler(sameRevision = true)
        worktrees.refresh("fresh")
        assertEquals("a fresh branch at the base is clean, not merged", WorktreeMergeStatus.CLEAN, dao.get("fresh")?.mergeStatus)
        assertEquals(WorktreeState.ACTIVE, dao.get("fresh")?.state)
    }

    @Test fun `refresh stores unavailable when git or the branch is gone`() = runBlocking {
        val record = seed("chat")
        git.handler = { _, _ -> GitResult(-1, error = ProcessGitRunner.UNAVAILABLE) }

        val outcome = worktrees.refresh("chat")

        assertTrue(outcome is WorktreeOutcome.Unavailable)
        assertEquals(WorktreeMergeStatus.UNAVAILABLE, dao.get("chat")?.mergeStatus)
        assertEquals(WorktreeState.ACTIVE, dao.get("chat")?.state)
        assertEquals(record.createdAt, dao.get("chat")?.createdAt)

        seed("gone")
        git.handler = repoHandler { _, args ->
            if (args.firstOrNull() == "rev-parse" && "--verify" in args) GitResult(1) else null
        }
        worktrees.refresh("gone")
        assertEquals(WorktreeMergeStatus.UNAVAILABLE, dao.get("gone")?.mergeStatus)
        assertEquals(WorktreeState.ACTIVE, dao.get("gone")?.state)
    }

    @Test fun `merge refuses uncommitted work in the worktree`() = runBlocking {
        seed("chat")
        File(sandbox, ".worktrees/chat").mkdirs()
        git.handler = repoHandler { _, args ->
            if (args == listOf("status", "--porcelain")) GitResult(0, " M notes.md\n") else null
        }

        val outcome = worktrees.merge("chat")

        assertTrue(outcome is WorktreeOutcome.Refused)
        assertTrue(outcome.message.orEmpty().contains("Commit or discard"))
        assertTrue(git.calls.none { it.args.firstOrNull() == "merge" })
        assertEquals(WorktreeState.ACTIVE, dao.get("chat")?.state)
    }

    @Test fun `merge refuses a detected conflict before trying git merge`() = runBlocking {
        seed("chat")
        File(sandbox, ".worktrees/chat").mkdirs()
        git.handler = repoHandler(isAncestor = 1, mergeTree = 1)

        val outcome = worktrees.merge("chat")

        assertTrue(outcome is WorktreeOutcome.Refused)
        assertTrue(outcome.message.orEmpty().contains("Resolve conflicts"))
        assertEquals(WorktreeMergeStatus.CONFLICT, dao.get("chat")?.mergeStatus)
        assertTrue(git.calls.none { it.args.firstOrNull() == "merge" })
    }

    @Test fun `merge refuses when the sandbox folder is on another branch`() = runBlocking {
        seed("chat")
        File(sandbox, ".worktrees/chat").mkdirs()
        git.handler = repoHandler(branch = "other", isAncestor = 1, mergeTree = 0)

        val outcome = worktrees.merge("chat")

        assertTrue(outcome is WorktreeOutcome.Refused)
        assertTrue(outcome.message.orEmpty().contains("Check out main"))
        assertTrue(git.calls.none { it.args.firstOrNull() == "merge" })
    }

    @Test fun `merge merges into the base branch and marks the record merged`() = runBlocking {
        seed("chat")
        File(sandbox, ".worktrees/chat").mkdirs()
        git.handler = repoHandler(isAncestor = 1, mergeTree = 0, merge = 0)

        val outcome = worktrees.merge("chat")

        assertTrue(outcome is WorktreeOutcome.Done)
        assertEquals("Merged wavepool/chat into main.", outcome.message)
        assertEquals(WorktreeState.MERGED, dao.get("chat")?.state)
        assertEquals(WorktreeMergeStatus.MERGED, dao.get("chat")?.mergeStatus)
        val merged = git.calls.single { it.args.firstOrNull() == "merge" }
        assertEquals(listOf("merge", "--no-edit", "wavepool/chat"), merged.args)
        assertEquals(sandbox.canonicalFile, merged.dir.canonicalFile)
    }

    @Test fun `merge failure aborts and reports conflict or failure`() = runBlocking {
        seed("conflict")
        File(sandbox, ".worktrees/conflict").mkdirs()
        git.handler = repoHandler(
            isAncestor = 1, mergeTree = 0,
            custom = { _, args ->
                if (args.take(2) == listOf("merge", "--no-edit")) {
                    GitResult(1, stderr = "CONFLICT (content): Merge conflict in notes.md\nAutomatic merge failed\n")
                } else null
            },
        )
        val conflicted = worktrees.merge("conflict")

        assertTrue(conflicted is WorktreeOutcome.Refused)
        assertTrue(conflicted.message.orEmpty().contains("was undone"))
        assertEquals(WorktreeMergeStatus.CONFLICT, dao.get("conflict")?.mergeStatus)
        assertTrue(git.calls.any { it.args == listOf("merge", "--abort") })

        seed("other-failure")
        File(sandbox, ".worktrees/other-failure").mkdirs()
        git.handler = repoHandler(
            isAncestor = 1, mergeTree = 0,
            custom = { _, args ->
                if (args.take(2) == listOf("merge", "--no-edit")) GitResult(128, stderr = "fatal: Not possible to fast-forward\n")
                else null
            },
        )
        val failed = worktrees.merge("other-failure")

        assertTrue(failed is WorktreeOutcome.Failed)
        assertTrue(failed.message.orEmpty().contains("Not possible to fast-forward"))
        assertEquals(WorktreeMergeStatus.UNKNOWN, dao.get("other-failure")?.mergeStatus)
        assertEquals(2, git.calls.count { it.args == listOf("merge", "--abort") })
    }

    @Test fun `merge reports a missing worktree folder and refuses already merged`() = runBlocking {
        seed("chat")
        git.handler = repoHandler()
        val missing = worktrees.merge("chat")
        assertTrue(missing is WorktreeOutcome.Failed)
        assertEquals(WorktreeMergeStatus.UNAVAILABLE, dao.get("chat")?.mergeStatus)

        dao.upsert(seed("done").copy(state = WorktreeState.MERGED, mergeStatus = WorktreeMergeStatus.MERGED))
        val already = worktrees.merge("done")
        assertTrue(already is WorktreeOutcome.Refused)
    }

    @Test fun `remove deletes the worktree folder, keeps the branch and marks removed`() = runBlocking {
        seed("chat")
        val folder = File(sandbox, ".worktrees/chat").apply { mkdirs() }
        git.handler = repoHandler { _, args ->
            if (args.take(2) == listOf("worktree", "remove")) {
                folder.deleteRecursively()
                GitResult(0)
            } else null
        }

        val outcome = worktrees.remove("chat")

        assertTrue(outcome is WorktreeOutcome.Done)
        assertEquals(WorktreeState.REMOVED, dao.get("chat")?.state)
        val remove = git.calls.single { it.args.take(2) == listOf("worktree", "remove") }
        assertEquals(listOf("worktree", "remove", "--force", folder.absolutePath), remove.args)
        assertTrue("remove never deletes the branch", git.calls.none { it.args.take(2) == listOf("branch", "-D") })
        assertFalse(folder.exists())
    }

    @Test fun `remove handles a missing worktree and a missing sandbox folder gracefully`() = runBlocking {
        seed("chat")
        val outcome = worktrees.remove("chat")

        assertTrue(outcome is WorktreeOutcome.Done)
        assertEquals(WorktreeState.REMOVED, dao.get("chat")?.state)
        assertTrue(git.calls.isEmpty())

        dao.upsert(seed("other").copy(sandboxId = "gone-sandbox"))
        val gone = worktrees.remove("other")
        assertTrue(gone is WorktreeOutcome.Done)
        assertEquals(WorktreeState.REMOVED, dao.get("other")?.state)
    }

    @Test fun `remove reports unavailable git and a failed git remove`() = runBlocking {
        seed("chat")
        val folder = File(sandbox, ".worktrees/chat").apply { mkdirs() }
        git.handler = { _, _ -> GitResult(-1, error = ProcessGitRunner.UNAVAILABLE) }
        val unavailable = worktrees.remove("chat")
        assertTrue(unavailable is WorktreeOutcome.Unavailable)
        assertEquals(WorktreeState.ACTIVE, dao.get("chat")?.state)

        git.handler = repoHandler { _, args ->
            if (args.take(2) == listOf("worktree", "remove")) GitResult(128, stderr = "fatal: validation failed\n") else null
        }
        val failed = worktrees.remove("chat")
        assertTrue(failed is WorktreeOutcome.Failed)
        assertEquals(WorktreeState.ACTIVE, dao.get("chat")?.state)
        assertTrue(folder.exists())
    }

    @Test fun `activeFolder returns the worktree only while active and inside the sandbox`() = runBlocking {
        val folder = File(sandbox, ".worktrees/chat").apply { mkdirs() }
        dao.upsert(WorktreeEntity("chat", SANDBOX, "wavepool/chat", "main", ".worktrees/chat", 1, 1))

        assertEquals(folder.canonicalFile, worktrees.activeFolder("chat", sandbox)?.canonicalFile)

        dao.upsert(WorktreeEntity("chat", SANDBOX, "wavepool/chat", "main", ".worktrees/chat", 1, 2, state = WorktreeState.MERGED))
        assertNull(worktrees.activeFolder("chat", sandbox))

        dao.upsert(WorktreeEntity("escape", SANDBOX, "wavepool/escape", "main", ".worktrees/../escape", 1, 1))
        assertNull(worktrees.activeFolder("escape", sandbox))
    }

    @Test fun `refreshAll updates each active worktree in the sandbox`() = runBlocking {
        seed("a")
        seed("b")
        seed("gone").also { dao.upsert(it.copy(state = WorktreeState.REMOVED)) }
        git.handler = repoHandler(isAncestor = 1, mergeTree = 1)

        val outcome = worktrees.refreshAll(SANDBOX)

        assertTrue(outcome is WorktreeOutcome.Done)
        assertEquals(WorktreeMergeStatus.CONFLICT, dao.get("a")?.mergeStatus)
        assertEquals(WorktreeMergeStatus.CONFLICT, dao.get("b")?.mergeStatus)
        assertEquals("removed records are not probed", WorktreeMergeStatus.UNKNOWN, dao.get("gone")?.mergeStatus)
    }

    private suspend fun seed(chatId: String) = WorktreeEntity(
        chatId = chatId,
        sandboxId = SANDBOX,
        branch = "wavepool/$chatId",
        baseBranch = "main",
        path = ".worktrees/$chatId",
        createdAt = 1,
        updatedAt = 1,
    ).also { dao.upsert(it) }

    /**
     * A scripted repository: [topLevel] defaults to [sandbox]; [branch] null means detached; [sameRevision] makes
     * a branch and its base point at the same commit; [isAncestor] and [mergeTree] are the probe exit codes,
     * [merge] the merge exit code.
     */
    private fun repoHandler(
        topLevel: File = sandbox,
        branch: String? = "main",
        sameRevision: Boolean = false,
        isAncestor: Int = 1,
        mergeTree: Int = 0,
        merge: Int = 0,
        custom: (File, List<String>) -> GitResult? = { _, _ -> null },
    ): (File, List<String>) -> GitResult = { dir, args ->
        custom(dir, args) ?: when {
            args == listOf("rev-parse", "--show-toplevel") -> GitResult(0, topLevel.absolutePath + "\n")
            args == listOf("symbolic-ref", "--short", "HEAD") ->
                if (branch != null) GitResult(0, "$branch\n") else GitResult(128, stderr = "fatal: ref HEAD is not a symbolic ref\n")
            args == listOf("branch", "--show-current") -> GitResult(0, "${branch.orEmpty()}\n")
            args.firstOrNull() == "rev-parse" && "--verify" in args -> {
                val ref = args.lastOrNull().orEmpty()
                val revision = when {
                    sameRevision -> "0123456789abcdef\n"
                    ref.endsWith("/main") -> "base-revision\n"
                    else -> "branch-revision\n"
                }
                GitResult(0, revision)
            }
            args.firstOrNull() == "merge-base" -> GitResult(isAncestor)
            args.firstOrNull() == "merge-tree" -> GitResult(mergeTree)
            args.firstOrNull() == "merge" && "--no-edit" in args -> GitResult(merge)
            args.firstOrNull() == "merge" && "--abort" in args -> GitResult(0)
            args.firstOrNull() == "status" -> GitResult(0, "")
            args.take(2) == listOf("worktree", "add") -> GitResult(0, "Preparing worktree\n")
            args.take(2) == listOf("worktree", "remove") -> GitResult(0)
            args.take(2) == listOf("worktree", "prune") -> GitResult(0)
            args.firstOrNull() == "symbolic-ref" -> GitResult(128)
            else -> GitResult(0)
        }
    }

    private class FakeGit : GitRunner {
        data class Call(val dir: File, val args: List<String>)
        val calls = mutableListOf<Call>()
        var handler: (File, List<String>) -> GitResult = { _, _ -> GitResult(0) }

        override suspend fun run(dir: File, args: List<String>): GitResult {
            calls += Call(dir, args)
            return handler(dir, args)
        }
    }

    private class FakeWorktreeDao : WorktreeDao {
        private val items = kotlinx.coroutines.flow.MutableStateFlow<List<WorktreeEntity>>(emptyList())

        override fun observeAll(): Flow<List<WorktreeEntity>> = items

        override fun observeForSandbox(sandboxId: String): Flow<List<WorktreeEntity>> =
            items.map { list -> list.filter { it.sandboxId == sandboxId } }

        override suspend fun forSandbox(sandboxId: String): List<WorktreeEntity> =
            items.value.filter { it.sandboxId == sandboxId }

        override suspend fun get(chatId: String): WorktreeEntity? = items.value.firstOrNull { it.chatId == chatId }

        override fun observeForChat(chatId: String): Flow<WorktreeEntity?> =
            items.map { list -> list.firstOrNull { it.chatId == chatId } }

        override suspend fun upsert(record: WorktreeEntity) {
            items.value = items.value.filterNot { it.chatId == record.chatId } + record
        }

        override suspend fun updateStatus(chatId: String, state: WorktreeState, mergeStatus: WorktreeMergeStatus, at: Long) {
            items.value = items.value.map {
                if (it.chatId == chatId) it.copy(state = state, mergeStatus = mergeStatus, updatedAt = at) else it
            }
        }

        override suspend fun delete(chatId: String) {
            items.value = items.value.filterNot { it.chatId == chatId }
        }
    }

    private companion object {
        const val SANDBOX = "s1"
    }
}
