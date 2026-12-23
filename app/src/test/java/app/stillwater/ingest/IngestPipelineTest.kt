package app.stillwater.ingest

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class IngestPipelineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val index = FakeIngestIndex()
    private val storage by lazy { LibraryStorage(tmp.root) }
    private val seen = mutableListOf<Pair<Origin, AcquireJob>>()

    /** Acquirer that "downloads" by writing bytes into managed storage, like the real ones. */
    private fun fakeAcquirer(origin: Origin, titleHint: String? = null, fail: Exception? = null) =
        object : MediaAcquirer {
            override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
                seen += origin to job
                onProgress(0.5f)
                if (job.storageMode == StorageMode.REFERENCE) {
                    return Acquired(MediaLocation.Reference(job.input), 10, "video/mp4", titleHint)
                }
                storage.tempFile(job.videoId).writeBytes(ByteArray(10))
                val rel = storage.commitTemp(job.videoId, job.folderId, "mp4")
                fail?.let { throw it }
                return Acquired(MediaLocation.Managed(rel), 10, "video/mp4", titleHint)
            }
        }

    private val prober = object : FileProber {
        override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult {
            thumbnailOut.writeBytes(byteArrayOf(1))
            return ProbeResult(65_000, 1920, 1080, "Lavf58.76.100", "video/mp4", wroteThumbnail = true, kind = FileKind.VIDEO)
        }
    }

    private val pdfProbes = mutableListOf<MediaLocation>()
    private val pdfProber = object : FileProber {
        override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult {
            pdfProbes += location
            thumbnailOut.writeBytes(byteArrayOf(2))
            return ProbeResult(null, null, null, null, "application/pdf", wroteThumbnail = true, kind = FileKind.PDF, pageCount = 12)
        }
    }

    private fun pipeline(
        link: MediaAcquirer = fakeAcquirer(Origin.REMOTE_LINK),
        file: MediaAcquirer = fakeAcquirer(Origin.LOCAL_FILE),
        probe: FileProber = prober,
        pdf: FileProber = pdfProber,
    ): IngestPipeline {
        var n = 0
        return IngestPipeline(
            index, storage, mapOf(Origin.REMOTE_LINK to link, Origin.LOCAL_FILE to file),
            mapOf(FileKind.VIDEO to probe, FileKind.PDF to pdf, FileKind.MARKDOWN to TextProber(), FileKind.OTHER to TextProber(FileKind.OTHER)),
            clock = { 1234L }, newId = { "id${++n}" },
        )
    }

    /** Acquirer that writes a managed file of the given type, like the real ones. */
    private fun typedAcquirer(mime: String?, ext: String) = object : MediaAcquirer {
        override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
            storage.tempFile(job.videoId).writeBytes(ByteArray(10))
            return Acquired(MediaLocation.Managed(storage.commitTemp(job.videoId, job.folderId, ext)), 10, mime, null)
        }
    }

    @Test fun `an acquired PDF runs the PDF prober and is stored with its kind and page count`() = runTest {
        val p = pipeline(link = typedAcquirer("application/pdf", "pdf"))
        val id = p.submit(IngestRequest.Link("https://h/papers/score.pdf"))
        p.process(id)
        assertEquals(IngestStatus.READY, index.status[id])
        val r = index.ready[id]!!
        assertEquals(FileKind.PDF, r.kind)
        assertEquals(12, r.pageCount)
        assertEquals("thumbnails/$id.jpg", r.thumbnailPath)
        assertEquals("application/pdf", r.mimeType)
        assertNull(r.durationMs)
        assertEquals(listOf(r.location), pdfProbes)
    }

    @Test fun `a generic MIME type falls back to the file name to pick the kind`() = runTest {
        val p = pipeline(link = typedAcquirer("application/octet-stream", "pdf"))
        val id = p.submit(IngestRequest.Link("https://h/download?id=3"))
        p.process(id)
        assertEquals(FileKind.PDF, index.ready[id]!!.kind)
    }

    @Test fun `a linked file with a generic type is recognised by its own name`() = runTest {
        val picked = object : MediaAcquirer {
            override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit) =
                Acquired(MediaLocation.Reference(job.input), 10, "application/octet-stream", "Score", fileName = "Score.pdf")
        }
        val p = pipeline(file = picked)
        val id = p.submit(IngestRequest.File("content://docs/document%3A42", keepInPlace = true))
        p.process(id)
        assertEquals(FileKind.PDF, index.ready[id]!!.kind)
        assertEquals("Score", index.ready[id]!!.title)
    }

    @Test fun `a download from a peer is acquired as the peer's kind, a pasted link isn't`() = runTest {
        val p = pipeline()
        val peer = p.submit(
            IngestRequest.Link("http://10.0.0.2:8765/api/v1/videos/v1/stream", title = "Clip", provenanceUrl = "stillwater-peer://tablet/v1"),
        )
        val pasted = p.submit(IngestRequest.Link("https://h/download"))
        p.process(peer); p.process(pasted)
        assertEquals(FileKind.VIDEO, seen.single { it.second.videoId == peer }.second.expectedKind)
        assertNull(seen.single { it.second.videoId == pasted }.second.expectedKind)
    }

    @Test fun `a peer video downloaded with a generic type ends up a probed video`() = runTest {
        // Like HttpLinkAcquirer: the extension follows the expected kind when the type says nothing.
        val generic = object : MediaAcquirer {
            override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
                storage.tempFile(job.videoId).writeBytes(ByteArray(10))
                val ext = MediaTypes.extensionFor("application/octet-stream", job.input, job.expectedKind)
                return Acquired(MediaLocation.Managed(storage.commitTemp(job.videoId, null, ext)), 10, null, null)
            }
        }
        val p = pipeline(link = generic)
        val id = p.submit(IngestRequest.Link("http://10.0.0.2:8765/api/v1/videos/v1/stream", provenanceUrl = "stillwater-peer://tablet/v1"))
        p.process(id)
        assertEquals(FileKind.VIDEO, index.ready[id]!!.kind)
        assertEquals(65_000L, index.ready[id]!!.durationMs)
    }

    @Test fun `a peer download records the peer's kind and acquires with it`() = runTest {
        val p = pipeline()
        val pdf = p.submit(
            IngestRequest.Link(
                "http://10.0.0.2:8765/api/v1/files/p1/stream", title = "Score",
                provenanceUrl = "stillwater-peer://tablet/p1", expectedKind = FileKind.PDF,
            ),
        )
        val other = p.submit(
            IngestRequest.Link("http://10.0.0.2:8765/api/v1/files/o1/stream", provenanceUrl = "stillwater-peer://tablet/o1", expectedKind = FileKind.OTHER),
        )
        assertEquals(FileKind.PDF, index.pending[pdf]!!.kind)
        assertEquals(FileKind.OTHER, index.pending[other]!!.kind)
        p.process(pdf); p.process(other)
        assertEquals(FileKind.PDF, seen.single { it.second.videoId == pdf }.second.expectedKind)
        assertEquals(FileKind.OTHER, seen.single { it.second.videoId == other }.second.expectedKind)
    }

    @Test fun `a pasted link's kind hint is not used as a peer hint`() = runTest {
        val p = pipeline()
        val id = p.submit(IngestRequest.Link("https://h/download", expectedKind = FileKind.PDF))
        p.process(id)
        assertNull(seen.single { it.second.videoId == id }.second.expectedKind)
    }

    @Test fun `a peer PDF downloaded with a generic type ends up a probed PDF`() = runTest {
        val generic = object : MediaAcquirer {
            override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
                storage.tempFile(job.videoId).writeBytes(ByteArray(10))
                val ext = MediaTypes.extensionFor("application/octet-stream", job.input, job.expectedKind)
                return Acquired(MediaLocation.Managed(storage.commitTemp(job.videoId, null, ext)), 10, null, null)
            }
        }
        val p = pipeline(link = generic)
        val id = p.submit(
            IngestRequest.Link("http://10.0.0.2:8765/api/v1/files/p1/stream", provenanceUrl = "stillwater-peer://tablet/p1", expectedKind = FileKind.PDF),
        )
        p.process(id)
        assertEquals(FileKind.PDF, index.ready[id]!!.kind)
        assertEquals(12, index.ready[id]!!.pageCount)
    }

    @Test fun `any other file type is stored as OTHER without a thumbnail`() = runTest {
        val p = pipeline(link = typedAcquirer("text/plain", "txt"))
        val id = p.submit(IngestRequest.Link("https://h/notes.txt"))
        p.process(id)
        assertEquals(IngestStatus.READY, index.status[id])
        val r = index.ready[id]!!
        assertEquals(FileKind.OTHER, r.kind)
        assertNull(r.thumbnailPath)
        assertNull(r.pageCount)
        assertEquals("text/plain", r.mimeType)
        assertTrue(pdfProbes.isEmpty())
    }

    @Test fun `a PDF that can't be opened fails the item and removes its file`() = runTest {
        val unreadable = object : FileProber {
            override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult =
                throw UnreadableFileException("Can't open this PDF")
        }
        val p = pipeline(link = typedAcquirer("application/pdf", "pdf"), pdf = unreadable)
        val id = p.submit(IngestRequest.Link("https://h/locked.pdf"))
        p.process(id)
        assertEquals(IngestStatus.FAILED, index.status[id])
        assertEquals("Can't open this PDF", index.failed[id])
        assertFalse(File(tmp.root, "library/unsorted/$id.pdf").exists())
        assertFalse(storage.thumbnailFile(id).exists())
    }

    @Test fun `every file kind needs a prober`() {
        val thrown = runCatching {
            IngestPipeline(
                index, storage, mapOf(Origin.REMOTE_LINK to fakeAcquirer(Origin.REMOTE_LINK), Origin.LOCAL_FILE to fakeAcquirer(Origin.LOCAL_FILE)),
                mapOf(FileKind.VIDEO to prober),
            )
        }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }

    @Test fun `link and file requests go through the same pipeline and both end READY`() = runTest {
        val p = pipeline()
        val a = p.submit(IngestRequest.Link("https://example.com/clips/My_Trip.mp4", folderId = 7))
        val b = p.submit(IngestRequest.File("content://docs/42", keepInPlace = false, displayName = "beach.mov"))

        assertEquals(IngestStatus.PENDING, index.status[a])
        assertEquals("My Trip", index.pending[a]!!.title)
        assertEquals("beach", index.pending[b]!!.title)

        p.process(a); p.process(b)

        assertEquals(IngestStatus.READY, index.status[a])
        assertEquals(IngestStatus.READY, index.status[b])
        assertEquals(listOf(Origin.REMOTE_LINK, Origin.LOCAL_FILE), seen.map { it.first })
        val ra = index.ready[a]!!
        assertEquals(FileKind.VIDEO, ra.kind)
        assertEquals("library/f7/id1.mp4", (ra.location as MediaLocation.Managed).relativePath)
        assertEquals(65_000L, ra.durationMs)
        assertEquals("thumbnails/id1.jpg", ra.thumbnailPath)
        assertEquals("https://example.com/clips/My_Trip.mp4", ra.sourceUrl)
        assertNull(index.ready[b]!!.sourceUrl)
        // Junk container title ("Lavf...") must not replace the filename-derived title.
        assertEquals("My Trip", ra.title)
    }

    @Test fun `keep-in-place file is indexed as a reference without copying`() = runTest {
        val p = pipeline()
        val id = p.submit(IngestRequest.File("content://docs/9", keepInPlace = true))
        assertEquals(StorageMode.REFERENCE, index.pending[id]!!.storageMode)
        p.process(id)
        assertEquals(MediaLocation.Reference("content://docs/9"), index.ready[id]!!.location)
        assertFalse(File(tmp.root, "library/unsorted").listFiles().orEmpty().any())
    }

    @Test fun `title priority - explicit beats discovered beats provisional`() = runTest {
        val p = pipeline(link = fakeAcquirer(Origin.REMOTE_LINK, titleHint = "Page Title"))
        val explicit = p.submit(IngestRequest.Link("https://h/v.mp4", title = "From Peer"))
        val discovered = p.submit(IngestRequest.Link("https://h/v.mp4"))
        p.process(explicit); p.process(discovered)
        assertEquals("From Peer", index.ready[explicit]!!.title)
        assertEquals("Page Title", index.ready[discovered]!!.title)
    }

    @Test fun `acquire failure marks FAILED and removes partial files`() = runTest {
        val p = pipeline(link = fakeAcquirer(Origin.REMOTE_LINK, fail = IOException("connection reset")))
        val id = p.submit(IngestRequest.Link("https://h/v.mp4"))
        p.process(id)
        assertEquals(IngestStatus.FAILED, index.status[id])
        assertEquals("connection reset", index.failed[id])
        assertFalse(File(tmp.root, "library/unsorted/$id.mp4").exists())
        assertFalse(storage.tempFile(id).exists())
    }

    @Test fun `probe failure still yields a playable READY row`() = runTest {
        val broken = object : FileProber {
            override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult = throw RuntimeException("bad header")
        }
        val p = pipeline(probe = broken)
        val id = p.submit(IngestRequest.Link("https://h/v.mp4"))
        p.process(id)
        assertEquals(IngestStatus.READY, index.status[id])
        assertNull(index.ready[id]!!.durationMs)
        assertNull(index.ready[id]!!.thumbnailPath)
    }

    @Test fun `non-http links are rejected before anything is written`() = runTest {
        val p = pipeline()
        for (bad in listOf("ftp://h/v.mp4", "javascript:alert(1)", "not a url", "https://")) {
            val thrown = runCatching { p.submit(IngestRequest.Link(bad)) }.exceptionOrNull()
            assertTrue("expected rejection for $bad", thrown is InvalidIngestRequestException)
        }
        assertTrue(index.pending.isEmpty())
    }

    @Test fun `a thumbnail supplied by the acquirer wins over the grabbed frame`() = runTest {
        val siteThumb = object : MediaAcquirer {
            override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
                storage.tempFile(job.videoId).writeBytes(ByteArray(4))
                storage.thumbnailFile(job.videoId).writeText("site-art")
                return Acquired(MediaLocation.Managed(storage.commitTemp(job.videoId, null, "mp4")), 4, "video/mp4", "T", wroteThumbnail = true)
            }
        }
        val p = pipeline(link = siteThumb)
        val id = p.submit(IngestRequest.Link("https://h/watch?v=1", quality = "P720"))
        assertEquals("P720", index.pending[id]!!.quality)
        p.process(id)
        assertEquals("thumbnails/$id.jpg", index.ready[id]!!.thumbnailPath)
        assertEquals("site-art", storage.thumbnailFile(id).readText())
        assertFalse(File(storage.thumbnailFile(id).parentFile, "$id.frame.jpg").exists())
        assertEquals(65_000L, index.ready[id]!!.durationMs) // still probed
    }

    /** Acquirer that writes a partial file and then hangs until cancelled. */
    private val hanging = object : MediaAcquirer {
        override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
            storage.tempFile(job.videoId).writeText("partial")
            kotlinx.coroutines.awaitCancellation()
        }
    }

    @Test fun `cancelling marks the item failed and removes partial data`() = runTest {
        val p = pipeline(link = hanging)
        val id = p.submit(IngestRequest.Link("https://h/v.mp4"))
        val job = launch { p.process(id) }
        testScheduler.advanceUntilIdle()
        job.cancel(); job.join()
        assertEquals(IngestStatus.FAILED, index.status[id])
        assertEquals("Cancelled", index.failed[id])
        assertFalse(storage.tempFile(id).exists())
    }

    @Test fun `pausing keeps partial data and does not mark failed`() = runTest {
        val p = pipeline(link = hanging)
        val id = p.submit(IngestRequest.Link("https://h/v.mp4"))
        val job = launch { p.process(id) }
        testScheduler.advanceUntilIdle()
        index.setStatus(id, IngestStatus.PAUSED, 0.4f)
        job.cancel(); job.join()
        assertEquals(IngestStatus.PAUSED, index.status[id])
        assertTrue(storage.tempFile(id).exists())
        // A paused item isn't processed until resumed.
        p.process(id)
        assertEquals(IngestStatus.PAUSED, index.status[id])
    }

    @Test fun `title heuristics never throw on odd urls`() {
        assertEquals("100% real", TitleHeuristics.fromUrl("https://h/100%_real.mp4"))
        assertEquals("My Clip", TitleHeuristics.fromUrl("https://h/My%20Clip.mp4?x=1"))
        assertEquals("a+b", TitleHeuristics.fromUrl("https://h/a+b.webm"))
        assertEquals("h", TitleHeuristics.fromUrl("https://h/"))
    }

    @Test fun `progress is reported while acquiring`() = runTest {
        val p = pipeline()
        val id = p.submit(IngestRequest.Link("https://h/v.mp4"))
        p.process(id)
        assertTrue(index.progress[id]!!.contains(0.5f))
    }
}
