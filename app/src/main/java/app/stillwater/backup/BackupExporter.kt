package app.stillwater.backup

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.storage.LibraryStorage
import app.stillwater.versions.LocalVersions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class ExportResult(val videos: Int, val filesCopied: Int, val bytesCopied: Long, val otherFiles: Int = 0)

/** Writes the library's metadata (and optionally its own video files) into a [BackupTarget]. */
class BackupExporter(
    private val db: StillwaterDatabase,
    private val storage: LibraryStorage,
    private val appVersion: String,
    private val device: String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Extra sections contributed by other features (tags, subscriptions, …). */
    private val extend: suspend (BackupManifest) -> BackupManifest = { it },
) {
    /** Total size of the files an export with files would copy. */
    suspend fun filesSize(): Long = db.localFiles().all().map { it.file }
        .filter { it.status == IngestStatus.READY && it.storageMode == StorageMode.MANAGED }
        .sumOf { v -> v.location?.let { runCatching { storage.resolve(it).length() }.getOrDefault(0) } ?: 0 } +
        db.versions().allVersions().sumOf { storage.resolve(it.payloadPath).length() }

    suspend fun export(
        target: BackupTarget,
        includeFiles: Boolean,
        onProgress: suspend (done: Int, total: Int, current: String?) -> Unit = { _, _, _ -> },
    ): ExportResult = withContext(Dispatchers.IO) {
        val folders = db.folders().all()
        val folderNames = folders.associate { it.id to it.name }
        val rows = db.localFiles().all()
        val tagLinks = db.tags().allLinks().groupBy({ it.fileId }, { it.tagId })
        val allVersions = db.versions().allVersions().groupBy { it.fileId }
        val taken = mutableSetOf<String>()
        var copied = 0
        var bytes = 0L

        val entries = mutableListOf<BackupFile>()
        var videoCount = 0
        rows.forEachIndexed { i, row ->
            val v = row.file
            currentCoroutineContext().ensureActive()
            onProgress(i, rows.size, v.title)
            val isVideo = v.kind == FileKind.VIDEO
            val file = if (includeFiles && v.status == IngestStatus.READY && v.storageMode == StorageMode.MANAGED) {
                v.location?.let { rel -> runCatching { storage.resolve(rel) }.getOrNull() }?.takeIf { it.exists() }?.let { src ->
                    val folder = v.folderId?.let(folderNames::get)
                    val path = if (isVideo) BackupNames.videoPath(folder, v.title, src.extension, taken)
                    else BackupNames.filePath(folder, v.title, src.extension, taken)
                    target.writeMedia(path, src, v.mimeType ?: if (isVideo) "video/*" else "application/octet-stream")
                    copied++
                    bytes += src.length()
                    path
                }
            } else null
            val versions = allVersions[v.id].orEmpty().map { layer ->
                val path = LocalVersions.payloadPath(layer.id, layer.kind)
                val src = storage.resolve(layer.payloadPath)
                src.inputStream().use { input -> target.openOutput(path).use { input.copyTo(it) } }
                bytes += src.length()
                BackupVersion(layer.id, layer.parentId, layer.parentPeerId, layer.parentVersionId, layer.kind,
                    layer.name, layer.deviceName, layer.createdAt, path)
            }
            val reference = if (v.storageMode == StorageMode.REFERENCE) v.location else null
            if (isVideo) videoCount++
            entries += BackupFile(
                id = v.id, title = v.title, folderId = v.folderId, origin = v.origin.name, storageMode = v.storageMode.name,
                sourceUrl = v.sourceUrl, referenceUri = reference, sizeBytes = v.sizeBytes, mimeType = v.mimeType,
                durationMs = row.video?.durationMs, width = row.video?.width, height = row.video?.height,
                addedAt = v.addedAt, file = file, kind = v.kind.name, pageCount = row.pdf?.pageCount, lastPage = row.pdf?.lastPage ?: 0, role = v.role?.name,
                favorite = v.favorite, tagIds = tagLinks[v.id].orEmpty(), versions = versions,
            )
        }
        val manifest = extend(
            BackupManifest(
                exportedAt = clock(), appVersion = appVersion, device = device,
                folders = folders.map { BackupFolder(it.id, it.name) },
                files = entries,
                playback = db.playback().all().map { BackupPlayback(it.key, it.positionMs, it.durationMs, it.watched, it.updatedAt) },
                peers = db.peers().all().map { BackupPeer(it.installId, it.name) },
                tags = db.tags().all().map { BackupTag(it.id, it.name) },
                links = db.versions().allLinks().map { BackupLink(it.fromId, it.toId, it.relation) },
                musicLabels = db.musicLabels().all().map { BackupMusicLabel(it.id, it.kind.name, it.name, it.hidden) },
                musicLinks = db.musicLabels().allLinks().map { BackupMusicLink(it.fileId, it.labelId) },
            ),
        )
        // Written last: a backup with a manifest is a complete backup.
        target.openOutput(BackupManifest.FILE_NAME, "application/json").use {
            it.write(BackupManifest.json.encodeToString(BackupManifest.serializer(), manifest).toByteArray())
        }
        onProgress(rows.size, rows.size, null)
        ExportResult(videoCount, copied, bytes, entries.size - videoCount)
    }
}
