package app.stillwater.versions

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface VersionDao {
    @Insert
    suspend fun insertVersion(v: FileVersionEntity)

    @Query("SELECT * FROM file_versions WHERE id = :id")
    suspend fun version(id: String): FileVersionEntity?

    @Query("SELECT * FROM file_versions WHERE fileId = :fileId ORDER BY createdAt, id")
    suspend fun versionsOf(fileId: String): List<FileVersionEntity>

    @Query("SELECT * FROM file_versions WHERE fileId = :fileId ORDER BY createdAt, id")
    fun observeVersionsOf(fileId: String): Flow<List<FileVersionEntity>>

    @Query("SELECT fileId, COUNT(*) AS count FROM file_versions GROUP BY fileId")
    fun observeCounts(): Flow<List<VersionCount>>

    @Query("SELECT * FROM file_versions")
    suspend fun allVersions(): List<FileVersionEntity>

    @Query("UPDATE file_versions SET name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String?)

    @Query("DELETE FROM file_versions WHERE id = :id")
    suspend fun deleteVersion(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRemoteVersions(v: List<RemoteFileVersionEntity>)

    @Query("SELECT * FROM remote_file_versions WHERE peerId = :peerId AND remoteFileId = :remoteFileId ORDER BY createdAt, versionId")
    suspend fun remoteVersionsOf(peerId: String, remoteFileId: String): List<RemoteFileVersionEntity>

    @Query("""
        SELECT v.* FROM remote_file_versions v
        JOIN remote_files f ON v.peerId = f.peerId AND v.remoteFileId = f.remoteId
        WHERE f.sha256 = :hash ORDER BY v.createdAt, v.versionId, v.peerId
    """)
    fun observeRemoteForHash(hash: String): Flow<List<RemoteFileVersionEntity>>

    @Query("SELECT sha256 FROM remote_files WHERE peerId = :peerId AND remoteId = :fileId")
    fun observeRemoteHash(peerId: String, fileId: String): Flow<String?>

    @Query("""
        SELECT v.* FROM file_versions v JOIN file_hashes h ON v.fileId = h.fileId
        WHERE h.sha256 = :hash ORDER BY v.createdAt, v.id
    """)
    fun observeLocalForHash(hash: String): Flow<List<FileVersionEntity>>

    @Query("DELETE FROM remote_file_versions WHERE peerId = :peerId")
    suspend fun clearRemoteVersions(peerId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putHash(h: FileHashEntity)

    @Query("SELECT sha256 FROM file_hashes WHERE fileId = :fileId")
    suspend fun hashOf(fileId: String): String?

    @Query("SELECT fileId FROM file_hashes WHERE sha256 = :sha256")
    suspend fun fileIdsWithHash(sha256: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(l: FileLinkEntity)

    @Query("SELECT fromId FROM file_links WHERE toId = :toId AND relation = :relation")
    suspend fun linkedFrom(toId: String, relation: String): List<String>

    /** A file's READY recordings not in the Trash (newest first), each followed by its READY isolated parts and transcripts. */
    @Query("""
        SELECT x.id, x.title, x.partOf FROM (
            SELECT f.id AS id, f.title AS title, NULL AS partOf, f.id AS grp, f.addedAt AS addedAt, 0 AS ord
            FROM file_links l JOIN local_files f ON f.id = l.fromId
            WHERE l.toId = :fileId AND l.relation = 'recording_of' AND f.status = 'READY' AND f.trashedAt IS NULL
            UNION ALL
            SELECT p.id, p.title, r.id, r.id, r.addedAt, 1
            FROM file_links l
            JOIN local_files r ON r.id = l.fromId
            JOIN file_links pl ON pl.toId = r.id AND pl.relation IN ('part_of', 'transcript_of')
            JOIN local_files p ON p.id = pl.fromId
            WHERE l.toId = :fileId AND l.relation = 'recording_of' AND r.status = 'READY' AND p.status = 'READY'
              AND r.trashedAt IS NULL AND p.trashedAt IS NULL
        ) x
        ORDER BY x.addedAt DESC, x.grp, x.ord, x.id
    """)
    fun observeRecordings(fileId: String): Flow<List<RecordingEntry>>

    @Query("SELECT * FROM file_links")
    suspend fun allLinks(): List<FileLinkEntity>
}

/** How many versions a local file has. */
data class VersionCount(val fileId: String, val count: Int)

/** A recording of a file, or (when [partOf] is the recording's id) one isolated part or transcript of it. */
data class RecordingEntry(val id: String, val title: String, val partOf: String? = null)
