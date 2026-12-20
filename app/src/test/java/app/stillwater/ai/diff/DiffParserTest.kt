package app.stillwater.ai.diff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for [DiffParser] and the side-by-side pairing. */
class DiffParserTest {
    @Test fun `parses a modified unified diff with line numbers and counts`() {
        val diff = """
            diff --git a/src/Main.kt b/src/Main.kt
            index 1111111..2222222 100644
            --- a/src/Main.kt
            +++ b/src/Main.kt
            @@ -1,3 +1,4 @@ fun main()
             val a = 1
            -val b = 2
            +val b = 3
            +val c = 4
             val d = 5
        """.trimIndent()

        val file = DiffParser.parse(diff)

        assertEquals("src/Main.kt", file.path)
        assertNull(file.oldPath)
        assertFalse(file.binary)
        assertFalse(file.tooLarge)
        assertFalse(file.combined)
        assertEquals(2, file.additions)
        assertEquals(1, file.deletions)
        assertEquals(1, file.hunks.size)
        val hunk = file.hunks.single()
        assertEquals(1, hunk.oldStart)
        assertEquals(3, hunk.oldCount)
        assertEquals(1, hunk.newStart)
        assertEquals(4, hunk.newCount)
        assertEquals("@@ -1,3 +1,4 @@ fun main()", hunk.header)
        assertEquals(5, hunk.lines.size)
        assertEquals(DiffLine(DiffLineKind.CONTEXT, "val a = 1", oldLine = 1, newLine = 1), hunk.lines[0])
        assertEquals(DiffLine(DiffLineKind.DELETED, "val b = 2", oldLine = 2, newLine = null), hunk.lines[1])
        assertEquals(DiffLine(DiffLineKind.ADDED, "val b = 3", oldLine = null, newLine = 2), hunk.lines[2])
        assertEquals(DiffLine(DiffLineKind.ADDED, "val c = 4", oldLine = null, newLine = 3), hunk.lines[3])
        assertEquals(DiffLine(DiffLineKind.CONTEXT, "val d = 5", oldLine = 3, newLine = 4), hunk.lines[4])
        assertTrue(file.meta.contains("index 1111111..2222222 100644"))
    }

    @Test fun `added file keeps paths with spaces and strips the trailing tab git adds`() {
        val diff = listOf(
            "diff --git a/dir with space/new file.txt b/dir with space/new file.txt",
            "new file mode 100644",
            "index 0000000..45b983b",
            "--- /dev/null",
            "+++ b/dir with space/new file.txt\t",
            "@@ -0,0 +1,2 @@",
            "+hi",
            "+there",
        ).joinToString("\n")

        val file = DiffParser.parse(diff)

        assertEquals("dir with space/new file.txt", file.path)
        assertNull(file.oldPath)
        assertEquals(2, file.additions)
        assertEquals(0, file.deletions)
        assertTrue(file.meta.contains("new file mode 100644"))
        val hunk = file.hunks.single()
        assertEquals(0, hunk.oldStart)
        assertEquals(0, hunk.oldCount)
        assertEquals(1, hunk.newStart)
        assertEquals(2, hunk.newCount)
        assertEquals(DiffLine(DiffLineKind.ADDED, "hi", newLine = 1), hunk.lines[0])
        assertEquals(DiffLine(DiffLineKind.ADDED, "there", newLine = 2), hunk.lines[1])
    }

    @Test fun `deleted file keeps its path and removed lines`() {
        val diff = listOf(
            "diff --git a/old.txt b/old.txt",
            "deleted file mode 100644",
            "index 1111111..0000000",
            "--- a/old.txt",
            "+++ /dev/null",
            "@@ -1 +0,0 @@",
            "-bye",
        ).joinToString("\n")

        val file = DiffParser.parse(diff)

        assertEquals("old.txt", file.path)
        assertNull(file.oldPath)
        assertEquals(0, file.additions)
        assertEquals(1, file.deletions)
        assertTrue(file.meta.contains("deleted file mode 100644"))
        val hunk = file.hunks.single()
        assertEquals(1, hunk.oldStart)
        assertEquals(1, hunk.oldCount)
        assertEquals(0, hunk.newStart)
        assertEquals(0, hunk.newCount)
        assertEquals(DiffLine(DiffLineKind.DELETED, "bye", oldLine = 1), hunk.lines.single())
    }

    @Test fun `pure rename keeps old and new paths and no hunks`() {
        val diff = """
            diff --git a/old name.txt b/new name.txt
            similarity index 100%
            rename from old name.txt
            rename to new name.txt
        """.trimIndent()

        val file = DiffParser.parse(diff)

        assertEquals("new name.txt", file.path)
        assertEquals("old name.txt", file.oldPath)
        assertTrue(file.hunks.isEmpty())
        assertFalse(file.binary)
        assertTrue(file.meta.any { it.startsWith("rename from ") })
        assertTrue(file.meta.any { it.startsWith("rename to ") })
    }

    @Test fun `rename with modification parses headers and hunks`() {
        val diff = listOf(
            "diff --git a/old.kt b/new.kt",
            "similarity index 80%",
            "rename from old.kt",
            "rename to new.kt",
            "index 1111111..2222222 100644",
            "--- a/old.kt",
            "+++ b/new.kt",
            "@@ -1,2 +1,2 @@",
            " keep",
            "-old",
            "+new",
        ).joinToString("\n")

        val file = DiffParser.parse(diff)

        assertEquals("new.kt", file.path)
        assertEquals("old.kt", file.oldPath)
        assertEquals(1, file.hunks.size)
        assertEquals(1, file.additions)
        assertEquals(1, file.deletions)
    }

    @Test fun `binary file is flagged with no hunks`() {
        val diff = """
            diff --git a/img.png b/img.png
            new file mode 100644
            index 0000000..d33e394
            Binary files /dev/null and b/img.png differ
        """.trimIndent()

        val file = DiffParser.parse(diff)

        assertEquals("img.png", file.path)
        assertTrue(file.binary)
        assertFalse(file.tooLarge)
        assertTrue(file.hunks.isEmpty())
    }

    @Test fun `no newline marker becomes a meta line without advancing line numbers`() {
        val diff = listOf(
            "diff --git a/n.txt b/n.txt",
            "--- a/n.txt",
            "+++ b/n.txt",
            "@@ -1 +1 @@",
            "-old",
            "\\ No newline at end of file",
            "+new",
        ).joinToString("\n")

        val file = DiffParser.parse(diff)

        val lines = file.hunks.single().lines
        assertEquals(DiffLine(DiffLineKind.DELETED, "old", oldLine = 1), lines[0])
        assertEquals(DiffLine(DiffLineKind.META, "\\ No newline at end of file"), lines[1])
        assertEquals(DiffLine(DiffLineKind.ADDED, "new", newLine = 1), lines[2])
        assertEquals(1, file.additions)
        assertEquals(1, file.deletions)
    }

    @Test fun `combined conflict diff parses into added and context lines`() {
        val diff = listOf(
            "diff --cc c.txt",
            "index 024e98e,f8b4fd2..0000000",
            "--- a/c.txt",
            "+++ b/c.txt",
            "@@@ -1,3 -1,3 +1,7 @@@",
            "  a",
            "++<<<<<<< HEAD",
            " +b-main",
            "++=======",
            "+ b-two",
            "++>>>>>>> other",
            "  c",
        ).joinToString("\n")

        val file = DiffParser.parse(diff)

        assertEquals("c.txt", file.path)
        assertTrue(file.combined)
        assertEquals(5, file.additions)
        assertEquals(0, file.deletions)
        val hunk = file.hunks.single()
        assertEquals(1, hunk.oldStart)
        assertEquals(3, hunk.oldCount)
        assertEquals(1, hunk.newStart)
        assertEquals(7, hunk.newCount)
        assertEquals(
            listOf(DiffLineKind.CONTEXT, DiffLineKind.ADDED, DiffLineKind.ADDED, DiffLineKind.ADDED, DiffLineKind.ADDED, DiffLineKind.ADDED, DiffLineKind.CONTEXT),
            hunk.lines.map { it.kind },
        )
        assertEquals("a", hunk.lines[0].text)
        assertEquals(1, hunk.lines[0].oldLine)
        assertEquals(1, hunk.lines[0].newLine)
        assertEquals("<<<<<<< HEAD", hunk.lines[1].text)
        assertEquals(2, hunk.lines[1].newLine)
        assertNull(hunk.lines[1].oldLine)
        assertEquals("b-main", hunk.lines[2].text)
        assertEquals("=======", hunk.lines[3].text)
        assertEquals("b-two", hunk.lines[4].text)
        assertEquals(">>>>>>> other", hunk.lines[5].text)
        assertEquals("c", hunk.lines[6].text)
        assertEquals(2, hunk.lines[6].oldLine)
        assertEquals(7, hunk.lines[6].newLine)
    }

    @Test fun `mode change has metadata and no text hunks`() {
        val diff = """
            diff --git a/run.sh b/run.sh
            old mode 100644
            new mode 100755
        """.trimIndent()

        val file = DiffParser.parse(diff)

        assertEquals("run.sh", file.path)
        assertTrue(file.hunks.isEmpty())
        assertFalse(file.binary)
        assertTrue(file.meta.contains("old mode 100644"))
        assertTrue(file.meta.contains("new mode 100755"))
    }

    @Test fun `quoted paths are decoded`() {
        val diff = """
            diff --git "a/dir/old name.txt" "b/dir/new name.txt"
            similarity index 100%
            rename from "dir/old name.txt"
            rename to "dir/new name.txt"
        """.trimIndent()

        val file = DiffParser.parse(diff)

        assertEquals("dir/new name.txt", file.path)
        assertEquals("dir/old name.txt", file.oldPath)
    }

    @Test fun `limits turn an oversized diff into the large fallback with its path`() {
        val diff = """
            diff --git a/big.txt b/big.txt
            --- a/big.txt
            +++ b/big.txt
            @@ -1,2 +1,2 @@
             same
            -old
            +new
        """.trimIndent()

        val byLines = DiffParser.parse(diff, "fallback.txt", maxLines = 3)
        assertTrue(byLines.tooLarge)
        assertTrue(byLines.hunks.isEmpty())
        assertEquals("big.txt", byLines.path)

        val byChars = DiffParser.parse(diff, "fallback.txt", maxChars = 20)
        assertTrue(byChars.tooLarge)
        assertTrue(byChars.hunks.isEmpty())
        assertEquals("big.txt", byChars.path)
    }

    @Test fun `empty and malformed input never crashes`() {
        val empty = DiffParser.parse("", "fallback.txt")
        assertEquals("fallback.txt", empty.path)
        assertTrue(empty.hunks.isEmpty())
        assertFalse(empty.binary)
        assertFalse(empty.tooLarge)

        val malformed = DiffParser.parse("@@ not a hunk\n-random\n+garbage\n", "fallback.txt")
        assertEquals("fallback.txt", malformed.path)
        assertTrue(malformed.hunks.isEmpty())

        val nonsense = DiffParser.parse("not a diff at all", "fallback.txt")
        assertEquals("fallback.txt", nonsense.path)
        assertTrue(nonsense.hunks.isEmpty())
        assertTrue(DiffParser.parseAll("not a diff at all").isEmpty())
    }

    @Test fun `whitespace-only diffs and significant whitespace are handled`() {
        // `git diff --ignore-all-space` emits nothing for a whitespace-only edit.
        val ignored = DiffParser.parse("", "ws.txt")
        assertEquals("ws.txt", ignored.path)
        assertTrue(ignored.hunks.isEmpty())
        assertEquals(0, ignored.additions)
        assertEquals(0, ignored.deletions)

        val significant = listOf(
            "diff --git a/ws.txt b/ws.txt",
            "--- a/ws.txt",
            "+++ b/ws.txt",
            "@@ -1 +1 @@",
            "-b",
            "+  b  ",
        ).joinToString("\n")
        val parsed = DiffParser.parse(significant)
        assertEquals("b", parsed.hunks.single().lines[0].text)
        assertEquals("  b  ", parsed.hunks.single().lines[1].text)
    }

    @Test fun `header-only and empty diffs have no hunks`() {
        val headerOnly = DiffParser.parse("diff --git a/a.txt b/a.txt\nindex 1..2 100644\n", "a.txt")
        assertEquals("a.txt", headerOnly.path)
        assertTrue(headerOnly.hunks.isEmpty())
        assertFalse(headerOnly.binary)
        assertFalse(headerOnly.tooLarge)
    }

    @Test fun `parseAll returns each file in a multi-file diff`() {
        val diff = listOf(
            "diff --git a/a.txt b/a.txt",
            "--- a/a.txt",
            "+++ b/a.txt",
            "@@ -1 +1 @@",
            "-a",
            "+b",
            "diff --git a/c.txt b/c.txt",
            "--- a/c.txt",
            "+++ b/c.txt",
            "@@ -1 +1 @@",
            "-c",
            "+d",
        ).joinToString("\n")

        val files = DiffParser.parseAll(diff)

        assertEquals(listOf("a.txt", "c.txt"), files.map { it.path })
    }

    @Test fun `side-by-side pairs deletions and additions within a change block`() {
        val hunk = DiffHunk(
            oldStart = 1,
            oldCount = 4,
            newStart = 1,
            newCount = 3,
            header = "@@ -1,4 +1,3 @@",
            lines = listOf(
                DiffLine(DiffLineKind.CONTEXT, "start", 1, 1),
                DiffLine(DiffLineKind.DELETED, "d1", 2, null),
                DiffLine(DiffLineKind.DELETED, "d2", 3, null),
                DiffLine(DiffLineKind.ADDED, "a1", null, 2),
                DiffLine(DiffLineKind.META, "\\ No newline at end of file"),
                DiffLine(DiffLineKind.CONTEXT, "end", 4, 3),
            ),
        )

        val rows = sideBySideRows(hunk)

        assertEquals(5, rows.size)
        assertEquals("start", rows[0].left?.text)
        assertEquals("start", rows[0].right?.text)
        assertEquals("d1", rows[1].left?.text)
        assertEquals("a1", rows[1].right?.text)
        assertEquals("d2", rows[2].left?.text)
        assertNull(rows[2].right)
        assertEquals("\\ No newline at end of file", rows[3].left?.text)
        assertNull(rows[3].right)
        assertEquals("end", rows[4].left?.text)
        assertEquals(3, rows[4].right?.newLine)
    }
}
