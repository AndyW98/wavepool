package app.stillwater.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.Provenance
import app.stillwater.core.model.StorageMode

@Entity(tableName = "folders", indices = [Index(value = ["name"], unique = true)])
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
)

/**
 * This device's own library: one row per file, whatever its kind. Per-kind details live in
 * [VideoDetailsEntity] / [PdfDetailsEntity]. Content that lives on peers is NOT stored here (it
 * has its own table), so a query on this table can never return a mix of local and remote rows.
 */
@Entity(
    tableName = "local_files",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("folderId"), Index("addedAt"), Index("title")],
)
data class LocalFileEntity(
    @PrimaryKey val id: String,
    val title: String,
    val titleIsExplicit: Boolean,
    val origin: Origin,
    val storageMode: StorageMode,
    /** Original ingest input: the pasted URL or the picked content URI. */
    val input: String,
    val sourceUrl: String?,
    /** Relative path under the library root (MANAGED) or a content URI (REFERENCE); null until acquired. */
    val location: String?,
    val folderId: Long?,
    val sizeBytes: Long?,
    val mimeType: String?,
    val thumbnailPath: String?,
    val addedAt: Long,
    val status: IngestStatus,
    val progress: Float?,
    val error: String?,
    @ColumnInfo(defaultValue = "LOCAL") val provenance: Provenance = Provenance.LOCAL,
    /** Requested download quality for extractor-handled links (kept so retries match). */
    val downloadQuality: String? = null,
    @ColumnInfo(defaultValue = "0") val favorite: Boolean = false,
    /** Canonical page URL reported by the extractor (e.g. youtube.com/watch?v=… for a youtu.be link). */
    val pageUrl: String? = null,
    @ColumnInfo(defaultValue = "VIDEO") val kind: FileKind = FileKind.VIDEO,
    /** What the file is for (#65); null until the person says. */
    val role: app.stillwater.core.model.ContentRole? = null,
    /**
     * When the file was moved to the Trash (#18), or null when it isn't there. A trashed row keeps its bytes but is
     * hidden from lists, search, counts and peers until it's restored, deleted forever, or purged after
     * `LocalLibrary.TRASH_DAYS`.
     */
    val trashedAt: Long? = null,
)

/** Video-only facts about a [LocalFileEntity]. */
@Entity(
    tableName = "video_details",
    foreignKeys = [
        ForeignKey(entity = LocalFileEntity::class, parentColumns = ["id"], childColumns = ["fileId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class VideoDetailsEntity(
    @PrimaryKey val fileId: String,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
)

/** PDF-only facts about a [LocalFileEntity]; [lastPage] is where the reader was left. */
@Entity(
    tableName = "pdf_details",
    foreignKeys = [
        ForeignKey(entity = LocalFileEntity::class, parentColumns = ["id"], childColumns = ["fileId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class PdfDetailsEntity(
    @PrimaryKey val fileId: String,
    val pageCount: Int?,
    @ColumnInfo(defaultValue = "0") val lastPage: Int = 0,
)

/** A local file row with whichever details row its kind has (the other is null). */
data class LocalFileWithDetails(
    @Embedded val file: LocalFileEntity,
    @Relation(parentColumn = "id", entityColumn = "fileId") val video: VideoDetailsEntity?,
    @Relation(parentColumn = "id", entityColumn = "fileId") val pdf: PdfDetailsEntity?,
)

data class FolderWithCount(
    val id: Long,
    val name: String,
    val videoCount: Int,
)

/**
 * The peer allowlist. Only devices listed here ever appear as sources; discovery results for
 * anything else are ignored except while the user is actively adding a device in Settings.
 */
@Entity(tableName = "peers")
data class PeerEntity(
    /** Stable per-install id advertised in the NSD TXT record and /info. */
    @PrimaryKey val installId: String,
    /** Device name as last seen in discovery (shown in the UI instead of an IP). */
    val name: String,
    val addedAt: Long,
)

/**
 * Cached catalog of a peer's library (content that lives ELSEWHERE and is streamed on demand).
 * Kept in its own table, keyed by peer, so it can never be listed together with local rows.
 */
@Entity(tableName = "remote_files", primaryKeys = ["peerId", "remoteId"], indices = [Index("peerId")])
data class RemoteFileEntity(
    val peerId: String,
    val remoteId: String,
    val title: String,
    val folderId: Long?,
    val sizeBytes: Long?,
    val mimeType: String?,
    val addedAt: Long,
    val hasThumbnail: Boolean,
    val syncedAt: Long,
    @ColumnInfo(defaultValue = "PEER") val provenance: Provenance = Provenance.PEER,
    @ColumnInfo(defaultValue = "VIDEO") val kind: FileKind = FileKind.VIDEO,
    val sha256: String? = null,
)

/** Video-only facts about a peer's [RemoteFileEntity]. */
@Entity(
    tableName = "remote_video_details",
    primaryKeys = ["peerId", "remoteId"],
    foreignKeys = [
        ForeignKey(
            entity = RemoteFileEntity::class, parentColumns = ["peerId", "remoteId"], childColumns = ["peerId", "remoteId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class RemoteVideoDetailsEntity(
    val peerId: String,
    val remoteId: String,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    /** Comma-separated subtitle languages the peer offers. */
    @ColumnInfo(defaultValue = "") val subtitleLangs: String = "",
)

/** PDF-only facts about a peer's [RemoteFileEntity]. */
@Entity(
    tableName = "remote_pdf_details",
    primaryKeys = ["peerId", "remoteId"],
    foreignKeys = [
        ForeignKey(
            entity = RemoteFileEntity::class, parentColumns = ["peerId", "remoteId"], childColumns = ["peerId", "remoteId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class RemotePdfDetailsEntity(
    val peerId: String,
    val remoteId: String,
    val pageCount: Int?,
)

/**
 * A peer's file row with whichever details row its kind has. Read through a LEFT JOIN projection
 * (Room relations can't join on a composite key), so the details columns are prefixed.
 */
data class RemoteFileWithDetails(
    @Embedded val file: RemoteFileEntity,
    @Embedded(prefix = "vd_") val video: RemoteVideoDetailsEntity?,
    @Embedded(prefix = "pd_") val pdf: RemotePdfDetailsEntity?,
    val versionCount: Int = 0,
)

@Entity(tableName = "remote_folders", primaryKeys = ["peerId", "remoteId"])
data class RemoteFolderEntity(
    val peerId: String,
    val remoteId: Long,
    val name: String,
)
