package app.stillwater.source

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Provenance
import app.stillwater.data.local.FolderFilter
import app.stillwater.data.local.FolderOverview
import kotlinx.coroutines.flow.Flow

/**
 * Identifies one library the UI can browse. "This device" is always present; each configured
 * peer is another. A future server source would add a variant here (deliberately not built yet).
 */
sealed interface SourceId {
    data object ThisDevice : SourceId
    data class Peer(val peerId: String) : SourceId
}

/** Grid/list summary of a file (video, PDF or other). Each source only ever emits its own items. */
data class FileCard(
    val sourceId: SourceId,
    val id: String,
    val title: String,
    val kind: FileKind,
    /** Null for non-video files. */
    val durationMs: Long?,
    /** Anything Coil can load: a File for local thumbnails, a URL string for remote ones. */
    val thumbnail: Any?,
    val sizeBytes: Long? = null,
    val status: IngestStatus = IngestStatus.READY,
    val progress: Float? = null,
    val error: String? = null,
    val addedAt: Long? = null,
    /** Playback progress 0..1 (null = not started); 1 when watched. */
    val watchFraction: Float? = null,
    val watched: Boolean = false,
    /** When it was last played, for "Continue watching" ordering. */
    val lastPlayedAt: Long? = null,
    /** True when there's a position worth resuming from. */
    val resumable: Boolean = false,
    /** Local only (for now). */
    val favorite: Boolean = false,
    /** What it's for (#65); local only, null until asked. */
    val role: app.stillwater.core.model.ContentRole? = null,
    /** PDFs only; null when unknown or not a PDF. */
    val pageCount: Int? = null,
    /** Lower-case extension of the stored file, null when unknown. */
    val extension: String? = null,
    /** Saved versions (e.g. a PDF's ink); local only for now. */
    val versionCount: Int = 0,
)

data class FileDetail(
    val card: FileCard,
    val provenance: Provenance,
    val folderId: Long?,
    val folderName: String?,
    val sourceUrl: String?,
    val addedAt: Long?,
    val width: Int?,
    val height: Int?,
    val mimeType: String?,
    /** Local only: whether the library owns the bytes or references a user file. */
    val isReference: Boolean = false,
)

/** What opening a file means, by kind and by where it lives. */
sealed interface OpenTarget {
    /** What the player needs. Same shape for file://, content:// and peer http:// URLs. */
    data class Video(
        val uri: String,
        val mimeType: String?,
        val title: String,
        /** Sidecar subtitles: language code → URI (file:// locally, http:// from a peer). */
        val subtitles: Map<String, String> = emptyMap(),
    ) : OpenTarget

    /** [uri] is file:// or content:// locally, http:// for a peer. */
    data class Pdf(val uri: String, val title: String, val lastPage: Int, val isRemote: Boolean) : OpenTarget

    /**
     * A Markdown note. [uri] is read into memory (file://, content://, or a peer's http://). [shareUri] lets another
     * app open this device's file ("Open with another app"); null for a peer's note, which is never copied here.
     */
    data class Markdown(val uri: String, val title: String, val isRemote: Boolean, val shareUri: String?) : OpenTarget

    /** Handed to another app. */
    data class External(val uri: String, val mimeType: String?, val title: String) : OpenTarget

    /** Nothing to open: the file can only be downloaded (a peer's OTHER file). */
    data object DownloadOnly : OpenTarget
}

/**
 * The seam between UI and where a library lives. Local and remote sources share this
 * contract; only the backing URL scheme of [open] differs. Remote sources are read-only.
 */
interface LibrarySource {
    val id: SourceId
    val provenance: Provenance
    val readOnly: Boolean

    fun folders(): Flow<FolderOverview>
    fun files(filter: FolderFilter, query: String): Flow<List<FileCard>>
    fun file(id: String): Flow<FileDetail?>
    suspend fun open(id: String): OpenTarget?

    /** How another app can open this file ("Open with"): only this device's files; null for a peer's. */
    suspend fun shareTarget(id: String): OpenTarget.External? = null

    /**
     * What explicitly downloading [id] to this device submits to the ingest pipeline, or null
     * when it can't be downloaded from here (this device's own files, an offline peer).
     */
    suspend fun downloadRequest(id: String): app.stillwater.ingest.IngestRequest.Link? = null
}

/** Lower-case extension of the last path segment (no dot), or null when it has none. */
internal fun fileExtension(name: String): String? {
    val last = name.substringAfterLast('/')
    val ext = last.substringAfterLast('.', "")
    return ext.lowercase().takeIf { it.isNotEmpty() && it.length <= 8 && it.all { c -> c.isLetterOrDigit() } }
}
