package app.stillwater.versions

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.data.db.RemoteFileEntity

/** A version of a local file. The original is never changed; [parentId] null means it grew from the original. */
@Entity(
    tableName = "file_versions",
    foreignKeys = [ForeignKey(entity = LocalFileEntity::class, parentColumns = ["id"], childColumns = ["fileId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("fileId")],
)
data class FileVersionEntity(
    @PrimaryKey val id: String,
    val fileId: String,
    val parentId: String?,
    /** Set with [parentVersionId] when the parent lives on another device. */
    val parentPeerId: String?,
    val parentVersionId: String?,
    /** "PDF_INK" for now. */
    val kind: String,
    val name: String?,
    val deviceName: String,
    val createdAt: Long,
    /** Relative path of the version's data under the library root. */
    val payloadPath: String,
) {
    init {
        // At most one parent: a local version or another device's, never both.
        require((parentPeerId == null) == (parentVersionId == null)) { "A remote parent needs both its device and version" }
        require(parentId == null || parentPeerId == null) { "A version has at most one parent" }
    }
}

/** A peer's version of one of its files, from its catalog. Separate from local rows (locked decision 4). */
@Entity(
    tableName = "remote_file_versions",
    primaryKeys = ["peerId", "versionId"],
    foreignKeys = [
        ForeignKey(
            entity = RemoteFileEntity::class, parentColumns = ["peerId", "remoteId"], childColumns = ["peerId", "remoteFileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("peerId", "remoteFileId")],
)
data class RemoteFileVersionEntity(
    val peerId: String,
    val remoteFileId: String,
    val versionId: String,
    val parentId: String?,
    val parentPeerId: String?,
    val name: String?,
    val deviceName: String,
    val createdAt: Long,
)

/** SHA-256 of a local file's bytes; files with the same hash on two devices share one version tree. */
@Entity(
    tableName = "file_hashes",
    foreignKeys = [ForeignKey(entity = LocalFileEntity::class, parentColumns = ["id"], childColumns = ["fileId"], onDelete = ForeignKey.CASCADE)],
)
data class FileHashEntity(@PrimaryKey val fileId: String, val sha256: String)

/** A directed link between two local files, e.g. a recording of a document. */
@Entity(
    tableName = "file_links",
    primaryKeys = ["fromId", "toId", "relation"],
    foreignKeys = [
        ForeignKey(entity = LocalFileEntity::class, parentColumns = ["id"], childColumns = ["fromId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = LocalFileEntity::class, parentColumns = ["id"], childColumns = ["toId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("toId")],
)
data class FileLinkEntity(val fromId: String, val toId: String, val relation: String)
