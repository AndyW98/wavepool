package app.stillwater.data.local

import androidx.room.withTransaction
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.FolderEntity
import app.stillwater.data.db.FileTagEntity
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.data.db.LocalFileWithDetails
import app.stillwater.data.db.TagEntity
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.ingest.IngestPipeline
import app.stillwater.ingest.IngestRequest
import app.stillwater.ingest.FileProber
import app.stillwater.storage.LibraryStorage
import app.stillwater.versions.FileLinkEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.io.File

/** A file in THIS device's library. Never used for content that lives on a peer. */
data class LocalFile(
    val id: String,
    val title: String,
    val origin: Origin,
    val storageMode: StorageMode,
    val sourceUrl: String?,
    val location: MediaLocation?,
    val folderId: Long?,
    val sizeBytes: Long?,
    val mimeType: String?,
    val thumbnailPath: String?,
    val addedAt: Long,
    val status: IngestStatus,
    val progress: Float?,
    val error: String?,
    val favorite: Boolean = false,
    val kind: FileKind = FileKind.VIDEO,
    /** Video facts; null for other kinds (and for a video whose details row is missing). */
    val video: VideoInfo? = null,
    /** PDF facts; null for other kinds. */
    val pdf: PdfInfo? = null,
    /** What it's for (#65); null until asked. */
    val role: app.stillwater.core.model.ContentRole? = null,
    /** When it was moved to the Trash (#18); null when it isn't there. */
    val trashedAt: Long? = null,
)

data class VideoInfo(val durationMs: Long?, val width: Int?, val height: Int?)
data class PdfInfo(val pageCount: Int?, val lastPage: Int)

sealed interface FolderFilter {
    data object All : FolderFilter
    data object Unsorted : FolderFilter
    data class InFolder(val id: Long) : FolderFilter
    /** This device only. */
    data object Favorites : FolderFilter
    /** This device only. */
    data class Tagged(val tagId: Long) : FolderFilter
}

data class TagSummary(val id: Long, val name: String, val videoCount: Int)

data class StorageReport(
    val libraryBytes: Long,
    val thumbnailBytes: Long,
    val freeBytes: Long,
    val totalBytes: Long,
    val byFolder: List<Pair<String, Long>>,
    val largest: List<LocalFile>,
    val watchedBytes: Long,
    val watchedCount: Int,
    val failedCount: Int,
    val linkedCount: Int,
)

data class FolderSummary(val id: Long, val name: String, val videoCount: Int)
data class FolderOverview(val total: Int, val unsorted: Int, val folders: List<FolderSummary>)

class FolderNameException(message: String) : IllegalArgumentException(message)

interface IngestScheduler {
    /** [needsNetwork]: true for downloads (subject to the Wi-Fi-only setting), false for local copies. */
    fun enqueue(videoId: String, needsNetwork: Boolean = true)
    fun cancel(videoId: String)
}

/**
 * Facade over this device's library: ingest entry point, browsing/search over the Room index,
 * and folder organization (DB is the source of truth; managed files are moved to follow it).
 */
class LocalLibrary(
    private val db: StillwaterDatabase,
    private val storage: LibraryStorage,
    private val pipeline: IngestPipeline,
    private val scheduler: IngestScheduler,
    private val probers: Map<FileKind, FileProber>,
    /** Called when the last row referencing a user-owned content URI is deleted. */
    private val releaseReference: (String) -> Unit = {},
    /** Extra cleanup when a video is deleted (e.g. its saved playback position). */
    private val onVideoDeleted: suspend (String) -> Unit = {},
) {
    private val videos = db.localFiles()
    private val folders = db.folders()

    // ---- ingest ----

    /** Single entry point for both link paste and file pick. Returns the new video id. */
    suspend fun ingest(request: IngestRequest, link: FileLinkTo? = null): String {
        val id = if (link == null) pipeline.submit(request) else db.withTransaction {
            pipeline.submit(request).also { db.versions().link(FileLinkEntity(it, link.toId, link.relation)) }
        }
        scheduler.enqueue(id, needsNetwork = request is IngestRequest.Link)
        return id
    }

    /** Admits a recovered take once, even if the recorder restarts before clearing its recovery files. */
    internal suspend fun ingestTake(id: String, request: IngestRequest.File, link: FileLinkTo?): Boolean {
        val added = db.withTransaction {
            if (videos.get(id) != null) return@withTransaction false
            pipeline.submit(request, fixedId = id)
            link?.let { db.versions().link(FileLinkEntity(id, it.toId, it.relation)) }
            true
        }
        if (added) scheduler.enqueue(id, needsNetwork = false)
        return added
    }

    /**
     * Adds an isolated [encoded] part of [recordingId]: a copy in the recording's folder, titled
     * "recording title — label", linked `part_of` the recording. Returns the new file id.
     *
     * Takes ownership of [encoded]: it is moved into the recording staging area (the same one the take
     * recorder uses) because the copy into the library happens later, in the ingest job; the pipeline deletes
     * the staged file once the managed copy exists. The caller may therefore delete its own work folder.
     */
    suspend fun addPart(recordingId: String, encoded: File, label: String): String {
        val recording = videos.get(recordingId)?.file ?: throw IllegalArgumentException("No such recording: $recordingId")
        val staged = storage.newRecordingInput()
        if (!encoded.renameTo(staged)) {
            encoded.copyTo(staged, overwrite = true)
            encoded.delete()
        }
        return ingest(
            IngestRequest.File(
                staged.toURI().toString(), keepInPlace = false, folderId = recording.folderId,
                title = "${recording.title} \u2014 $label", expectedKind = FileKind.VIDEO,
            ),
            FileLinkTo(recordingId, "part_of"),
        )
    }

    /**
     * Adds a transcript of [recordingId]: [markdown] as a note titled [title] in the recording's folder, linked
     * `transcript_of` the recording. Returns the new file id. The note is staged like a part and copied into the
     * library by the ingest job.
     */
    suspend fun addTranscript(recordingId: String, markdown: String, title: String): String {
        val recording = videos.get(recordingId)?.file ?: throw IllegalArgumentException("No such recording: $recordingId")
        val staged = storage.newNoteInput("transcript")
        staged.writeText(markdown)
        return ingest(
            IngestRequest.File(
                staged.toURI().toString(), keepInPlace = false, folderId = recording.folderId,
                title = title, expectedKind = FileKind.MARKDOWN,
            ),
            FileLinkTo(recordingId, "transcript_of"),
        )
    }

    /**
     * Adds a Markdown note with [markdown] as its text, titled [title], in [folderId] (null = Unsorted). It goes through
     * the ingest pipeline like any other file: staged, then copied into the library by the ingest job. Returns its id.
     */
    suspend fun addNote(title: String, markdown: String, folderId: Long?): String {
        val clean = title.trim()
        require(clean.isNotEmpty()) { "Title can't be empty" }
        if (folderId != null) requireNotNull(folders.get(folderId)) { "Folder no longer exists" }
        val staged = storage.newNoteInput("note")
        staged.writeText(markdown)
        return ingest(
            IngestRequest.File(
                staged.toURI().toString(), keepInPlace = false, folderId = folderId, title = clean, expectedKind = FileKind.MARKDOWN,
            ),
        )
    }

    /**
     * Adds a copy of [staged], a file the caller has just written to [LibraryStorage.newSharedInput] (a copy out of an
     * assistant sandbox, #19), in [folderId] (null = Unsorted). It goes through the ingest pipeline like a shared
     * file: [displayName] decides its kind and title, and the staged file is removed once the library has its copy.
     * Returns the new file's id.
     */
    suspend fun addStagedCopy(staged: File, displayName: String, folderId: Long?): String {
        if (folderId != null) requireNotNull(folders.get(folderId)) { "Folder no longer exists" }
        return ingest(IngestRequest.File(staged.toURI().toString(), keepInPlace = false, folderId = folderId, displayName = displayName))
    }

    /** Marks what the files are for (#65); null clears it. Nothing about the files themselves changes. */
    suspend fun setRole(ids: List<String>, role: app.stillwater.core.model.ContentRole?) {
        if (ids.isNotEmpty()) db.localFiles().setRole(ids, role)
    }

    private suspend fun schedule(id: String) {
        val v = videos.get(id)?.file ?: return
        scheduler.enqueue(id, needsNetwork = v.origin == Origin.REMOTE_LINK)
    }

    suspend fun retry(id: String) {
        val v = videos.get(id)?.file ?: return
        if (v.status == IngestStatus.FAILED) {
            videos.setStatus(id, IngestStatus.PENDING, null)
            schedule(id)
        }
    }

    /** The download queue: everything not yet ready, oldest first. */
    fun downloads(): Flow<List<LocalFile>> = videos.observeNotReady().map { l -> l.map { it.toDomain() } }

    /** Stops an in-progress or queued item, keeping any partial download. */
    suspend fun pause(id: String) {
        val v = videos.get(id)?.file ?: return
        if (v.status == IngestStatus.READY || v.status == IngestStatus.FAILED) return
        videos.setStatus(id, IngestStatus.PAUSED, v.progress)
        scheduler.cancel(id)
    }

    suspend fun resume(id: String) {
        val v = videos.get(id)?.file ?: return
        if (v.status != IngestStatus.PAUSED) return
        videos.setStatus(id, IngestStatus.PENDING, v.progress)
        schedule(id)
    }

    suspend fun retryAllFailed() = videos.failedIds().forEach { retry(it) }
    suspend fun clearFailed() = videos.failedIds().forEach { deleteVideo(it) }

    /** Re-queues rows left unfinished by process death (WorkManager normally resumes them itself). */
    suspend fun resumeUnfinished() = videos.unfinished().forEach { schedule(it.file.id) }

    // ---- browse ----

    fun videos(filter: FolderFilter, query: String = ""): Flow<List<LocalFile>> {
        val q = escapeLike(query.trim())
        val rows = when (filter) {
            FolderFilter.All -> videos.observeList(true, null, q)
            FolderFilter.Unsorted -> videos.observeList(false, null, q)
            is FolderFilter.InFolder -> videos.observeList(false, filter.id, q)
            FolderFilter.Favorites -> videos.observeFavorites(q)
            is FolderFilter.Tagged -> videos.observeTagged(filter.tagId, q)
        }
        return rows.map { list -> list.map { it.toDomain() } }
    }

    // ---- tags ----

    fun tags(): Flow<List<TagSummary>> = db.tags().observeWithCounts().map { l -> l.map { TagSummary(it.id, it.name, it.videoCount) } }
    fun tagsFor(videoId: String): Flow<List<String>> = db.tags().observeForFile(videoId).map { l -> l.map { it.name } }

    /** Ids for [names], creating tags that don't exist yet (names are trimmed, matched ignoring case). */
    private suspend fun tagIds(names: Collection<String>): List<Long> = names
        .map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        .map { n -> db.tags().byName(n)?.id ?: db.tags().insert(TagEntity(name = n.take(40))) }

    suspend fun setTags(videoId: String, names: Collection<String>) = db.tags().replaceForFile(videoId, tagIds(names))

    suspend fun addTag(videoIds: Collection<String>, name: String) {
        val id = tagIds(listOf(name)).singleOrNull() ?: return
        db.tags().link(videoIds.map { FileTagEntity(it, id) })
    }

    /** Removes the tag named [name] (ignoring case) from a file; false when the tag doesn't exist. */
    suspend fun removeTag(videoId: String, name: String): Boolean {
        val tag = db.tags().byName(name.trim().replace(Regex("\\s+"), " ")) ?: return false
        db.tags().unlink(videoId, tag.id)
        return true
    }

    suspend fun renameTag(id: Long, name: String) { name.trim().takeIf { it.isNotEmpty() }?.let { db.tags().rename(id, it) } }
    suspend fun deleteTag(id: Long) = db.tags().delete(id)

    // ---- duplicates ----

    /** A video already in the library from any of these URLs (pasted or canonical page URL). */
    suspend fun findByUrl(vararg urls: String?): LocalFile? =
        urls.filterNotNull().filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { videos.findByUrl(it)?.toDomain() }

    /** Which of [urls] are already in the library. */
    suspend fun existingUrls(urls: Collection<String>): Set<String> =
        if (urls.isEmpty()) emptySet() else urls.chunked(500).flatMap { videos.matchingUrls(it) }.toSet()

    /** Which of these inputs (picked or watched file URIs, links) have a row in the library. */
    suspend fun existingInputs(inputs: Collection<String>): Set<String> =
        if (inputs.isEmpty()) emptySet() else inputs.chunked(500).flatMap { videos.matchingInputs(it) }.toSet()

    /** Likely duplicate of a picked file: same title and size. */
    suspend fun findSimilarFile(title: String, size: Long?): LocalFile? =
        size?.takeIf { it > 0 }?.let { videos.findByTitleAndSize(title, it)?.toDomain() }

    // ---- storage ----

    suspend fun storageReport(): StorageReport {
        val rows = videos.all()
        val all = rows.map { it.file }
        val folderNames = db.folders().all().associate { it.id to it.name }
        val managedRows = rows.filter { it.file.storageMode == StorageMode.MANAGED && it.file.status == IngestStatus.READY }
        val managed = managedRows.map { it.file }
        fun size(v: LocalFileEntity) = v.sizeBytes ?: v.location?.let { runCatching { storage.resolve(it).length() }.getOrNull() } ?: 0L
        val watched = db.playback().all().filter { it.watched && it.key.startsWith("local/") }.map { it.key.removePrefix("local/") }.toSet()
        val thumbs = java.io.File(storage.root, "thumbnails").listFiles().orEmpty().sumOf { it.length() }
        val stat = runCatching { android.os.StatFs(storage.root.absolutePath) }.getOrNull()
        return StorageReport(
            libraryBytes = managed.sumOf(::size),
            thumbnailBytes = thumbs,
            freeBytes = stat?.availableBytes ?: 0,
            totalBytes = stat?.totalBytes ?: 0,
            byFolder = managed.groupBy { it.folderId }.map { (f, l) -> (f?.let(folderNames::get) ?: "Unsorted") to l.sumOf(::size) }
                .sortedByDescending { it.second },
            largest = managedRows.filter { it.file.trashedAt == null }.sortedByDescending { size(it.file) }.take(10).map { it.toDomain() },
            watchedBytes = managed.filter { it.id in watched }.sumOf(::size),
            watchedCount = managed.count { it.id in watched },
            failedCount = all.count { it.status == IngestStatus.FAILED },
            linkedCount = all.count { it.storageMode == StorageMode.REFERENCE },
        )
    }

    /** Frees space: deletes copied/downloaded videos you've watched. Linked files are never touched. */
    suspend fun deleteWatched(): Int {
        val watched = db.playback().all().filter { it.watched && it.key.startsWith("local/") }.map { it.key.removePrefix("local/") }.toSet()
        val targets = videos.all().map { it.file }.filter { it.id in watched && it.storageMode == StorageMode.MANAGED }
        targets.forEach { deleteVideo(it.id) }
        return targets.size
    }

    /** A file in the library; null when there's none or it's in the Trash. */
    fun video(id: String): Flow<LocalFile?> = videos.observe(id).map { row -> row?.takeIf { it.file.trashedAt == null }?.toDomain() }

    /** A file in the library; null when there's none or it's in the Trash (see [trashed]). */
    suspend fun get(id: String): LocalFile? = videos.get(id)?.takeIf { it.file.trashedAt == null }?.toDomain()

    /** The local copy (if any) that was ingested from [sourceUrl], e.g. a peer download. */
    fun copyOf(sourceUrl: String): Flow<LocalFile?> = videos.observeBySourceUrl(sourceUrl).map { it?.toDomain() }

    suspend fun allReady(): List<LocalFile> = videos.allReady().map { it.toDomain() }

    fun folderOverview(): Flow<FolderOverview> = combine(
        folders.observeTotalCount(), folders.observeUnsortedCount(), folders.observeWithCounts(),
    ) { total, unsorted, list ->
        FolderOverview(total, unsorted, list.map { FolderSummary(it.id, it.name, it.videoCount) })
    }

    /** Absolute file or content URI the player / LAN server can open. */
    fun mediaFileOrUri(video: LocalFile): Pair<File?, String?> = when (val loc = video.location) {
        is MediaLocation.Managed -> storage.resolve(loc.relativePath) to null
        is MediaLocation.Reference -> null to loc.uri
        null -> null to null
    }

    fun subtitles(videoId: String): Map<String, File> = storage.subtitles(videoId)

    fun thumbnailFile(video: LocalFile): File? =
        video.thumbnailPath?.let { runCatching { storage.resolve(it) }.getOrNull() }?.takeIf { it.exists() }

    // ---- folders ----

    suspend fun createFolder(name: String): Long {
        val clean = validateName(name)
        return folders.insert(FolderEntity(name = clean, createdAt = System.currentTimeMillis()))
    }

    suspend fun renameFolder(id: Long, name: String) {
        folders.rename(id, validateName(name, exceptId = id))
    }

    /** Deletes the folder; its videos are kept and moved to Unsorted. */
    suspend fun deleteFolder(id: Long) {
        for (v in videos.inFolder(id)) moveVideo(v.file.id, null)
        folders.delete(id)
    }

    suspend fun moveVideo(id: String, folderId: Long?) {
        val v = videos.get(id)?.file ?: return
        if (v.folderId == folderId) return
        if (folderId != null) requireNotNull(folders.get(folderId)) { "Folder no longer exists" }
        val newLocation = if (v.storageMode == StorageMode.MANAGED && v.location != null) {
            storage.moveToFolder(v.location, folderId)
        } else {
            v.location
        }
        db.withTransaction { videos.moveTo(id, folderId, newLocation) }
    }

    suspend fun setFavorite(id: String, favorite: Boolean) = videos.setFavorite(id, favorite)

    /** Where the reader was left in a PDF (0-based); a no-op for other kinds. */
    suspend fun setLastPage(id: String, page: Int) = db.details().setLastPage(id, page)

    suspend fun renameVideo(id: String, title: String) {
        val t = title.trim()
        require(t.isNotEmpty()) { "Title can't be empty" }
        videos.rename(id, t)
    }

    /** The folder named [name] (ignoring case), created if there's none. Returns its id. */
    suspend fun folderNamed(name: String): Long {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        return folders.byName(clean)?.id ?: createFolder(clean)
    }

    // ---- trash (#18) ----

    /** The Trash: files moved there and not yet restored or deleted, most recently trashed first. */
    fun trash(): Flow<List<LocalFile>> = videos.observeTrashed().map { l -> l.map { it.toDomain() } }

    /** The full file (bytes, details, tags, versions) is kept until it's deleted forever or purged. */
    fun trashed(id: String): Flow<LocalFile?> = videos.observe(id).map { row -> row?.takeIf { it.file.trashedAt != null }?.toDomain() }

    /**
     * Moves a file to the Trash: hidden from lists, search, counts and peers, but restorable. An unfinished download
     * is paused (restoring it leaves it paused in Downloads). Returns false when there's no such file or it's
     * already in the Trash.
     */
    suspend fun moveToTrash(id: String, now: Long = System.currentTimeMillis()): Boolean {
        val v = videos.get(id)?.file?.takeIf { it.trashedAt == null } ?: return false
        if (v.status != IngestStatus.READY && v.status != IngestStatus.FAILED && v.status != IngestStatus.PAUSED) {
            scheduler.cancel(id)
            videos.setStatus(id, IngestStatus.PAUSED, v.progress)
        }
        return videos.setTrashed(id, now) > 0
    }

    /** Puts a trashed file back where it was (Unsorted if its folder was deleted meanwhile). */
    suspend fun restoreFromTrash(id: String): Boolean {
        if (videos.get(id)?.file?.trashedAt == null) return false
        return videos.setTrashed(id, null) > 0
    }

    /** Deletes a trashed file for good, like [deleteVideo]. Does nothing to a file that isn't in the Trash. */
    suspend fun deleteFromTrash(id: String) {
        if (videos.get(id)?.file?.trashedAt != null) deleteVideo(id)
    }

    /** Deletes everything in the Trash for good. Returns how many files. */
    suspend fun emptyTrash(): Int = videos.trashedBefore(Long.MAX_VALUE).onEach { deleteVideo(it) }.size

    /** Deletes files that have been in the Trash for more than [TRASH_DAYS] days. Returns how many. Runs at start-up. */
    suspend fun purgeTrash(now: Long = System.currentTimeMillis()): Int =
        videos.trashedBefore(now - TRASH_DAYS * 24L * 60 * 60 * 1000).onEach { deleteVideo(it) }.size

    // ---- maintenance ----

    /** Removes the index row; deletes bytes the library owns but never a referenced user file. */
    suspend fun deleteVideo(id: String) {
        scheduler.cancel(id)
        val v = videos.get(id)?.file ?: return
        videos.delete(id)
        runCatching { onVideoDeleted(id) }
        storage.deleteTemp(id)
        v.thumbnailPath?.let(storage::delete)
        storage.deleteSubtitles(id)
        when (v.storageMode) {
            StorageMode.MANAGED -> {
                storage.deleteRecordingInput(v.input)
                v.location?.let(storage::delete)
                storage.deleteManaged(id, v.folderId)
            }
            StorageMode.REFERENCE -> v.location?.let { loc ->
                if (videos.countWithLocation(loc) == 0) releaseReference(loc)
            }
        }
    }

    /** Re-reads the file's facts (duration/dimensions, page count) and regenerates its thumbnail. */
    suspend fun reindex(id: String) {
        val v = videos.get(id)?.toDomain() ?: return
        val loc = v.location ?: return
        val thumb = storage.thumbnailFile(id)
        val probe = probers.getValue(v.kind).probe(loc, thumb)
        val size = (loc as? MediaLocation.Managed)?.let { storage.resolve(it.relativePath).length() }
        db.withTransaction {
            val updated = videos.updateProbe(id, if (probe.wroteThumbnail) storage.relativize(thumb) else v.thumbnailPath, size)
            if (updated > 0) {
                db.details().replaceFor(id, v.kind, probe.durationMs?.takeIf { it > 0 }, probe.width, probe.height, probe.pageCount)
            }
        }
    }

    private suspend fun validateName(name: String, exceptId: Long = -1): String {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) throw FolderNameException("Folder name can't be empty")
        if (clean.length > 64) throw FolderNameException("Folder name is too long")
        if (folders.countNamed(clean, exceptId) > 0) throw FolderNameException("A folder named \"$clean\" already exists")
        return clean
    }

    private fun escapeLike(q: String) = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    companion object {
        /** Files in the Trash are deleted for good after this many days. */
        const val TRASH_DAYS = 30
    }
}

internal fun LocalFileWithDetails.toDomain() = file.toDomain(
    video?.let { VideoInfo(it.durationMs, it.width, it.height) },
    pdf?.let { PdfInfo(it.pageCount, it.lastPage) },
)

private fun LocalFileEntity.toDomain(video: VideoInfo?, pdf: PdfInfo?) = LocalFile(
    id = id, title = title, origin = origin, storageMode = storageMode, sourceUrl = sourceUrl,
    location = location?.let { if (storageMode == StorageMode.MANAGED) MediaLocation.Managed(it) else MediaLocation.Reference(it) },
    folderId = folderId, sizeBytes = sizeBytes, mimeType = mimeType, thumbnailPath = thumbnailPath, addedAt = addedAt,
    status = status, progress = progress, error = error, favorite = favorite, kind = kind, video = video, pdf = pdf,
    role = role, trashedAt = trashedAt,
)

/** A link to create from a newly ingested file to [toId], in the same transaction as the ingest. */
data class FileLinkTo(val toId: String, val relation: String)
