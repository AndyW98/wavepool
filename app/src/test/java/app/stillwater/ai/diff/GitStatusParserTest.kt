package app.stillwater.ai.diff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for [GitStatusParser]: porcelain v2/v1 `-z` output, renames, spaces, branches and conflicts. */
class GitStatusParserTest {
    @Test fun `porcelain v2 parses branch headers, both sides, renames, conflicts and untracked files`() {
        val output = listOf(
            "# branch.oid abc123",
            "# branch.head main",
            "# branch.upstream origin/main",
            "# branch.ab +2 -1",
            "1 .M N... 100644 100644 100644 1111111 2222222 del.txt",
            "1 M. N... 100644 100644 100644 1111111 2222222 staged.txt",
            "1 MM N... 100644 100644 100644 1111111 2222222 both.txt",
            "2 R. N... 100644 100644 100644 1111111 2222222 R100 new name.txt",
            "old name.txt",
            "u UU N... 100644 100644 100644 100644 1111111 2222222 3333333 conflict.txt",
            "? un tracked.txt",
            "! ignored.log",
            "1 malformed",
            "junk",
        ).joinToString("\u0000") + "\u0000"

        val status = GitStatusParser.parsePorcelainV2(output)

        assertEquals("main", status.branch)
        assertFalse(status.detached)
        assertEquals("abc123", status.oid)
        assertEquals("origin/main", status.upstream)
        assertEquals(2, status.ahead)
        assertEquals(1, status.behind)

        assertEquals(7, status.files.size)
        assertEquals(4, status.staged.size)
        assertEquals(4, status.unstaged.size)
        assertEquals(6, status.changedPaths)
        assertTrue(status.hasChanges)

        val deleted = status.unstaged.single { it.path == "del.txt" }
        assertEquals(ChangeStatus.MODIFIED, deleted.status)
        assertFalse(deleted.staged)
        assertTrue(deleted.unstaged)

        val staged = status.staged.single { it.path == "staged.txt" }
        assertEquals(ChangeStatus.MODIFIED, staged.status)
        assertTrue(staged.staged)
        assertFalse(staged.unstaged)

        val both = status.files.filter { it.path == "both.txt" }
        assertEquals(2, both.size)
        assertEquals(ChangeStatus.MODIFIED, both.single { it.staged }.status)
        assertEquals(ChangeStatus.MODIFIED, both.single { it.unstaged }.status)

        val rename = status.staged.single { it.status == ChangeStatus.RENAMED }
        assertEquals("new name.txt", rename.path)
        assertEquals("old name.txt", rename.oldPath)
        assertEquals("old name.txt → new name.txt", rename.displayPath)
        assertTrue(rename.staged)

        val conflict = status.files.single { it.path == "conflict.txt" }
        assertEquals(ChangeStatus.CONFLICT, conflict.status)
        assertTrue(conflict.staged)
        assertTrue(conflict.unstaged)

        val untracked = status.unstaged.single { it.path == "un tracked.txt" }
        assertEquals(ChangeStatus.ADDED, untracked.status)
        assertTrue(untracked.untracked)
        assertTrue(untracked.unstaged)
        assertFalse(untracked.staged)

        assertTrue("ignored files are not changes", status.files.none { it.path == "ignored.log" })
    }

    @Test fun `porcelain v2 handles detached and initial HEAD`() {
        val detached = GitStatusParser.parsePorcelainV2(
            listOf("# branch.head (detached)", "# branch.oid deadbeef", "? one.txt").joinToString("\u0000"),
        )
        assertNull(detached.branch)
        assertTrue(detached.detached)
        assertEquals("deadbeef", detached.oid)
        assertEquals("one.txt", detached.unstaged.single().path)

        val initial = GitStatusParser.parsePorcelainV2(
            listOf("# branch.oid (initial)", "# branch.head main", "? first.txt").joinToString("\u0000"),
        )
        assertEquals("main", initial.branch)
        assertFalse(initial.detached)
        assertNull(initial.oid)
        assertEquals(1, initial.unstaged.size)
    }

    @Test fun `porcelain v2 skips malformed records and empty output`() {
        val empty = GitStatusParser.parsePorcelainV2("")
        assertTrue(empty.files.isEmpty())
        assertNull(empty.branch)

        val malformed = GitStatusParser.parsePorcelainV2(
            listOf("1 bad", "x y z", "# branch.head main", "u short", "? ").joinToString("\u0000"),
        )
        assertEquals("main", malformed.branch)
        assertTrue(malformed.files.isEmpty())
    }

    @Test fun `porcelain v2 rename in a directory with spaces keeps both paths`() {
        val output = listOf(
            "# branch.head main",
            "2 R. N... 100644 100644 100644 1111111 2222222 R100 dir with space/new file.txt",
            "dir with space/old file.txt",
        ).joinToString("\u0000")

        val status = GitStatusParser.parsePorcelainV2(output)

        val entry = status.staged.single()
        assertEquals("dir with space/new file.txt", entry.path)
        assertEquals("dir with space/old file.txt", entry.oldPath)
    }

    @Test fun `porcelain v1 fallback parses statuses, renames, untracked and conflicts`() {
        val output = listOf(
            " M del.txt",
            "A  added name.txt",
            "RM new name.txt",
            "old name.txt",
            "?? un tracked.txt",
            "!! ignored.log",
            "AA conflict.txt",
            " U also conflict.txt",
            "??",
        ).joinToString("\u0000") + "\u0000"

        val status = GitStatusParser.parsePorcelainV1(output, branch = "trunk", detached = false)

        assertEquals("trunk", status.branch)
        assertFalse(status.detached)

        val deleted = status.unstaged.single { it.path == "del.txt" }
        assertEquals(ChangeStatus.MODIFIED, deleted.status)

        val added = status.staged.single { it.path == "added name.txt" }
        assertEquals(ChangeStatus.ADDED, added.status)

        val rename = status.staged.single { it.status == ChangeStatus.RENAMED }
        assertEquals("new name.txt", rename.path)
        assertEquals("old name.txt", rename.oldPath)
        val modifiedAfterRename = status.unstaged.single { it.path == "new name.txt" }
        assertEquals(ChangeStatus.MODIFIED, modifiedAfterRename.status)
        assertNull("a later worktree modification isn't itself a rename", modifiedAfterRename.oldPath)

        val untracked = status.unstaged.single { it.path == "un tracked.txt" }
        assertTrue(untracked.untracked)
        assertEquals(ChangeStatus.ADDED, untracked.status)

        val conflicts = status.files.filter { it.status == ChangeStatus.CONFLICT }
        assertEquals(2, conflicts.size)
        assertTrue(conflicts.all { it.staged && it.unstaged })

        assertTrue(status.files.none { it.path == "ignored.log" })
    }

    @Test fun `porcelain v1 carries a detached branch through`() {
        val status = GitStatusParser.parsePorcelainV1("?? new.txt\u0000", branch = null, detached = true)
        assertNull(status.branch)
        assertTrue(status.detached)
        assertEquals("new.txt", status.unstaged.single().path)
    }

    @Test fun `key distinguishes the staged and unstaged sides of the same path`() {
        val output = listOf(
            "# branch.head main",
            "1 MM N... 100644 100644 100644 1111111 2222222 both.txt",
        ).joinToString("\u0000")

        val status = GitStatusParser.parsePorcelainV2(output)
        val staged = status.files.single { it.staged }
        val unstaged = status.files.single { it.unstaged }

        assertEquals("staged:both.txt", staged.key)
        assertEquals("unstaged:both.txt", unstaged.key)
    }
}
