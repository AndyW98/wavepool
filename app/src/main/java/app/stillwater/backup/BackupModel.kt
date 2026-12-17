package app.stillwater.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * `stillwater-backup.json`. New fields should have defaults so existing backups keep loading.
 * Every item is written to [files]; [videos] is only read, from backups made before that.
 */
@Serializable
data class BackupManifest(
    val format: Int = FORMAT,
    val exportedAt: Long,
    val appVersion: String,
    val device: String,
    val folders: List<BackupFolder> = emptyList(),
    /** Legacy: videos of backups made before every kind went into [files]. Read, never written. */
    val videos: List<BackupVideo> = emptyList(),
    /** Every item, whatever its kind. */
    val files: List<BackupFile> = emptyList(),
    val playback: List<BackupPlayback> = emptyList(),
    val peers: List<BackupPeer> = emptyList(),
    val tags: List<BackupTag> = emptyList(),
    val subscriptions: List<BackupSubscription> = emptyList(),
    val links: List<BackupLink> = emptyList(),
    /** Music groups, instruments and genres (#68), and which files carry them. */
    val musicLabels: List<BackupMusicLabel> = emptyList(),
    val musicLinks: List<BackupMusicLink> = emptyList(),
) {
    companion object {
        const val FORMAT = 1
        const val FILE_NAME = "stillwater-backup.json"
        const val VIDEOS_DIR = "videos"
        const val FILES_DIR = "files"
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    }
}

@Serializable data class BackupFolder(val id: Long, val name: String)

/** What [RestorePlanner] and the restorer need from a backed-up item, video or not. */
interface BackupEntry {
    val id: String
    val title: String
    val folderId: Long?
    val storageMode: String
    val sourceUrl: String?
    val referenceUri: String?
    val addedAt: Long
    /** Path of the copied file inside the backup, when files were included. */
    val file: String?
    val favorite: Boolean
    val tagIds: List<Long>
    val versions: List<BackupVersion>
}

@Serializable
data class BackupVideo(
    override val id: String,
    override val title: String,
    override val folderId: Long? = null,
    /** "REMOTE_LINK" or "LOCAL_FILE". */
    val origin: String,
    /** "MANAGED" or "REFERENCE". */
    override val storageMode: String,
    override val sourceUrl: String? = null,
    /** For REFERENCE videos: the user's own file. */
    override val referenceUri: String? = null,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    override val addedAt: Long,
    /** Path of the copied video inside the backup, when files were included. */
    override val file: String? = null,
    override val favorite: Boolean = false,
    override val tagIds: List<Long> = emptyList(),
    override val versions: List<BackupVersion> = emptyList(),
) : BackupEntry

/** A library file of any kind, with its kind-specific facts (video, PDF). */
@Serializable
data class BackupFile(
    override val id: String,
    override val title: String,
    override val folderId: Long? = null,
    val origin: String,
    override val storageMode: String,
    override val sourceUrl: String? = null,
    override val referenceUri: String? = null,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    /** Videos only. */
    val durationMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    override val addedAt: Long,
    override val file: String? = null,
    /** A [app.stillwater.core.model.FileKind] name ("VIDEO", "PDF", "OTHER"). */
    val kind: String = "OTHER",
    val pageCount: Int? = null,
    /** PDFs: the page the reader was left on (0-based). */
    val lastPage: Int = 0,
    /** [app.stillwater.core.model.ContentRole] name, or null when unclassified. */
    val role: String? = null,
    override val favorite: Boolean = false,
    override val tagIds: List<Long> = emptyList(),
    override val versions: List<BackupVersion> = emptyList(),
) : BackupEntry

/** Version metadata plus its unchanged ink payload in the backup’s versions directory. */
@Serializable
data class BackupVersion(
    val id: String,
    val parentId: String? = null,
    val parentPeerId: String? = null,
    val parentVersionId: String? = null,
    val kind: String,
    val name: String? = null,
    val deviceName: String,
    val createdAt: Long,
    val payload: String,
)

@Serializable data class BackupPlayback(val key: String, val positionMs: Long, val durationMs: Long? = null, val watched: Boolean, val updatedAt: Long)
@Serializable data class BackupPeer(val installId: String, val name: String)
@Serializable data class BackupTag(val id: Long, val name: String)
@Serializable data class BackupLink(val fromId: String, val toId: String, val relation: String)
/** [kind] is a [app.stillwater.data.db.MusicLabelKind] name. */
@Serializable data class BackupMusicLabel(val id: Long, val kind: String, val name: String, val hidden: Boolean = false)
@Serializable data class BackupMusicLink(val fileId: String, val labelId: Long)
@Serializable data class BackupSubscription(val url: String, val title: String? = null, val folderId: Long? = null, val quality: String? = null)

/** Readable, unique file names for the backup's videos/ folder. */
object BackupNames {
    private val illegal = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

    fun sanitize(name: String, maxLength: Int = 80): String =
        name.replace(illegal, "_").replace(Regex("\\s+"), " ").trim().trim('.').take(maxLength).trim().ifBlank { "Untitled" }

    /** Returns `videos/<folder>/<title>.<ext>`, adding " (2)", " (3)"… if [taken] already has it. */
    fun videoPath(folder: String?, title: String, ext: String, taken: MutableSet<String>): String =
        path(BackupManifest.VIDEOS_DIR, folder, title, ext, "mp4", taken)

    /** Same as [videoPath] for non-video files, under `files/`. */
    fun filePath(folder: String?, title: String, ext: String, taken: MutableSet<String>): String =
        path(BackupManifest.FILES_DIR, folder, title, ext, "bin", taken)

    private fun path(root: String, folder: String?, title: String, ext: String, fallbackExt: String, taken: MutableSet<String>): String {
        val dir = "$root/${sanitize(folder ?: "Unsorted")}"
        val base = sanitize(title)
        val e = ext.lowercase().filter { it.isLetterOrDigit() }.ifBlank { fallbackExt }
        var candidate = "$dir/$base.$e"
        var n = 2
        while (!taken.add(candidate.lowercase())) candidate = "$dir/$base ($n).$e".also { n++ }
        return candidate
    }
}
