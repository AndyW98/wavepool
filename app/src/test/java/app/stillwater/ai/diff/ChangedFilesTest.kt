package app.stillwater.ai.diff

import app.stillwater.ai.worktree.GitResult
import app.stillwater.ai.worktree.GitRunner
import app.stillwater.ai.worktree.ProcessGitRunner
import app.stillwater.ai.worktree.WorktreeDao
import app.stillwater.ai.worktree.WorktreeEntity
import app.stillwater.ai.worktree.WorktreeMergeStatus
import app.stillwater.ai.worktree.WorktreeState
import app.stillwater.ai.worktree.Worktrees
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Pure JVM tests for [Diffs]: status loading, worktree scope, diff arguments, path safety and fallbacks. */
class ChangedFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var sandbox: File
    private lateinit var git: FakeGit
    private lateinit var diffs: Diffs

    @Before fun setUp() {
        sandbox = temp.newFolder("sandbox")
        git = FakeGit()
        diffs = Diffs(git = git, sandboxFolder = { id -> if (id == null || id == SANDBOX) sandbox else null })
    }

    @Test fun `loads status from the sandbox folder and hides internal worktree paths`() = runBlocking {
        val status = listOf(
            "# branch.oid abc123",
            "# branch.head main",
            "1 .M N... 100644 100644 100644 1111111 2222222 notes.md",
            "1 M. N... 100644 100644 100644 1111111 2222222 staged.md",
            "? .worktrees/chat/file.txt",
            "? untracked.txt",
        ).joinToString("\u0000")
        git.handler = repoHandler(statusV2 = status)

        val outcome = diffs.loadChanges("chat", SANDBOX)

        assertTrue(outcome is ChangesOutcome.Loaded)
        val loaded = outcome as ChangesOutcome.Loaded
        assertEquals(sandbox.canonicalFile, loaded.scope.folder)
        assertFalse(loaded.scope.isWorktree)
        assertNull(loaded.scope.worktree)
        assertEquals("main", loaded.scope.branch)
        assertEquals("main", loaded.status.branch)
        assertTrue(loaded.status.files.none { it.path.startsWith(".worktrees/") })
        assertEquals(setOf("notes.md", "staged.md", "untracked.txt"), loaded.status.files.map { it.path }.toSet())
        assertTrue(loaded.scope.branch == loaded.status.branch)
        assertTrue(git.calls.any { it.args == STATUS_V2_ARGS && it.dir.canonicalFile == sandbox.canonicalFile })
        assertTrue(git.calls.any { it.args == listOf("rev-parse", "--show-toplevel") })
    }

    @Test fun `missing sandbox folder, missing git and non-repositories return typed unavailable states`() = runBlocking {
        val missingFolder = Diffs(git = git, sandboxFolder = { null })
        val missing = missingFolder.loadChanges("chat", SANDBOX)
        assertTrue(missing is ChangesOutcome.Unavailable)
        assertEquals(Diffs.SANDBOX_MISSING, (missing as ChangesOutcome.Unavailable).reason)
        assertTrue(git.calls.isEmpty())

        git.handler = { _, _ -> GitResult(-1, error = ProcessGitRunner.UNAVAILABLE) }
        val noGit = diffs.loadChanges("chat", SANDBOX)
        assertTrue(noGit is ChangesOutcome.Unavailable)
        assertEquals(ProcessGitRunner.UNAVAILABLE, (noGit as ChangesOutcome.Unavailable).reason)

        git.calls.clear()
        git.handler = { _, args ->
            if (args == listOf("rev-parse", "--show-toplevel")) GitResult(128, stderr = "fatal: not a git repository\n")
            else GitResult(0)
        }
        val notRepo = diffs.loadChanges("chat", SANDBOX)
        assertTrue(notRepo is ChangesOutcome.Unavailable)
        assertEquals(Diffs.NOT_A_REPOSITORY, (notRepo as ChangesOutcome.Unavailable).reason)

        val parent = temp.newFolder("parent")
        git.calls.clear()
        git.handler = repoHandler(topLevel = { parent.absolutePath })
        val outside = diffs.loadChanges("chat", SANDBOX)
        assertTrue(outside is ChangesOutcome.Unavailable)
        assertEquals(Diffs.REPOSITORY_OUTSIDE, (outside as ChangesOutcome.Unavailable).reason)
        assertTrue("no status is read when the folder isn't the repository root", git.calls.none { it.args == STATUS_V2_ARGS })
    }

    @Test fun `missing git on the status command is also unavailable`() = runBlocking {
        git.handler = { _, args ->
            when (args) {
                listOf("rev-parse", "--show-toplevel") -> GitResult(0, sandbox.absolutePath + "\n")
                STATUS_V2_ARGS -> GitResult(-1, error = ProcessGitRunner.UNAVAILABLE)
                else -> GitResult(0)
            }
        }

        val outcome = diffs.loadChanges("chat", SANDBOX)

        assertTrue(outcome is ChangesOutcome.Unavailable)
        assertEquals(ProcessGitRunner.UNAVAILABLE, (outcome as ChangesOutcome.Unavailable).reason)
    }

    @Test fun `uses the chat's active worktree folder and falls back to the sandbox for other chats`() = runBlocking {
        val worktreeFolder = File(sandbox, ".worktrees/chat").apply { mkdirs() }
        val mergedFolder = File(sandbox, ".worktrees/merged").apply { mkdirs() }
        val dao = FakeWorktreeDao()
        val record = WorktreeEntity("chat", SANDBOX, "wavepool/chat", "main", ".worktrees/chat", 1, 1)
        dao.upsert(record)
        dao.upsert(WorktreeEntity("merged", SANDBOX, "wavepool/merged", "main", ".worktrees/merged", 2, 2,
            state = WorktreeState.MERGED, mergeStatus = WorktreeMergeStatus.MERGED))
        val worktrees = Worktrees(dao = dao, git = git, sandboxFolder = { sandbox })
        val manager = Diffs(git = git, worktrees = worktrees, sandboxFolder = { sandbox })
        git.handler = repoHandler(
            topLevel = { dir -> dir.absolutePath },
            statusV2 = listOf(
                "# branch.head wavepool/chat",
                "1 .M N... 100644 100644 100644 1111111 2222222 file.txt",
            ).joinToString("\u0000"),
        )

        val inWorktree = manager.loadChanges("chat", SANDBOX) as ChangesOutcome.Loaded
        assertEquals(worktreeFolder.canonicalFile, inWorktree.scope.folder)
        assertTrue(inWorktree.scope.isWorktree)
        assertEquals("wavepool/chat", inWorktree.scope.worktree?.branch)
        assertEquals("main", inWorktree.scope.worktree?.baseBranch)
        assertEquals("wavepool/chat", inWorktree.scope.branch)
        assertTrue(git.calls.any { it.args == STATUS_V2_ARGS && it.dir.canonicalFile == worktreeFolder.canonicalFile })

        val other = manager.loadChanges("other", SANDBOX) as ChangesOutcome.Loaded
        assertEquals(sandbox.canonicalFile, other.scope.folder)
        assertFalse(other.scope.isWorktree)
        assertNull(other.scope.worktree)

        val merged = manager.loadChanges("merged", SANDBOX) as ChangesOutcome.Loaded
        assertEquals("a merged worktree falls back to the sandbox folder", sandbox.canonicalFile, merged.scope.folder)
        assertFalse(merged.scope.isWorktree)

        val missingFolderRecord = WorktreeEntity("gone", SANDBOX, "wavepool/gone", "main", ".worktrees/gone", 3, 3)
        dao.upsert(missingFolderRecord)
        val gone = manager.loadChanges("gone", SANDBOX) as ChangesOutcome.Loaded
        assertEquals("a missing worktree folder falls back to the sandbox folder", sandbox.canonicalFile, gone.scope.folder)
        assertFalse(gone.scope.isWorktree)
        assertTrue(mergedFolder.isDirectory)
    }

    @Test fun `falls back to porcelain v1 status and resolves the branch separately`() = runBlocking {
        val v1 = listOf(" M notes.md", "?? new.txt").joinToString("\u0000")
        git.handler = repoHandler(statusV1 = v1, branch = "trunk")

        val loaded = diffs.loadChanges("chat", SANDBOX) as ChangesOutcome.Loaded

        assertEquals("trunk", loaded.status.branch)
        assertFalse(loaded.status.detached)
        assertEquals(setOf("notes.md", "new.txt"), loaded.status.files.map { it.path }.toSet())
        assertTrue(git.calls.any { it.args == STATUS_V2_ARGS })
        assertTrue(git.calls.any { it.args == STATUS_V1_ARGS })
        assertTrue(git.calls.any { it.args == listOf("symbolic-ref", "--short", "HEAD") })
    }

    @Test fun `porcelain v1 fallback reports a detached HEAD and a v1 failure as Failed`() = runBlocking {
        git.handler = repoHandler(statusV1 = "", branch = null)
        val detached = diffs.loadChanges("chat", SANDBOX) as ChangesOutcome.Loaded
        assertNull(detached.status.branch)
        assertTrue(detached.status.detached)

        git.calls.clear()
        git.handler = { _, args ->
            when (args) {
                listOf("rev-parse", "--show-toplevel") -> GitResult(0, sandbox.absolutePath + "\n")
                STATUS_V2_ARGS -> GitResult(129, stderr = "error: unknown option `porcelain=v2'\n")
                STATUS_V1_ARGS -> GitResult(128, stderr = "fatal: v1 also failed\n")
                else -> GitResult(0)
            }
        }
        val failed = diffs.loadChanges("chat", SANDBOX)
        assertTrue(failed is ChangesOutcome.Failed)
        assertTrue((failed as ChangesOutcome.Failed).reason.contains("v1 also failed"))
    }

    @Test fun `staged, unstaged and whitespace diffs use the right git arguments`() = runBlocking {
        val scope = DiffScope(folder = sandbox)
        git.handler = { _, _ -> GitResult(0, stdout = MODIFIED_DIFF) }

        val staged = ChangedFile(path = "src/Main.kt", status = ChangeStatus.RENAMED, oldPath = "src/Old.kt", staged = true)
        val stagedOutcome = diffs.loadDiff(scope, staged)
        assertTrue(stagedOutcome is FileDiffOutcome.Loaded)
        assertEquals(
            listOf(
                "diff", "--cached", "--no-ext-diff", "--no-color", "--unified=3", "--find-renames",
                "--", "src/Old.kt", "src/Main.kt",
            ),
            git.calls.last().args,
        )
        assertEquals(sandbox.canonicalFile, git.calls.last().dir.canonicalFile)

        val unstaged = ChangedFile(path = "notes.md", status = ChangeStatus.MODIFIED, unstaged = true)
        diffs.loadDiff(scope, unstaged)
        assertEquals(
            listOf("diff", "--no-ext-diff", "--no-color", "--unified=3", "--", "notes.md"),
            git.calls.last().args,
        )

        diffs.loadDiff(scope, unstaged, ignoreWhitespace = true)
        assertEquals(
            listOf("diff", "--no-ext-diff", "--no-color", "--unified=3", "--ignore-all-space", "--", "notes.md"),
            git.calls.last().args,
        )

        diffs.loadDiff(scope, staged, ignoreWhitespace = true)
        assertEquals(
            listOf(
                "diff", "--cached", "--no-ext-diff", "--no-color", "--unified=3", "--find-renames",
                "--ignore-all-space", "--", "src/Old.kt", "src/Main.kt",
            ),
            git.calls.last().args,
        )
    }

    @Test fun `untracked files diff against dev null and accept exit code 1`() = runBlocking {
        val scope = DiffScope(folder = sandbox)
        val addedDiff = listOf(
            "diff --git a/un tracked.txt b/un tracked.txt",
            "new file mode 100644",
            "--- /dev/null",
            "+++ b/un tracked.txt\t",
            "@@ -0,0 +1 @@",
            "+hello",
        ).joinToString("\n")
        git.handler = { _, _ -> GitResult(1, stdout = addedDiff) }
        val untracked = ChangedFile(path = "un tracked.txt", status = ChangeStatus.ADDED, unstaged = true, untracked = true)

        val outcome = diffs.loadDiff(scope, untracked)

        assertTrue(outcome is FileDiffOutcome.Loaded)
        assertEquals(
            listOf("diff", "--no-index", "--no-color", "--unified=3", "--", "/dev/null", "un tracked.txt"),
            git.calls.last().args,
        )
        val diff = (outcome as FileDiffOutcome.Loaded).diff
        assertEquals("un tracked.txt", diff.path)
        assertEquals(1, diff.additions)
        assertEquals("hello", diff.hunks.single().lines.single().text)

        git.handler = { _, _ -> GitResult(2, stderr = "fatal: bad paths\n") }
        val failed = diffs.loadDiff(scope, untracked)
        assertTrue(failed is FileDiffOutcome.Failed)
        assertTrue((failed as FileDiffOutcome.Failed).reason.contains("bad paths"))
    }

    @Test fun `renamed and copied entries validate the old path and ask git for copies`() = runBlocking {
        val scope = DiffScope(folder = sandbox)
        git.handler = { _, _ -> GitResult(0, stdout = MODIFIED_DIFF) }
        val copied = ChangedFile(path = "src/New.kt", oldPath = "src/Old.kt", status = ChangeStatus.COPIED, staged = true)
        val copiedOutcome = diffs.loadDiff(scope, copied)
        assertTrue(copiedOutcome is FileDiffOutcome.Loaded)
        assertEquals(
            listOf(
                "diff", "--cached", "--no-ext-diff", "--no-color", "--unified=3", "--find-copies",
                "--", "src/Old.kt", "src/New.kt",
            ),
            git.calls.last().args,
        )

        git.calls.clear()
        val unsafe = ChangedFile(path = "safe.txt", oldPath = "../escape", status = ChangeStatus.RENAMED, staged = true)
        val refused = diffs.loadDiff(scope, unsafe)
        assertTrue(refused is FileDiffOutcome.Failed)
        assertEquals(Diffs.BAD_PATH, (refused as FileDiffOutcome.Failed).reason)
        assertTrue("git must not run for an unsafe old path", git.calls.isEmpty())
    }

    @Test fun `conflict files use the plain combined working-tree diff`() = runBlocking {
        val scope = DiffScope(folder = sandbox)
        val combined = listOf(
            "diff --cc c.txt",
            "index 111,222..000",
            "--- a/c.txt",
            "+++ b/c.txt",
            "@@@ -1 -1 +1 @@@",
            "++<<<<<<< HEAD",
            "+ ours",
            "++=======",
            "+ theirs",
            "++>>>>>>> other",
        ).joinToString("\n")
        git.handler = { _, _ -> GitResult(0, stdout = combined) }
        val conflict = ChangedFile(path = "c.txt", status = ChangeStatus.CONFLICT, staged = true, unstaged = true)

        val outcome = diffs.loadDiff(scope, conflict)

        assertTrue(outcome is FileDiffOutcome.Loaded)
        assertEquals(
            listOf("diff", "--no-ext-diff", "--no-color", "--unified=3", "--", "c.txt"),
            git.calls.last().args,
        )
        val diff = (outcome as FileDiffOutcome.Loaded).diff
        assertTrue(diff.combined)
        assertEquals("c.txt", diff.path)
        assertTrue(diff.additions > 0)
    }

    @Test fun `unsafe paths are refused before git runs`() = runBlocking {
        val scope = DiffScope(folder = sandbox)
        val unsafe = listOf("../escape.txt", "/etc/passwd", "a/../../b", "foo//bar", "dir/", "", "bad\u0001name")
        for (path in unsafe) {
            val outcome = diffs.loadDiff(scope, ChangedFile(path = path, status = ChangeStatus.MODIFIED, unstaged = true))
            assertTrue("$path should be refused", outcome is FileDiffOutcome.Failed)
            assertEquals(Diffs.BAD_PATH, (outcome as FileDiffOutcome.Failed).reason)
        }
        assertTrue(git.calls.isEmpty())
    }

    @Test fun `a symlink escaping the sandbox is refused`() = runBlocking {
        val outside = temp.newFile("outside.txt").apply { writeText("secret\n") }
        val link = File(sandbox, "link.txt")
        val created = runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess
        assumeTrue("symbolic links aren't available in this filesystem", created)

        val outcome = diffs.loadDiff(
            DiffScope(folder = sandbox),
            ChangedFile(path = "link.txt", status = ChangeStatus.MODIFIED, unstaged = true),
        )

        assertTrue(outcome is FileDiffOutcome.Failed)
        assertEquals(Diffs.BAD_PATH, (outcome as FileDiffOutcome.Failed).reason)
        assertTrue(git.calls.isEmpty())
    }

    @Test fun `missing folder and missing git during loadDiff return typed unavailable states`() = runBlocking {
        val missing = diffs.loadDiff(
            DiffScope(folder = File(sandbox, "gone")),
            ChangedFile(path = "a.txt", status = ChangeStatus.MODIFIED, unstaged = true),
        )
        assertTrue(missing is FileDiffOutcome.Unavailable)
        assertEquals(Diffs.SANDBOX_MISSING, (missing as FileDiffOutcome.Unavailable).reason)
        assertTrue(git.calls.isEmpty())

        git.handler = { _, _ -> GitResult(-1, error = ProcessGitRunner.UNAVAILABLE) }
        val noGit = diffs.loadDiff(
            DiffScope(folder = sandbox),
            ChangedFile(path = "a.txt", status = ChangeStatus.MODIFIED, unstaged = true),
        )
        assertTrue(noGit is FileDiffOutcome.Unavailable)
        assertEquals(ProcessGitRunner.UNAVAILABLE, (noGit as FileDiffOutcome.Unavailable).reason)
    }

    @Test fun `an oversized diff is passed through as the large fallback`() = runBlocking {
        val limited = Diffs(git = git, sandboxFolder = { sandbox }, maxDiffChars = 10, maxDiffLines = 3)
        git.handler = { _, _ -> GitResult(0, stdout = MODIFIED_DIFF) }

        val outcome = limited.loadDiff(
            DiffScope(folder = sandbox),
            ChangedFile(path = "src/Main.kt", status = ChangeStatus.MODIFIED, unstaged = true),
        )

        assertTrue(outcome is FileDiffOutcome.Loaded)
        val diff = (outcome as FileDiffOutcome.Loaded).diff
        assertTrue(diff.tooLarge)
        assertTrue(diff.hunks.isEmpty())
        assertEquals("src/Main.kt", diff.path)
    }

    private fun repoHandler(
        topLevel: (File) -> String = { dir -> dir.absolutePath },
        statusV2: String = "",
        statusV1: String? = null,
        branch: String? = "main",
        custom: (File, List<String>) -> GitResult? = { _, _ -> null },
    ): (File, List<String>) -> GitResult = { dir, args ->
        custom(dir, args) ?: when {
            args == listOf("rev-parse", "--show-toplevel") -> GitResult(0, topLevel(dir) + "\n")
            args == STATUS_V2_ARGS ->
                if (statusV1 != null) GitResult(129, stderr = "error: unknown option `porcelain=v2'\n")
                else GitResult(0, statusV2)
            args == STATUS_V1_ARGS -> GitResult(0, statusV1.orEmpty())
            args == listOf("symbolic-ref", "--short", "HEAD") ->
                if (branch != null) GitResult(0, "$branch\n")
                else GitResult(128, stderr = "fatal: ref HEAD is not a symbolic ref\n")
            args == listOf("branch", "--show-current") -> GitResult(0, "${branch.orEmpty()}\n")
            args.firstOrNull() == "diff" -> GitResult(0, "")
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
        private val items = MutableStateFlow<List<WorktreeEntity>>(emptyList())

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
        val MODIFIED_DIFF = listOf(
            "diff --git a/src/Main.kt b/src/Main.kt",
            "--- a/src/Main.kt",
            "+++ b/src/Main.kt",
            "@@ -1 +1 @@",
            "-old",
            "+new",
        ).joinToString("\n")
    }
}
