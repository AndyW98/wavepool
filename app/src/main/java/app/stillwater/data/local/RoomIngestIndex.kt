package app.stillwater.data.local

import androidx.room.withTransaction
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.data.db.DetailsDao
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.data.db.PdfDetailsEntity
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.data.db.VideoDetailsEntity
import app.stillwater.ingest.IngestIndex
import app.stillwater.ingest.IngestResult
import app.stillwater.ingest.PendingVideo

/** Room-backed implementation of the ingestion pipeline's persistence port. */
class RoomIngestIndex(private val db: StillwaterDatabase) : IngestIndex {
    private val files = db.localFiles()
    private val details = db.details()

    override suspend fun insertPending(video: PendingVideo) = db.withTransaction {
        files.insert(
            LocalFileEntity(
                id = video.id, title = video.title, titleIsExplicit = video.titleIsExplicit,
                origin = video.origin, storageMode = video.storageMode, input = video.input,
                sourceUrl = video.sourceUrl, location = null, folderId = video.folderId,
                sizeBytes = null, mimeType = null, thumbnailPath = null, addedAt = video.addedAt,
                status = IngestStatus.PENDING, progress = null, error = null, downloadQuality = video.quality,
                kind = video.kind ?: FileKind.VIDEO, pageUrl = video.pageUrl,
            ),
        )
        details.replaceFor(video.id, video.kind ?: FileKind.VIDEO, durationMs = null, width = null, height = null, pageCount = null)
        if (video.lastPage > 0 && video.kind == FileKind.PDF) details.setLastPage(video.id, video.lastPage)
    }

    override suspend fun loadPending(id: String): PendingVideo? = files.get(id)?.file?.let {
        PendingVideo(
            id = it.id, title = it.title, titleIsExplicit = it.titleIsExplicit, origin = it.origin,
            storageMode = it.storageMode, input = it.input, sourceUrl = it.sourceUrl,
            folderId = it.folderId, addedAt = it.addedAt, quality = it.downloadQuality, kind = it.kind, pageUrl = it.pageUrl,
        )
    }

    override suspend fun setStatus(id: String, status: IngestStatus, progress: Float?) =
        files.setStatus(id, status, progress)

    override suspend fun markReady(id: String, result: IngestResult) = db.withTransaction {
        val updated = files.markReady(
            id = id, title = result.title, location = result.location.encode(), sourceUrl = result.sourceUrl,
            sizeBytes = result.sizeBytes, mimeType = result.mimeType, thumbnailPath = result.thumbnailPath, pageUrl = result.pageUrl,
            kind = result.kind,
        )
        // Deleted while ingesting: nothing to attach details to (the FK would reject them).
        if (updated > 0) details.replaceFor(id, result.kind, result.durationMs, result.width, result.height, result.pageCount)
    }

    override suspend fun markFailed(id: String, message: String) = files.markFailed(id, message)

    override suspend fun status(id: String): IngestStatus? = files.get(id)?.file?.status
}

/**
 * Leaves [id] with exactly the details row its [kind] has (every row starts out as a video).
 * A PDF keeps the page it was left on when it is re-probed. Call inside a transaction.
 */
internal suspend fun DetailsDao.replaceFor(
    id: String, kind: FileKind, durationMs: Long?, width: Int?, height: Int?, pageCount: Int?,
) {
    when (kind) {
        FileKind.VIDEO -> { deletePdf(id); upsertVideo(VideoDetailsEntity(id, durationMs, width, height)) }
        FileKind.PDF -> { deleteVideo(id); upsertPdf(PdfDetailsEntity(id, pageCount, lastPage = pdf(id)?.lastPage ?: 0)) }
        FileKind.MARKDOWN, FileKind.OTHER -> { deleteVideo(id); deletePdf(id) }
    }
}

fun MediaLocation.encode(): String = when (this) {
    is MediaLocation.Managed -> relativePath
    is MediaLocation.Reference -> uri
}
