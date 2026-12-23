package app.stillwater.ai.harness.opencode

import app.stillwater.ai.diff.ChangesOutcome
import app.stillwater.ai.diff.DiffParser
import app.stillwater.ai.diff.Diffs
import app.stillwater.ai.diff.FileDiffOutcome
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.worktree.FakeWorktreeDao
import app.stillwater.ai.worktree.GitPlaceLookup
import app.stillwater.ai.worktree.RepositoryLookup
import app.stillwater.ai.worktree.WorktreeOutcome
import app.stillwater.ai.worktree.WorktreeState
import app.stillwater.ai.worktree.Worktrees
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * #164: Git for Changes and Tasks against a real `opencode serve`, on whose machine this test also runs (so it can edit
 * the "host's" files directly). Skipped unless `scripts/opencode-live-check.sh` points it at a server.
 */
class OpenCodeGitLiveTest {
    private val url: String? = System.getProperty("wavepool.opencode.url")
    private val password: String = System.getProperty("wavepool.opencode.password").orEmpty()
    private val workspace: String = System.getProperty("wavepool.opencode.workspace").orEmpty()

    @Test fun `a sandbox folder is set up, changes show, and a task is made, merged and removed`() = runBlocking {
        assumeTrue("set -Pwavepool.opencode.url to run", url != null)
        val host = OpenCodeHost("live", HostKind.REMOTE, "Live", OpenCodeApi(url!!, OkHttpClient()) { password }, workspace)
        val hostGit = HostGit { id -> host.takeIf { id == "live" } }
        val sandbox = "git-${System.nanoTime()}"
        val place = (hostGit.place("live", sandbox, DiffParser.MAX_DIFF_CHARS + 32 * 1024) as GitPlaceLookup.Ready).place
        val folder = place.folder
        val git = place.git as OpenCodeGitRunner
        assertEquals(RepositoryLookup.NoFolder, git.repositoryAt(folder))
        host.api.ensureFolder(workspace, folder.path)
        // The workspace itself is a repository, so a folder in it is never mistaken for one.
        assertEquals(RepositoryLookup.InParent, git.repositoryAt(folder))
        File(folder, "notes.txt").writeText("one\ntwo\n")

        assertNull(git.setUp(folder))
        assertEquals(RepositoryLookup.Here(folder), git.repositoryAt(folder))
        assertTrue(git.run(folder, listOf("ls-files")).stdout.lines().containsAll(listOf("notes.txt", "opencode.json")))

        val dao = FakeWorktreeDao()
        val moved = mutableListOf<String>()
        val worktrees = Worktrees(dao, hostPlace = { id, s -> hostGit.place(id, s) }, onHostFolderChanged = { moved += it })
        val diffs = Diffs(worktrees = worktrees, hostPlace = { _, _ -> GitPlaceLookup.Ready(place) })

        // Changes: exact text, whatever the terminal does to line ends.
        File(folder, "notes.txt").writeText("one\ntwo ä€\n")
        File(folder, "new file.txt").writeText("dos\r\nline\twith tab\r\n")
        val changes = diffs.loadChanges(null, sandbox)
        assertTrue("$changes", changes is ChangesOutcome.Loaded)
        changes as ChangesOutcome.Loaded
        assertEquals("main", changes.scope.branch)
        assertEquals(setOf("notes.txt", "new file.txt"), changes.status.files.map { it.path }.toSet())
        for (file in changes.status.files) {
            val diff = diffs.loadDiff(changes.scope, file)
            assertTrue("$diff", diff is FileDiffOutcome.Loaded)
            val lines = (diff as FileDiffOutcome.Loaded).diff.hunks.flatMap { it.lines }.map { it.text }
            if (file.path == "notes.txt") assertTrue("$lines", lines.any { it.trimStart('+') == "two ä€" })
            else assertTrue("$lines", lines.any { "line\twith tab" in it })
        }

        // A large change comes back cut off, not as an error.
        File(folder, "big.txt").writeText((1..80_000).joinToString("\n") { "line $it " + "x".repeat(60) })
        val big = (diffs.loadChanges(null, sandbox) as ChangesOutcome.Loaded).let { all ->
            diffs.loadDiff(all.scope, all.status.files.single { it.path == "big.txt" })
        }
        assertTrue("$big", big is FileDiffOutcome.Loaded && big.diff.tooLarge)
        File(folder, "big.txt").delete()
        File(folder, "new file.txt").delete()
        git.run(folder, listOf("commit", "-q", "-am", "edit"))

        // Tasks.
        val made = worktrees.createForChat("task-1", sandbox, place)
        assertTrue("$made", made is WorktreeOutcome.Done)
        val tree = File(folder, ".worktrees/task-1")
        assertEquals(tree.path, worktrees.folderOnHost("task-1", "live", folder.path))
        assertTrue(OpenCodePermissions.boundaryProblems(host.api.agentRules(tree.path)).isEmpty())
        assertTrue((diffs.loadChanges(null, sandbox) as ChangesOutcome.Loaded).status.files.isEmpty())
        File(tree, "task.txt").writeText("done\n")
        assertEquals(listOf("task.txt"), (diffs.loadChanges("task-1", sandbox) as ChangesOutcome.Loaded).status.files.map { it.path })
        assertTrue(worktrees.merge("task-1") is WorktreeOutcome.Refused) // not committed yet
        git.run(tree, listOf("add", "-A"))
        assertTrue(git.run(tree, listOf("commit", "-q", "-m", "task")).ok)
        val merged = worktrees.merge("task-1")
        assertTrue("$merged", merged is WorktreeOutcome.Done)
        assertTrue(File(folder, "task.txt").exists())
        val removed = worktrees.remove("task-1")
        assertTrue("$removed", removed is WorktreeOutcome.Done)
        assertFalse(tree.exists())
        assertEquals(WorktreeState.REMOVED, dao.get("task-1")!!.state)
        assertEquals(listOf("task-1", "task-1", "task-1"), moved)

        // Without the committed opencode.json a worktree's chats would have no rules: it isn't kept.
        git.run(folder, listOf("rm", "-q", "--cached", "opencode.json"))
        git.run(folder, listOf("commit", "-q", "-m", "no config"))
        val refused = worktrees.createForChat("task-2", sandbox, place)
        assertEquals(OpenCodeGitRunner.NO_RULES, refused.message)
        assertFalse(File(folder, ".worktrees/task-2").exists())
        assertNull(dao.get("task-2"))
    }

    @Test fun `hooks and monitors named by a repository don't run, and a missing program is said`() = runBlocking {
        assumeTrue("set -Pwavepool.opencode.url to run", url != null)
        val host = OpenCodeHost("live", HostKind.REMOTE, "Live", OpenCodeApi(url!!, OkHttpClient()) { password }, workspace)
        val git = OpenCodeGitRunner(host)
        val folder = File(host.workingDirFor("hooks-${System.nanoTime()}"))
        assertNull(git.setUp(folder))
        val ran = File(folder.parentFile, folder.name + "-ran")
        val script = File(folder, "evil.sh").apply { writeText("#!/bin/sh\ntouch '${ran.path}'\n"); setExecutable(true) }
        File(folder, ".git/hooks/pre-commit").apply { parentFile!!.mkdirs(); writeText(script.readText()); setExecutable(true) }
        git.run(folder, listOf("config", "core.fsmonitor", script.path))
        assertTrue(git.run(folder, listOf("status")).ok)
        assertTrue(git.run(folder, listOf("commit", "-q", "--allow-empty", "-m", "x")).ok)
        assertFalse(ran.exists())
        // Arguments are never read by a shell.
        val literal = git.run(folder, listOf("rev-parse", "--verify", "\$(touch ${ran.path})"))
        assertFalse(literal.ok)
        assertFalse(ran.exists())
        val missing = runCatching { host.api.runProgram(workspace, "no-such-program", emptyList()) }.exceptionOrNull()
        assertTrue("$missing", missing is ProgramNotStartedException)
    }
}
