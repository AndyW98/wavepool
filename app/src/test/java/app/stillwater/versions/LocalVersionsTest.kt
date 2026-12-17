package app.stillwater.versions

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class LocalVersionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var lib: TestLibrary
    private var now = 1_000L
    private var hashCalls = 0

    /** Layers in memory by file; strings stand in for strokes (Ink's native code can't load on the JVM). */
    private class FakeInk : InkStore<String> {
        val layers = HashMap<File, InkLayer<String>>()
        override fun save(path: File, layer: InkLayer<String>) { path.writeText("ink $layer"); layers[path] = layer }
        override fun load(path: File) = layers[path] ?: InkLayer()
    }
    private val ink = FakeInk()
    private lateinit var versions: LocalVersions<String>

    @Before fun setUp() = runBlocking {
        lib = TestLibrary(tmp.newFolder("root"))
        lib.db.localFiles().insert(
            LocalFileEntity(
                id = "score", title = "Score", titleIsExplicit = true, origin = Origin.LOCAL_FILE, storageMode = StorageMode.MANAGED,
                input = "", sourceUrl = null, location = "library/unsorted/score.pdf", folderId = null, sizeBytes = 10,
                mimeType = "application/pdf", thumbnailPath = null, addedAt = 0, status = IngestStatus.READY, progress = null,
                error = null, kind = FileKind.PDF,
            ),
        )
        versions = LocalVersions(
            lib.db.versions(), lib.storage, ink,
            hashes = { hashCalls++; "hash-of-$it" }, deviceName = { "Pixel Fold" }, clock = { now++ },
        )
    }

    @After fun tearDown() = lib.close()

    @Test fun `saving stores the ink layer and a row on top of the parent`() = runBlocking {
        val first = versions.save("score", null, InkLayer(mapOf(0 to listOf("a"))), "Rehearsal")
        val second = versions.save("score", VersionRef.Local(first), InkLayer(mapOf(1 to listOf("b"))), null)

        val rows = lib.db.versions().versionsOf("score")
        assertEquals(listOf(first, second), rows.map { it.id })
        assertEquals(listOf(null, first), rows.map { it.parentId })
        assertEquals(listOf("Rehearsal", null), rows.map { it.name })
        assertEquals("Pixel Fold", rows[0].deviceName)
        assertEquals("PDF_INK", rows[0].kind)
        assertEquals("versions/$second.ink", rows[1].payloadPath)
        assertEquals(InkLayer(mapOf(1 to listOf("b"))), ink.load(lib.storage.resolve(rows[1].payloadPath)))
    }

    @Test fun `a note's versions hold its whole text in a Markdown file`() = runBlocking {
        val first = versions.notes.save("score", null, "# Todo\n- milk", " Shopping ")
        val second = versions.notes.save("score", VersionRef.Local(first), "# Todo\n- milk\n- eggs", null)

        val rows = lib.db.versions().versionsOf("score")
        assertEquals(listOf("MARKDOWN_TEXT", "MARKDOWN_TEXT"), rows.map { it.kind })
        assertEquals(listOf(null, first), rows.map { it.parentId })
        assertEquals("Shopping", rows[0].name)
        assertEquals("versions/$second.md", rows[1].payloadPath)
        val nodes = versions.notes.observe("score").first()
        assertEquals("# Todo\n- milk\n- eggs", versions.notes.read(nodes.single { it.id == second }))
        assertEquals(lib.storage.resolve("versions/$second.md"), versions.notes.file(nodes.single { it.id == second }))
    }

    @Test fun `every version gets its own random id`() = runBlocking {
        val a = versions.save("score", null, InkLayer(mapOf(0 to listOf("a"))), null)
        val b = versions.save("score", null, InkLayer(mapOf(0 to listOf("a"))), null)
        assertNotEquals(a, b)
        UUID.fromString(a); UUID.fromString(b) // both parse as UUIDs
        Unit
    }

    @Test fun `a version on top of another device's version records the remote parent only`() = runBlocking {
        val id = versions.save("score", VersionRef.Remote("peer-1", "v-remote"), InkLayer(mapOf(0 to listOf("a"))), null)
        val row = lib.db.versions().version(id)!!
        assertNull(row.parentId)
        assertEquals("peer-1", row.parentPeerId)
        assertEquals("v-remote", row.parentVersionId)
        val node = versions.observe("score").first().single()
        assertEquals(VersionRef.Remote("peer-1", "v-remote"), node.parent)
    }

    @Test fun `a version can't have both a local and a remote parent`() {
        val e = runCatching {
            FileVersionEntity("v", "score", "p", "peer", "pv", "PDF_INK", null, "d", 0, "versions/v.ink")
        }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        val half = runCatching {
            FileVersionEntity("v", "score", null, "peer", null, "PDF_INK", null, "d", 0, "versions/v.ink")
        }.exceptionOrNull()
        assertTrue(half is IllegalArgumentException)
    }

    @Test fun `observe lists this device's versions as available local nodes`() = runBlocking {
        val id = versions.save("score", null, InkLayer(mapOf(0 to listOf("a"))), "Gig")
        val node = versions.observe("score").first().single()
        assertEquals(VersionNode(id, null, "Gig", "Pixel Fold", node.createdAt, available = true, local = true), node)
        assertEquals(lib.storage.resolve("versions/$id.ink"), versions.layerFile(node))
    }

    @Test fun `the original's content hash is recorded once, on the first save`() = runBlocking {
        versions.save("score", null, InkLayer(mapOf(0 to listOf("a"))), null)
        versions.save("score", null, InkLayer(mapOf(0 to listOf("b"))), null)
        assertEquals("hash-of-score", lib.db.versions().hashOf("score"))
        assertEquals(1, hashCalls)
    }

    @Test fun `a failed hash doesn't stop the save`() = runBlocking {
        val failing = LocalVersions(
            lib.db.versions(), lib.storage, ink, hashes = { throw java.io.IOException("gone") }, deviceName = { "d" }, clock = { 5 },
        )
        failing.save("score", null, InkLayer(mapOf(0 to listOf("a"))), null)
        assertEquals(1, lib.db.versions().versionsOf("score").size)
        assertNull(lib.db.versions().hashOf("score"))
    }

    @Test fun `version counts per file`() = runBlocking {
        versions.save("score", null, InkLayer(mapOf(0 to listOf("a"))), null)
        versions.save("score", null, InkLayer(mapOf(0 to listOf("b"))), null)
        assertEquals(mapOf("score" to 2), versions.counts().first())
    }

    @Test fun `erasing a saved stroke writes only the new layer, the ancestor's file is untouched`() = runBlocking {
        val first = versions.save("score", null, InkLayer(mapOf(0 to listOf("a", "b"))), null)
        val firstFile = lib.storage.resolve("versions/$first.ink")
        val before = firstFile.readText()
        val stamp = firstFile.lastModified()
        val second = versions.save("score", VersionRef.Local(first), InkLayer(erased = mapOf(0 to listOf(StrokeRef(first, 1)))), null)
        assertEquals(before, firstFile.readText())
        assertEquals(stamp, firstFile.lastModified())
        assertEquals(mapOf(0 to listOf(StrokeRef(first, 1))), ink.load(lib.storage.resolve("versions/$second.ink")).erased)
    }

    @Test fun `a layer whose row can't be written is removed again`() = runBlocking {
        val e = runCatching { versions.save("no-such-file", null, InkLayer(mapOf(0 to listOf("a"))), null) }.exceptionOrNull()
        assertTrue(e != null)
        assertTrue(File(lib.storage.root, "versions").listFiles().orEmpty().isEmpty())
    }
}
