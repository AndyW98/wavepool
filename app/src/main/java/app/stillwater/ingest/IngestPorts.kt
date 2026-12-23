package app.stillwater.ingest

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import java.io.File
import java.io.IOException

/** A row as first written by the pipeline, before any bytes are acquired. */
data class PendingVideo(
    val id: String,
    val title: String,
    val titleIsExplicit: Boolean,
    val origin: Origin,
    val storageMode: StorageMode,
    val input: String,
    val sourceUrl: String?,
    val folderId: Long?,
    val addedAt: Long,
    val quality: String? = null,
    /** The kind the row starts out as (a peer download's known kind); null = VIDEO. */
    val kind: FileKind? = null,
    /** A restored PDF's reading position. */
    val lastPage: Int = 0,
    /** The page a link was found on; sent as its `Referer`. */
    val pageUrl: String? = null,
)

data class IngestResult(
    val title: String,
    val location: MediaLocation,
    val sourceUrl: String?,
    val durationMs: Long?,
    val sizeBytes: Long?,
    val mimeType: String?,
    val width: Int?,
    val height: Int?,
    val thumbnailPath: String?,
    val pageUrl: String? = null,
    /** What the file turned out to be; decides which details row is written. */
    val kind: FileKind,
    /** PDFs only. */
    val pageCount: Int?,
)

/** The persistence port the pipeline writes through (implemented by the Room index). */
interface IngestIndex {
    suspend fun insertPending(video: PendingVideo)
    suspend fun loadPending(id: String): PendingVideo?
    suspend fun setStatus(id: String, status: IngestStatus, progress: Float? = null)
    suspend fun markReady(id: String, result: IngestResult)
    suspend fun markFailed(id: String, message: String)
    suspend fun status(id: String): IngestStatus?
}

data class AcquireJob(
    val videoId: String,
    val input: String,
    val storageMode: StorageMode,
    val folderId: Long?,
    val quality: String? = null,
    /** Subtitle languages to fetch when the source offers them. */
    val subtitleLangs: List<String> = emptyList(),
    /** The kind the source already told us (a peer's file); used when the response's type says nothing. */
    val expectedKind: FileKind? = null,
    /** The page [input] was found on, sent as `Referer`; null when it was pasted. */
    val referer: String? = null,
)

data class Acquired(
    val location: MediaLocation,
    val sizeBytes: Long?,
    val mimeType: String?,
    /** Title discovered while acquiring (page title, file display name). */
    val titleHint: String?,
    /** The URL the bytes actually came from, when it differs from the input. */
    val resolvedUrl: String? = null,
    /** True if the acquirer already wrote the thumbnail (e.g. the site's own artwork). */
    val wroteThumbnail: Boolean = false,
    /** Canonical page URL, for duplicate detection. */
    val pageUrl: String? = null,
    /** The file's own name with its extension (picker display name, Content-Disposition), if known. */
    val fileName: String? = null,
)

/** Turns an ingest input into bytes the library can play. One implementation per [Origin]. */
interface MediaAcquirer {
    suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired
}

data class ProbeResult(
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    val embeddedTitle: String?,
    val mimeType: String?,
    /** True if a thumbnail was written to the requested file. */
    val wroteThumbnail: Boolean,
    val kind: FileKind,
    /** PDFs only. */
    val pageCount: Int? = null,
)

/**
 * Cheap metadata extraction for one [FileKind] (headers, a page count, one frame or page for the
 * thumbnail; never a transcode). The pipeline picks the prober by the acquired file's kind.
 *
 * Probing is best-effort: other errors still leave a READY row. Throw [UnreadableFileException]
 * when the file can't be used at all, so the item fails instead.
 */
interface FileProber {
    suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult
}

/** A prober's verdict that the file is unusable (e.g. a corrupt or encrypted PDF): the ingest fails. */
class UnreadableFileException(message: String, cause: Throwable? = null) : IOException(message, cause)
