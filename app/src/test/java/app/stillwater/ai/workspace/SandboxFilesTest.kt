package app.stillwater.ai.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class SandboxFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun sandbox(quota: Long = SandboxLimits.QUOTA_BYTES): Pair<File, SandboxFiles> {
        val dir = temp.newFolder("sandbox")
        return dir to SandboxFiles(dir, quota)
    }

    @Test fun `paths are normalised and anything that could leave the folder is refused`() {
        assertEquals("a/b/c.txt", SandboxPath.normalize("a/./b//c.txt"))
        assertEquals("notes.md", SandboxPath.normalize("./notes.md"))
        assertEquals("", SandboxPath.normalize("", allowRoot = true))
        assertEquals("", SandboxPath.normalize(".", allowRoot = true))
        assertEquals("Ünïcode name.txt", SandboxPath.normalize("Ünïcode name.txt"))
        val refused = listOf(
            "", ".", "/etc/passwd", "/", "..", "../outside.txt", "a/../../outside.txt", "a/..", "a\\..\\b", "C:\\x",
            ".hidden", "a/.git/config", ".notes.md.tmp", "bad\u0000name", "line\nbreak",
            "x".repeat(129), (1..17).joinToString("/") { "d" }, "a/".repeat(300),
        )
        for (path in refused) {
            assertThrows(path, SandboxPathException::class.java) { SandboxPath.normalize(path) }
        }
        assertTrue(SandboxPath.isValid("a/b.txt"))
        assertFalse(SandboxPath.isValid("a//b.txt"))
        assertFalse(SandboxPath.isValid("../b.txt"))
    }

    @Test fun `symbolic links are never followed, inside or out`() {
        val (dir, files) = sandbox()
        val outside = temp.newFolder("outside")
        File(outside, "secret.txt").writeText("secret")
        Files.createSymbolicLink(File(dir, "escape").toPath(), outside.toPath())
        Files.createSymbolicLink(File(dir, "file-link").toPath(), File(outside, "secret.txt").toPath())
        File(dir, "real.txt").writeText("real")

        assertThrows(SandboxPathException::class.java) { files.read("escape/secret.txt") }
        assertThrows(SandboxPathException::class.java) { files.read("file-link") }
        assertThrows(SandboxPathException::class.java) { files.write("escape/new.txt", "x") }
        assertThrows(SandboxPathException::class.java) { files.delete("escape", recursive = true) }
        assertThrows(SandboxPathException::class.java) { files.move("real.txt", "escape/real.txt") }
        assertEquals(listOf("real.txt"), files.walk().map { it.path })
        assertEquals(setOf("real.txt"), files.pythonSnapshot().files.keys)
        assertEquals("secret", File(outside, "secret.txt").readText())
        assertFalse(File(outside, "new.txt").exists())
    }

    @Test fun `list is recursive with sizes, can start in a subfolder and hides internal files`() {
        val (dir, files) = sandbox()
        assertEquals("The sandbox folder is empty.", files.list(null))
        File(dir, "notes.md").writeText("12345")
        File(dir, "data/raw").mkdirs()
        File(dir, "data/raw/big.bin").writeBytes(ByteArray(2048))
        File(dir, "data/empty").mkdirs()
        File(dir, ".notes.md.tmp").writeText("internal")

        assertEquals(
            "data/\ndata/empty/\ndata/raw/\ndata/raw/big.bin (2.0 KiB)\nnotes.md (5 B)\n2.0 KiB of 256.0 MiB used.",
            files.list(""),
        )
        assertEquals("data/raw/big.bin (2.0 KiB)\n2.0 KiB of 256.0 MiB used.", files.list("data/raw"))
        assertEquals("data/empty/ is empty.", files.list("data/empty"))
        assertEquals("Folder not found.", files.list("missing"))
        assertThrows(SandboxPathException::class.java) { files.list("..") }
    }

    @Test fun `read returns text in slices on character boundaries`() {
        val (dir, files) = sandbox()
        File(dir, "short.txt").writeText("hello")
        assertEquals("hello", files.read("short.txt"))
        assertEquals("llo\n\n[Bytes 2–5 of 5. Read on with offset 5.]", files.read("short.txt", offset = 2))
        assertEquals("he\n\n[Bytes 0–2 of 5. Read on with offset 2.]", files.read("short.txt", length = 2))
        assertEquals("short.txt has only 5 bytes.", files.read("short.txt", offset = 6))

        // "é" is two bytes: a slice never cuts one in half.
        File(dir, "accents.txt").writeText("éééé")
        assertEquals("é\n\n[Bytes 0–2 of 8. Read on with offset 2.]", files.read("accents.txt", length = 3))
        assertEquals("éé\n\n[Bytes 4–8 of 8. Read on with offset 8.]", files.read("accents.txt", offset = 3))

        // A long file is cut at the default length.
        File(dir, "long.txt").writeText("a".repeat(100_000))
        val first = files.read("long.txt")
        assertTrue(first.startsWith("a".repeat(SandboxLimits.DEFAULT_READ_BYTES) + "\n\n[Bytes 0–16384 of 100000."))
        // Asking for more than the most per call gets the most.
        assertTrue(files.read("long.txt", length = 1_000_000).startsWith("a".repeat(65_536) + "\n\n[Bytes 0–65536 of 100000."))
    }

    @Test fun `binary and non-UTF-8 files are described, folders and missing files say so`() {
        val (dir, files) = sandbox()
        File(dir, "image.png").writeBytes(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 0, 1, 2))
        File(dir, "latin1.txt").writeBytes(byteArrayOf('c'.code.toByte(), 0xE9.toByte(), 'a'.code.toByte()))
        File(dir, "folder").mkdirs()
        assertTrue(files.read("image.png").startsWith("image.png isn't UTF-8 text (image/png, 5 B)"))
        assertTrue(files.read("latin1.txt").startsWith("latin1.txt isn't UTF-8 text"))
        assertEquals("folder is a folder; use list_sandbox_files.", files.read("folder"))
        assertEquals("File not found.", files.read("missing.txt"))
    }

    @Test fun `write creates folders, replaces files and respects its limits`() {
        val (dir, files) = sandbox(quota = 100)
        assertEquals("Saved reports/2026/summary.md.", files.write("reports/2026/summary.md", "# Summary"))
        assertEquals("# Summary", File(dir, "reports/2026/summary.md").readText())
        assertEquals("Saved reports/2026/summary.md.", files.write("reports/2026/summary.md", "changed"))
        assertEquals("changed", File(dir, "reports/2026/summary.md").readText())
        assertEquals("reports is a folder.", files.write("reports", "x"))
        assertEquals("A file is in the way of reports/2026/summary.md/x's folder.", files.write("reports/2026/summary.md/x", "x"))
        assertTrue(files.write("too-much.txt", "x".repeat(200)).startsWith("The sandbox is full"))
        assertFalse(File(dir, "too-much.txt").exists())
        // Replacing a file counts only the difference.
        assertEquals("Saved reports/2026/summary.md.", files.write("reports/2026/summary.md", "y".repeat(95)))
        assertTrue(SandboxFiles(dir).write("huge.txt", "x".repeat(SandboxLimits.MAX_WRITE_BYTES + 1)).contains("write it in Python"))
        assertEquals(listOf("summary.md"), File(dir, "reports/2026").list()!!.toList())
    }

    @Test fun `delete removes files and folders, non-empty ones only when asked`() {
        val (dir, files) = sandbox()
        File(dir, "a/b").mkdirs()
        File(dir, "a/b/c.txt").writeText("c")
        File(dir, "empty").mkdirs()
        File(dir, "f.txt").writeText("f")
        assertEquals("Deleted f.txt.", files.delete("f.txt", recursive = false))
        assertEquals("Deleted empty/.", files.delete("empty", recursive = false))
        assertTrue(files.delete("a", recursive = false).contains("isn't empty"))
        assertTrue(File(dir, "a/b/c.txt").exists())
        assertEquals("Deleted a/.", files.delete("a", recursive = true))
        assertEquals("File not found.", files.delete("a", recursive = true))
        assertThrows(SandboxPathException::class.java) { files.delete("..", recursive = true) }
        assertThrows(SandboxPathException::class.java) { files.delete("", recursive = true) }
        assertTrue(dir.isDirectory)
    }

    @Test fun `make folder and move stay inside the sandbox and never replace`() {
        val (dir, files) = sandbox()
        assertEquals("Created docs/drafts/.", files.makeFolder("docs/drafts"))
        assertEquals("docs/drafts/ already exists.", files.makeFolder("docs/drafts"))
        File(dir, "note.txt").writeText("n")
        assertEquals("note.txt is a file.", files.makeFolder("note.txt"))

        assertEquals("Moved note.txt to docs/drafts/renamed.txt.", files.move("note.txt", "docs/drafts/renamed.txt"))
        assertEquals("n", File(dir, "docs/drafts/renamed.txt").readText())
        File(dir, "other.txt").writeText("o")
        assertEquals("docs/drafts/renamed.txt already exists.", files.move("other.txt", "docs/drafts/renamed.txt"))
        assertEquals("A folder can't be moved into itself.", files.move("docs", "docs/drafts/docs"))
        assertEquals("Moved docs to archive/docs.", files.move("docs", "archive/docs"))
        assertTrue(File(dir, "archive/docs/drafts/renamed.txt").isFile)
        assertEquals("File not found.", files.move("missing", "x"))
        assertThrows(SandboxPathException::class.java) { files.move("other.txt", "../other.txt") }
        assertThrows(SandboxPathException::class.java) { files.move("/etc/hosts", "hosts") }
        assertTrue(File(dir, "other.txt").exists())
    }

    @Test fun `Python gets every folder and the files that fit its limits`() {
        val (dir, files) = sandbox()
        File(dir, "a/empty").mkdirs()
        File(dir, "a/small.bin").writeBytes(byteArrayOf(0, 1, 2))
        File(dir, "huge.bin").writeBytes(ByteArray(SandboxLimits.PYTHON_MAX_FILE_BYTES + 1))
        File(dir, ".internal").writeText("x")
        val snapshot = files.pythonSnapshot()
        assertEquals(listOf("a/small.bin"), snapshot.files.keys.toList())
        assertTrue(byteArrayOf(0, 1, 2).contentEquals(snapshot.files.getValue("a/small.bin")))
        assertEquals(listOf("a", "a/empty"), snapshot.folders)
        assertEquals(listOf("huge.bin"), snapshot.skipped)
    }

    @Test fun `Python's changes are saved only when all of them are allowed`() {
        val (dir, files) = sandbox(quota = 1000)
        File(dir, "keep.txt").writeText("keep")
        File(dir, "gone.txt").writeText("gone")
        File(dir, "old/empty").mkdirs()
        File(dir, "huge.bin").writeBytes(ByteArray(10))
        val given = PythonSnapshot(
            mapOf("keep.txt" to "keep".encodeToByteArray(), "gone.txt" to "gone".encodeToByteArray()),
            listOf("old", "old/empty"), listOf("huge.bin"),
        )

        // A bad path anywhere: nothing is saved.
        for (bad in listOf("../escape.txt", ".hidden", "/abs.txt", "a//b")) {
            assertEquals(
                "Python returned a path that isn't allowed in the sandbox.",
                files.applyPython(given, mapOf("fine.txt" to byteArrayOf(1), bad to byteArrayOf(1)), emptyList(), emptyList()),
            )
        }
        assertFalse(File(dir, "fine.txt").exists())
        assertFalse(File(dir.parentFile, "escape.txt").exists())

        // Over the quota: nothing is saved.
        assertTrue(files.applyPython(given, mapOf("big.bin" to ByteArray(2000)), listOf("gone.txt"), emptyList())!!.startsWith("The sandbox is full"))
        assertTrue(File(dir, "gone.txt").exists())

        val png = byteArrayOf(0x89.toByte(), 0x50, 0, 0x7F)
        assertNull(files.applyPython(
            given,
            mapOf("out/chart.png" to png, "keep.txt" to "changed".encodeToByteArray()),
            deleted = listOf("gone.txt", "huge.bin"),
            folders = listOf("out", "new/empty"),
        ))
        assertTrue(png.contentEquals(File(dir, "out/chart.png").readBytes()))
        assertEquals("changed", File(dir, "keep.txt").readText())
        assertFalse(File(dir, "gone.txt").exists())
        assertTrue("files Python wasn't given are never deleted", File(dir, "huge.bin").exists())
        assertTrue(File(dir, "new/empty").isDirectory)
        assertFalse("empty folders Python removed are removed", File(dir, "old").exists())
        assertTrue(dir.walkTopDown().none { it.name.endsWith(".tmp") })
    }

    @Test fun `old flat workspace files stay valid`() {
        val (dir, files) = sandbox()
        File(dir, "report.py").writeText("print(1)")
        File(dir, "data_2026-01.csv").writeText("a,b")
        assertEquals("print(1)", files.read("report.py"))
        assertEquals(setOf("report.py", "data_2026-01.csv"), files.pythonSnapshot().files.keys)
    }
}
