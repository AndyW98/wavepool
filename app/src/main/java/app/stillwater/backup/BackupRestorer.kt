package app.stillwater.backup

import app.stillwater.core.model.ContentRole
import app.stillwater.core.model.FileKind
import app.stillwater.data.db.FolderEntity
import app.stillwater.data.db.PeerEntity
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.data.local.LocalLibrary
import app.stillwater.ingest.IngestRequest
import app.stillwater.ingest.RestoreInfo
import app.stillwater.playback.PlaybackStateEntity
import app.stillwater.storage.LibraryStorage
import app.stillwater.storage.SafeIds
import app.stillwater.versions.FileLinkEntity
import app.stillwater.versions.FileVersionEntity
import app.stillwater.versions.LocalVersions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

sealed interface RestoreAction {
    /** Copy the video file that's inside the backup. */
    data class CopyFile(val path: String) : RestoreAction
    /** No file in the backup: download it again from where it came from. */
    data class Redownload(val url: String) : RestoreAction
    /** A "kept in place" file that is still readable. */
    data class Relink(val uri: String) : RestoreAction
    data class Skip(val reason: String) : RestoreAction
}

/** [video] is the backed-up item, whatever its kind (a [BackupVideo] or a [BackupFile]). */
data class RestoreItem(val video: BackupEntry, val action: RestoreAction)

data class RestorePlan(val manifest: BackupManifest, val items: List<RestoreItem>) {
    val copies get() = items.count { it.action is RestoreAction.CopyFile }
    val redownloads get() = items.count { it.action is RestoreAction.Redownload }
    val relinks get() = items.count { it.action is RestoreAction.Relink }
    val skipped get() = items.filter { it.action is RestoreAction.Skip }
}

/** Decides what to do with each video in a backup. Pure; unit-tested directly. */
object RestorePlanner {
    fun plan(
        manifest: BackupManifest,
        existingIds: Set<String>,
        fileExists: (String) -> Boolean,
        canRead: (String) -> Boolean,
        redownload: Boolean,
    ): RestorePlan = RestorePlan(manifest, (manifest.videos + manifest.files).map { v -> RestoreItem(v, action(v, existingIds, fileExists, canRead, redownload)) })

    private fun action(
        v: BackupEntry,
        existing: Set<String>,
        fileExists: (String) -> Boolean,
        canRead: (String) -> Boolean,
        redownload: Boolean,
    ): RestoreAction {
        if (!SafeIds.isSafe(v.id)) return RestoreAction.Skip("Skipped: this backup entry has an invalid id")
        if (v.id in existing) return RestoreAction.Skip("Already in your library")
        v.file?.let { if (fileExists(it)) return RestoreAction.CopyFile(it) }
        if (v.storageMode == "REFERENCE") {
            val uri = v.referenceUri ?: return RestoreAction.Skip("Linked file is missing")
            return if (canRead(uri)) RestoreAction.Relink(uri) else RestoreAction.Skip("Linked file is no longer accessible. Add it again.")
        }
        val url = v.sourceUrl
        return when {
            url != null && url.startsWith("stillwater-peer://") ->
                RestoreAction.Skip("Downloaded from another device. Download it again from there.")
            url != null && (url.startsWith("http://") || url.startsWith("https://")) ->
                if (redownload) RestoreAction.Redownload(url) else RestoreAction.Skip("Not in the backup (re-download is off)")
            else -> RestoreAction.Skip("Not in the backup, and there's no link to download it from")
        }
    }
}

data class RestoreResult(val queued: Int, val skipped: Int, val foldersCreated: Int)

/**
 * Applies a [RestorePlan]: recreates folders (matched by name), allowlisted devices and saved
 * positions, then queues each video through the normal ingestion pipeline with its original id.
 */
class BackupRestorer(
    private val db: StillwaterDatabase,
    private val library: LocalLibrary,
    private val storage: LibraryStorage,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Extra sections contributed by other features (tags, subscriptions, …). */
    private val extend: suspend (BackupManifest, folderMap: Map<Long, Long>) -> Unit = { _, _ -> },
) {
    suspend fun restore(target: BackupTarget, plan: RestorePlan): RestoreResult {
        val m = plan.manifest
        var created = 0
        val folderMap = m.folders.associate { f ->
            val existing = db.folders().byName(f.name)
            f.id to (existing?.id ?: db.folders().insert(FolderEntity(name = f.name, createdAt = clock())).also { created++ })
        }
        val known = db.peers().all().map { it.installId }.toSet()
        m.peers.filter { it.installId !in known }.forEach { db.peers().upsert(PeerEntity(it.installId, it.name, clock())) }

        var queued = 0
        for (item in plan.items) {
            val v = item.video
            val pdfPage = (v as? BackupFile)?.lastPage ?: 0
            val restore = RestoreInfo(v.id, v.title, v.addedAt, lastPage = pdfPage)
            val kind = (v as? BackupFile)?.let { f -> FileKind.entries.firstOrNull { it.name == f.kind } }
            val folder = v.folderId?.let(folderMap::get)
            val request = when (val a = item.action) {
                is RestoreAction.CopyFile -> IngestRequest.File(target.uriFor(a.path), keepInPlace = false, folderId = folder, restore = restore, expectedKind = kind)
                is RestoreAction.Redownload -> IngestRequest.Link(a.url, folder, restore = restore, expectedKind = kind)
                is RestoreAction.Relink -> IngestRequest.File(a.uri, keepInPlace = true, folderId = folder, restore = restore, expectedKind = kind)
                is RestoreAction.Skip -> null
            } ?: continue
            library.ingest(request)
            queued++
        }
        // Positions: only for videos now in the library, and for peers' videos.
        val present = db.localFiles().allIds().toSet()
        m.playback.filter { p -> !p.key.startsWith("local/") || p.key.removePrefix("local/") in present }.forEach {
            if (db.playback().get(it.key) == null) {
                db.playback().upsert(PlaybackStateEntity(it.key, it.positionMs, it.durationMs, it.watched, it.updatedAt))
            }
        }
        // Favourites and tags, for videos now in the library (matched by their original ids).
        val tagMap = m.tags.associate { t -> t.id to (db.tags().byName(t.name)?.id ?: db.tags().insert(app.stillwater.data.db.TagEntity(name = t.name))) }
        for (v in m.videos + m.files) {
            if (v.id !in present) continue
            restoreVersions(target, v)
            if (v.favorite) db.localFiles().setFavorite(v.id, true)
            (v as? BackupFile)?.role?.let { name -> ContentRole.entries.firstOrNull { it.name == name } }
                ?.let { db.localFiles().setRole(listOf(v.id), it) }
            val ids = v.tagIds.mapNotNull(tagMap::get)
            if (ids.isNotEmpty()) db.tags().link(ids.map { app.stillwater.data.db.FileTagEntity(v.id, it) })
        }
        // Music labels (#68): matched to existing ones by kind and name, so restoring twice doesn't duplicate them.
        val labelMap = HashMap<Long, Long>()
        for (l in m.musicLabels) {
            val kind = app.stillwater.data.db.MusicLabelKind.entries.firstOrNull { it.name == l.kind } ?: continue
            val existing = db.musicLabels().byName(kind, l.name)
            labelMap[l.id] = existing?.id ?: db.musicLabels().insert(app.stillwater.data.db.MusicLabelEntity(kind = kind, name = l.name, hidden = l.hidden))
        }
        db.musicLabels().link(m.musicLinks.filter { it.fileId in present }.mapNotNull { link ->
            labelMap[link.labelId]?.let { app.stillwater.data.db.FileMusicLabelEntity(link.fileId, it) }
        })
        // Concerts (#28, #64): matched by name, so restoring twice doesn't duplicate them; pieces only for files present.
        val concertMap = HashMap<Long, Long>()
        for (c in m.concerts) {
            val name = c.name.trim().ifEmpty { continue }
            concertMap[c.id] = db.concerts().byName(name)?.id
                ?: db.concerts().insert(app.stillwater.data.db.ConcertEntity(name = name, date = c.date, venue = c.venue, notes = c.notes, createdAt = c.createdAt))
        }
        db.concerts().insertPieces(m.concertPieces.filter { it.fileId in present }.mapNotNull { p ->
            concertMap[p.concertId]?.let { app.stillwater.data.db.ConcertPieceEntity(it, p.fileId, p.position, p.ordered) }
        })
        for (link in m.links) {
            if (link.fromId in present && link.toId in present) {
                db.versions().link(FileLinkEntity(link.fromId, link.toId, link.relation))
            }
        }
        extend(m, folderMap)
        return RestoreResult(queued, plan.skipped.size, created)
    }

    private suspend fun restoreVersions(target: BackupTarget, entry: BackupEntry) = withContext(Dispatchers.IO) {
        val dao = db.versions()
        for (v in entry.versions) {
            val path = LocalVersions.payloadPath(v.id, v.kind)
            require(SafeIds.isSafe(v.id) && v.payload == path) { "Invalid version payload path" }
            if (dao.version(v.id) != null) continue
            val row = FileVersionEntity(v.id, entry.id, v.parentId, v.parentPeerId, v.parentVersionId, v.kind,
                v.name, v.deviceName, v.createdAt, path)
            val dest = storage.resolve(path)
            val parent = checkNotNull(dest.parentFile)
            parent.mkdirs()
            val staged = File.createTempFile(".ink-", ".part", parent)
            try {
                target.openInput(path).use { input -> staged.outputStream().use { input.copyTo(it) } }
                withContext(NonCancellable) {
                    Files.move(staged.toPath(), dest.toPath())
                    try {
                        dao.insertVersion(row)
                    } catch (e: Throwable) {
                        dest.delete()
                        throw e
                    }
                }
            } finally {
                staged.delete()
            }
        }
    }

    companion object {
        fun readManifest(target: BackupTarget): BackupManifest {
            val text = target.openInput(BackupManifest.FILE_NAME).use { it.readBytes().decodeToString() }
            val m = BackupManifest.json.decodeFromString(BackupManifest.serializer(), text)
            require(m.format <= BackupManifest.FORMAT) { "This backup was made by a newer version of Wave Pool" }
            return m
        }
    }
}
