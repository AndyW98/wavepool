package app.stillwater.ai.workspace

import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.PeerEntity
import app.stillwater.data.db.RemoteFileEntity
import app.stillwater.ingest.IngestRequest
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI

/** Copying between a sandbox folder and the library (#19), both ways, through the real pipeline and the shared lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxLibraryCopyTest {
    @get:Rule val temp = TemporaryFolder()

    private val payload = ByteArray(1024) { it.toByte() }

    private class Fixture(val lib: TestLibrary, val sandbox: File, val locks: SandboxLocks, val copy: SandboxLibraryCopy)

    private fun withCopy(
        quota: Long = SandboxLimits.QUOTA_BYTES,
        openUri: (String) -> java.io.InputStream? = { null },
        block: suspend Fixture.() -> Unit,
    ) = runBlocking<Unit> {
        val lib = TestLibrary(temp.newFolder(), payload)
        val locks = SandboxLocks()
        try {
            Fixture(lib, temp.newFolder("sandbox"), locks, SandboxLibraryCopy(lib.library, lib.storage, locks, openUri, quota)).block()
        } finally {
            lib.close()
        }
    }

    private fun File.write(path: String, bytes: ByteArray) = File(this, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    // ---- sandbox → library ----

    @Test fun `a sandbox file goes into the library through the ingest pipeline and stays in the sandbox`() = withCopy {
        val bytes = "Quarterly numbers".toByteArray()
        sandbox.write("reports/q3.txt", bytes)
        val result = copy.toLibrary(sandbox, "reports/q3.txt") as SandboxCopyResult.Copied
        assertEquals("Copied q3.txt to your library.", result.message)

        val row = lib.db.localFiles().get(result.id)!!.file
        assertEquals(Origin.LOCAL_FILE, row.origin)
        assertEquals(StorageMode.MANAGED, row.storageMode)
        assertEquals(IngestStatus.PENDING, row.status)
        assertEquals(null, row.folderId)
        // Staged under the original name for the ingest job, outside the sandbox.
        val staged = File(URI(row.input))
        assertEquals("q3.txt", staged.name)
        assertArrayEquals(bytes, staged.readBytes())
        assertFalse(staged.canonicalPath.startsWith(sandbox.canonicalPath))

        lib.pipeline.process(row.id)
        assertEquals(IngestStatus.READY, lib.db.localFiles().get(row.id)!!.file.status)
        assertFalse("the staging copy is removed once ingested", staged.exists())
        assertArrayEquals("the sandbox file stays", bytes, File(sandbox, "reports/q3.txt").readBytes())
    }

    @Test fun `the library folder is asked for only once the file was read`() = withCopy {
        val folderId = lib.library.createFolder("Work")
        var asked = 0
        val missing = copy.toLibrary(sandbox, "nope.txt") { asked++; folderId }
        assertEquals(SandboxCopyResult.Refused("File not found."), missing)
        assertEquals(0, asked)

        sandbox.write("a.txt", byteArrayOf(1))
        val copied = copy.toLibrary(sandbox, "a.txt") { asked++; folderId } as SandboxCopyResult.Copied
        assertEquals(1, asked)
        assertEquals(folderId, lib.db.localFiles().get(copied.id)!!.file.folderId)
    }

    @Test fun `sandbox to library refuses folders, bad paths and links, and a gone folder leaves no staging file`() = withCopy {
        File(sandbox, "data").mkdirs()
        assertEquals(SandboxCopyResult.Refused("data is a folder. Copy its files one at a time."), copy.toLibrary(sandbox, "data"))
        assertEquals(
            SandboxCopyResult.Refused("Paths can't leave the sandbox folder (no '..')."),
            copy.toLibrary(sandbox, "../secret.txt"),
        )
        assertEquals(SandboxCopyResult.Refused("Names starting with '.' are reserved in the sandbox."), copy.toLibrary(sandbox, ".hidden"))
        val outside = temp.newFile("outside.txt").apply { writeText("private") }
        java.nio.file.Files.createSymbolicLink(File(sandbox, "link.txt").toPath(), outside.toPath())
        assertEquals(SandboxCopyResult.Refused("Links aren't followed in the sandbox."), copy.toLibrary(sandbox, "link.txt"))

        sandbox.write("b.txt", byteArrayOf(2))
        val refused = copy.toLibrary(sandbox, "b.txt") { throw IllegalArgumentException("Folder no longer exists") }
        assertEquals(SandboxCopyResult.Refused("Folder no longer exists"), refused)
        assertTrue(lib.db.localFiles().all().isEmpty())
        val staging = File(lib.storage.root, "shared-pending")
        assertTrue("staging is cleaned up: ${staging.walk().toList()}", staging.walk().none { it.isFile })
    }

    // ---- library → sandbox ----

    private suspend fun TestLibrary.video(title: String) = add(IngestRequest.Link("https://example.com/$title.mp4", title = title))

    @Test fun `a library file is copied into the sandbox by its title with its extension`() = withCopy {
        val id = lib.video("Lecture 1")
        val result = copy.toSandbox(id, sandbox) as SandboxCopyResult.Copied
        assertEquals("Lecture 1.mp4", result.id)
        assertEquals("Copied \"Lecture 1\" to the sandbox as Lecture 1.mp4.", result.message)
        assertArrayEquals(payload, File(sandbox, "Lecture 1.mp4").readBytes())
        // Into a folder, created if missing.
        val nested = copy.toSandbox(id, sandbox, "videos/2026") as SandboxCopyResult.Copied
        assertEquals("videos/2026/Lecture 1.mp4", nested.id)
        assertTrue(File(sandbox, "videos/2026/Lecture 1.mp4").isFile)
        // No temporary files are left behind.
        assertEquals(listOf("Lecture 1.mp4", "videos"), sandbox.list()!!.sorted())
    }

    @Test fun `a taken name gets a number and nothing is replaced`() = withCopy {
        val id = lib.video("Talk")
        sandbox.write("Talk.mp4", "mine".toByteArray())
        assertEquals("Talk (2).mp4", (copy.toSandbox(id, sandbox) as SandboxCopyResult.Copied).id)
        assertEquals("Talk (3).mp4", (copy.toSandbox(id, sandbox) as SandboxCopyResult.Copied).id)
        assertEquals("mine", File(sandbox, "Talk.mp4").readText())
        assertArrayEquals(payload, File(sandbox, "Talk (3).mp4").readBytes())
    }

    @Test fun `a copy over the sandbox quota is refused and leaves nothing`() = withCopy(quota = 1500) {
        val id = lib.video("Big")
        sandbox.write("already.bin", ByteArray(600))
        assertEquals(
            SandboxCopyResult.Refused("The sandbox is full (1.5 KiB). Delete something first."),
            copy.toSandbox(id, sandbox),
        )
        assertEquals(listOf("already.bin"), sandbox.list()!!.toList())
    }

    @Test fun `a linked file larger than its recorded size is still held to the quota while copying`() = withCopy(
        quota = 2048, openUri = { ByteArrayInputStream(ByteArray(4096)) },
    ) {
        val id = lib.add(IngestRequest.File("content://docs/linked.pdf", keepInPlace = true, displayName = "linked.pdf"))
        lib.db.localFiles().get(id)!!.file.let { assertEquals(StorageMode.REFERENCE, it.storageMode) }
        assertEquals(
            SandboxCopyResult.Refused("The sandbox is full (2.0 KiB). Delete something first."),
            copy.toSandbox(id, sandbox),
        )
        assertEquals(emptyList<String>(), sandbox.list()!!.toList())
    }

    @Test fun `a linked file is read through its content URI`() = withCopy(openUri = { ByteArrayInputStream("pdf bytes".toByteArray()) }) {
        val id = lib.add(IngestRequest.File("content://docs/paper.pdf", keepInPlace = true, displayName = "paper.pdf"))
        val result = copy.toSandbox(id, sandbox) as SandboxCopyResult.Copied
        assertTrue(result.id, result.id.endsWith(".pdf"))
        assertEquals("pdf bytes", File(sandbox, result.id).readText())
    }

    @Test fun `a linked file that can't be opened is refused`() = withCopy {
        val id = lib.add(IngestRequest.File("content://docs/gone.pdf", keepInPlace = true, displayName = "gone.pdf"))
        val result = copy.toSandbox(id, sandbox)
        assertTrue(result.toString(), result is SandboxCopyResult.Refused && result.message.startsWith("Couldn't read"))
        assertEquals(emptyList<String>(), sandbox.list()!!.toList())
    }

    @Test fun `trashed, unknown, peer and unfinished files are refused`() = withCopy {
        val trashed = lib.video("Old")
        assertTrue(lib.library.moveToTrash(trashed))
        assertEquals(SandboxCopyResult.Refused(SandboxLibraryCopy.NO_FILE), copy.toSandbox(trashed, sandbox))
        assertEquals(SandboxCopyResult.Refused(SandboxLibraryCopy.NO_FILE), copy.toSandbox("missing", sandbox))
        assertEquals(SandboxCopyResult.Refused(SandboxLibraryCopy.NO_FILE), copy.toSandbox("  ", sandbox))

        lib.db.peers().upsert(PeerEntity("peer", "Tablet", 0))
        lib.db.remote().insertFiles(listOf(RemoteFileEntity("peer", "remote-1", "Theirs", null, 1, "video/mp4", 0, false, 0)))
        assertEquals(SandboxCopyResult.Refused(SandboxLibraryCopy.NO_FILE), copy.toSandbox("remote-1", sandbox))

        val pending = lib.library.ingest(IngestRequest.Link("https://example.com/later.mp4", title = "Later"))
        assertEquals(
            SandboxCopyResult.Refused("\"Later\" isn't ready yet. Try again once it has been added."),
            copy.toSandbox(pending, sandbox),
        )
        assertEquals(emptyList<String>(), sandbox.list()!!.toList())
    }

    @Test fun `a file in the way of the target folder is refused`() = withCopy {
        val id = lib.video("Clip")
        sandbox.write("out", byteArrayOf(1))
        assertEquals(SandboxCopyResult.Refused("out is a file, not a folder."), copy.toSandbox(id, sandbox, "out"))
        assertEquals(SandboxCopyResult.Refused("Paths can't leave the sandbox folder (no '..')."), copy.toSandbox(id, sandbox, "../x"))
    }

    @Test fun `both directions wait for the sandbox's lock`() = withCopy {
        val id = lib.video("Locked")
        sandbox.write("in.txt", byteArrayOf(1))
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coroutineScope {
            val holder = launch { locks.withLock(sandbox) { held.complete(Unit); release.await() } }
            held.await()
            val toSandbox = async { copy.toSandbox(id, sandbox) }
            val toLibrary = async { copy.toLibrary(sandbox, "in.txt") }
            delay(200)
            assertFalse(toSandbox.isCompleted)
            assertFalse(toLibrary.isCompleted)
            assertFalse(File(sandbox, "Locked.mp4").exists())
            release.complete(Unit)
            withTimeout(10_000) {
                assertTrue(toSandbox.await() is SandboxCopyResult.Copied)
                assertTrue(toLibrary.await() is SandboxCopyResult.Copied)
            }
            holder.join()
        }
    }

    @Test fun `file names are made safe for the sandbox`() {
        fun name(title: String, managed: String? = "library/unsorted/x.mp4", kind: app.stillwater.core.model.FileKind = app.stillwater.core.model.FileKind.VIDEO) =
            SandboxLibraryCopy.fileName(
                app.stillwater.data.local.LocalFile(
                    "x", title, Origin.LOCAL_FILE, StorageMode.MANAGED, null, null, null, null, null, null, 0, IngestStatus.READY, null, null,
                    kind = kind,
                ),
                managed?.let(::File),
            )
        assertEquals("Talk.mp4", name("Talk"))
        assertEquals("Talk.mp4", name("Talk.mp4"))
        assertEquals("a-b.mp4", name("a/b"))
        assertEquals("hidden.mp4", name(".hidden"))
        assertEquals("file.mp4", name("..."))
        assertEquals("Notes.md", name("Notes", managed = null, kind = app.stillwater.core.model.FileKind.MARKDOWN))
        assertEquals("Thing", name("Thing", managed = null, kind = app.stillwater.core.model.FileKind.OTHER))
        val long = name("é".repeat(300))
        assertTrue(long, long.endsWith(".mp4") && long.encodeToByteArray().size + " (999)".length <= SandboxLimits.MAX_NAME_BYTES)
        assertTrue(SandboxPath.isValid(long))
    }
}
