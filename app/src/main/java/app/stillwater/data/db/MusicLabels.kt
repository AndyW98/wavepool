package app.stillwater.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * What a music label describes (#68). Groups are collections the musician makes; instruments and genres are
 * metadata that can be filtered on. They're kept apart from content type (sheet music, book…), file format: a score can carry any number of each.
 */
enum class MusicLabelKind { GROUP, INSTRUMENT, GENRE }

/** A group, instrument or genre. Hidden labels stay on their scores but aren't offered in the library. */
@Entity(tableName = "music_labels", indices = [Index(value = ["kind", "name"], unique = true)])
data class MusicLabelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: MusicLabelKind,
    val name: String,
    val hidden: Boolean = false,
)

/** A score's label. Deleting a label or a file removes the link only, never the other side. */
@Entity(
    tableName = "file_music_labels",
    primaryKeys = ["fileId", "labelId"],
    foreignKeys = [
        ForeignKey(entity = LocalFileEntity::class, parentColumns = ["id"], childColumns = ["fileId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = MusicLabelEntity::class, parentColumns = ["id"], childColumns = ["labelId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("labelId")],
)
data class FileMusicLabelEntity(val fileId: String, val labelId: Long)

data class MusicLabelWithCount(val id: Long, val kind: MusicLabelKind, val name: String, val hidden: Boolean, val fileCount: Int)

@Dao
interface MusicLabelDao {
    @Query(
        """SELECT l.id, l.kind, l.name, l.hidden, COUNT(fl.fileId) AS fileCount FROM music_labels l
           LEFT JOIN file_music_labels fl ON fl.labelId = l.id GROUP BY l.id ORDER BY l.name COLLATE NOCASE""",
    )
    fun observeWithCounts(): Flow<List<MusicLabelWithCount>>

    @Query("SELECT * FROM music_labels ORDER BY name COLLATE NOCASE")
    suspend fun all(): List<MusicLabelEntity>

    @Query("SELECT COUNT(*) FROM music_labels WHERE kind = :kind")
    suspend fun count(kind: MusicLabelKind): Int

    @Query("SELECT * FROM music_labels WHERE kind = :kind AND name = :name COLLATE NOCASE LIMIT 1")
    suspend fun byName(kind: MusicLabelKind, name: String): MusicLabelEntity?

    @Insert
    suspend fun insert(label: MusicLabelEntity): Long

    @Query("UPDATE music_labels SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE music_labels SET hidden = :hidden WHERE id = :id")
    suspend fun setHidden(id: Long, hidden: Boolean)

    @Query("DELETE FROM music_labels WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM file_music_labels")
    fun observeLinks(): Flow<List<FileMusicLabelEntity>>

    @Query("SELECT * FROM file_music_labels")
    suspend fun allLinks(): List<FileMusicLabelEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(rows: List<FileMusicLabelEntity>)

    @Query("DELETE FROM file_music_labels WHERE fileId IN (:fileIds) AND labelId = :labelId")
    suspend fun unlink(fileIds: List<String>, labelId: Long)
}

/**
 * Starter genres from the musician's confirmed list (#68), added once: when the music library first exists, on a new
 * install or the upgrade to database 16. They can be renamed, hidden or deleted, and aren't added back afterwards.
 * No starter groups or instruments: those are the musician's own.
 */
object MusicLabelDefaults {
    val GENRES = listOf("Video Game Music", "Classical", "Jazz", "Film/TV", "Pop", "Other")

    /** Common instruments offered while tagging, before any are created. Suggestions only; nothing is stored. */
    val INSTRUMENT_SUGGESTIONS = listOf(
        "Flute", "Oboe", "Clarinet", "Bassoon", "Saxophone", "Trumpet", "Horn", "Trombone", "Tuba",
        "Violin", "Viola", "Cello", "Double bass", "Piano", "Guitar", "Voice", "Percussion",
    )

    fun seed(db: SupportSQLiteDatabase) {
        for (name in GENRES) {
            db.execSQL("INSERT OR IGNORE INTO music_labels (kind, name, hidden) VALUES ('GENRE', ?, 0)", arrayOf(name))
        }
    }

    class Seed : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) = seed(db)
    }
}
