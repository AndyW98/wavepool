package app.stillwater.testing

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.data.local.IngestScheduler
import app.stillwater.data.local.LocalLibrary
import app.stillwater.data.local.RoomIngestIndex
import app.stillwater.ingest.Acquired
import app.stillwater.ingest.AcquireJob
import app.stillwater.ingest.IngestPipeline
import app.stillwater.ingest.IngestRequest
import app.stillwater.ingest.FileProber
import app.stillwater.ingest.MediaAcquirer
import app.stillwater.ingest.TextProber
import app.stillwater.ingest.ProbeResult
import app.stillwater.storage.LibraryStorage
import java.io.File

/**
 * In-memory Room + real LocalLibrary/pipeline, with an acquirer that writes [payload] instead of
 * downloading. Inputs ending in `.pdf` / `.txt` arrive as a PDF / plain text file, anything else
 * as an mp4. For Robolectric tests.
 */
class TestLibrary(root: File, private val payload: ByteArray = ByteArray(1024) { it.toByte() }) {
    val db: StillwaterDatabase = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java,
    ).allowMainThreadQueries().build()
    val storage = LibraryStorage(root)

    private val acquirer = object : MediaAcquirer {
        override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
            val (mime, ext) = when (job.input.substringAfterLast('.').lowercase()) {
                "pdf" -> "application/pdf" to "pdf"
                "txt" -> "text/plain" to "txt"
                "m4a" -> "audio/mp4" to "m4a"
                else -> "video/mp4" to "mp4"
            }
            if (job.storageMode == StorageMode.REFERENCE) {
                return Acquired(MediaLocation.Reference(job.input), payload.size.toLong(), mime, null)
            }
            storage.tempFile(job.videoId).writeBytes(payload)
            return Acquired(MediaLocation.Managed(storage.commitTemp(job.videoId, job.folderId, ext)), payload.size.toLong(), mime, null)
        }
    }
    val prober = object : FileProber {
        override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult {
            thumbnailOut.writeBytes(byteArrayOf(1, 2, 3))
            return ProbeResult(60_000, 1280, 720, null, "video/mp4", wroteThumbnail = true, kind = FileKind.VIDEO)
        }
    }

    /** Page count the fake PDF prober reports (change it to see a re-probe). */
    var pdfPageCount = 12
    val pdfProber = object : FileProber {
        override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult {
            thumbnailOut.writeBytes(byteArrayOf(4, 5, 6))
            return ProbeResult(null, null, null, null, "application/pdf", wroteThumbnail = true, kind = FileKind.PDF, pageCount = pdfPageCount)
        }
    }
    val probers: Map<FileKind, FileProber> = mapOf(FileKind.VIDEO to prober, FileKind.PDF to pdfProber, FileKind.MARKDOWN to TextProber(), FileKind.OTHER to TextProber(FileKind.OTHER))
    val pipeline = IngestPipeline(
        RoomIngestIndex(db), storage,
        mapOf(Origin.REMOTE_LINK to acquirer, Origin.LOCAL_FILE to acquirer), probers,
    )
    val library = LocalLibrary(db, storage, pipeline, object : IngestScheduler {
        override fun enqueue(videoId: String, needsNetwork: Boolean) {}
        override fun cancel(videoId: String) {}
    }, probers)

    /** Submit + process synchronously. */
    suspend fun add(request: IngestRequest): String = library.ingest(request).also { pipeline.process(it) }

    fun close() = db.close()
}
