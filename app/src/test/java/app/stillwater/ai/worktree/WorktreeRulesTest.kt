package app.stillwater.ai.worktree

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Pure JVM tests for the worktree name and path rules. */
class WorktreeRulesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `chat ids become safe branch and path segments`() {
        val id = "9d6f6a8e-1c4a-4d6f-b3b2-0e1f2a3b4c5d"
        assertEquals(id, WorktreeRules.safeChatId(id))
        assertEquals("wavepool/$id", WorktreeRules.branchFor(id))
        assertEquals(".worktrees/$id", WorktreeRules.relativePathFor(id))
        assertTrue(WorktreeRules.validChatId("chat-1"))
        assertTrue(WorktreeRules.validChatId("chat_1"))
    }

    @Test fun `unsafe chat ids are refused`() {
        for (bad in listOf("", "-leading", "../escape", "a/b", "a b", "a\nb", "a.b", "a".repeat(65), ".")) {
            assertNull("safeChatId(${bad.take(8)})", WorktreeRules.safeChatId(bad))
            assertNull(WorktreeRules.branchFor(bad))
            assertNull(WorktreeRules.relativePathFor(bad))
            assertFalse(WorktreeRules.validChatId(bad))
        }
    }

    @Test fun `branch names reject options, traversal and control characters`() {
        for (good in listOf("main", "trunk", "feature/x", "release-1.2", "wavepool/chat-1", "wavepool/a_b", "fix/auth_flow")) {
            assertTrue(good, WorktreeRules.validBranchName(good))
        }
        for (id in listOf("chat-1", "a_b", "9d6f6a8e-1c4a-4d6f-b3b2-0e1f2a3b4c5d")) {
            assertTrue("generated branch for $id", WorktreeRules.validBranchName(WorktreeRules.branchFor(id).orEmpty()))
        }
        for (bad in listOf(
            "", "-main", "--force", "a..b", "../main", "main..", "a b", "a\nb", "a\tb", "a\\b",
            "a~1", "a^1", "a:1", "a?1", "a*1", "a[1", "a@{1}", "a//b", "/main", "main/", "main.",
            ".hidden", "a/.hidden", "a.lock", "a/b.lock", "@", "feature/", "refs/heads/main.lock",
        )) {
            assertFalse(bad, WorktreeRules.validBranchName(bad))
        }
    }

    @Test fun `only the worktrees path shape is accepted`() {
        assertTrue(WorktreeRules.validStoredPath(".worktrees/chat"))
        assertTrue(WorktreeRules.validStoredPath(".worktrees/chat-1"))
        for (bad in listOf(
            ".worktrees", ".worktrees/", ".worktrees/a/b", ".worktrees/../x", ".worktrees/-x",
            "worktrees/chat", "/.worktrees/chat", ".worktrees/a.b", ".worktrees/a b", ".other/chat",
        )) {
            assertFalse(bad, WorktreeRules.validStoredPath(bad))
        }
    }

    @Test fun `pathFor stays inside the sandbox folder`() {
        val sandbox = temp.newFolder("sandbox")

        val path = WorktreeRules.pathFor(sandbox, "chat")
            ?: error("no path")
        assertEquals(File(sandbox, ".worktrees/chat").canonicalFile, path)
        assertTrue(path.path.startsWith(sandbox.canonicalFile.path + File.separator))

        assertNull(WorktreeRules.pathFor(sandbox, "../escape"))
        assertNull(WorktreeRules.resolveInside(sandbox, ".worktrees/../escape"))
        assertNull(WorktreeRules.resolveInside(sandbox, "worktrees/chat"))
        assertNull(WorktreeRules.resolveInside(sandbox, "/etc/passwd"))
    }

    @Test fun `resolveInside refuses a symlinked worktrees folder that leaves the sandbox`() {
        val sandbox = temp.newFolder("sandbox2")
        val outside = temp.newFolder("outside")
        val linked = runCatching { java.nio.file.Files.createSymbolicLink(File(sandbox, ".worktrees").toPath(), outside.toPath()) }
        org.junit.Assume.assumeTrue(linked.isSuccess)

        assertNull(WorktreeRules.resolveInside(sandbox, ".worktrees/chat"))
    }

    @Test fun `merge probe exit codes map to clean, conflict and unknown`() {
        assertEquals(WorktreeMergeStatus.CLEAN, WorktreeRules.mergeStatusFromProbe(0))
        assertEquals(WorktreeMergeStatus.CONFLICT, WorktreeRules.mergeStatusFromProbe(1))
        assertEquals(WorktreeMergeStatus.UNKNOWN, WorktreeRules.mergeStatusFromProbe(2))
        assertEquals(WorktreeMergeStatus.UNKNOWN, WorktreeRules.mergeStatusFromProbe(128))
        assertEquals(WorktreeMergeStatus.UNKNOWN, WorktreeRules.mergeStatusFromProbe(129))
    }

    @Test fun `a fresh branch is not merged but a branch the base contains is`() {
        assertFalse(WorktreeRules.isMerged(sameRevision = true, ancestor = true))
        assertTrue(WorktreeRules.isMerged(sameRevision = false, ancestor = true))
        assertFalse(WorktreeRules.isMerged(sameRevision = false, ancestor = false))
    }

    @Test fun `failed merge output is recognised as a conflict`() {
        assertTrue(WorktreeRules.looksLikeConflict("CONFLICT (content): Merge conflict in notes.md"))
        assertTrue(WorktreeRules.looksLikeConflict("Automatic merge failed; fix conflicts and then commit the result."))
        assertFalse(WorktreeRules.looksLikeConflict("fatal: Not possible to fast-forward"))
        assertNotNull(WorktreeRules.mergeStatusFromProbe(1).label)
        assertEquals("Clean", WorktreeMergeStatus.CLEAN.label)
        assertEquals("Conflict", WorktreeMergeStatus.CONFLICT.label)
        assertEquals("Unavailable", WorktreeMergeStatus.UNAVAILABLE.label)
        assertEquals("Active", WorktreeState.ACTIVE.label)
    }
}
