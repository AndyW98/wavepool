package app.stillwater.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        FolderEntity::class, LocalFileEntity::class, VideoDetailsEntity::class, PdfDetailsEntity::class, PeerEntity::class,
        RemoteFileEntity::class, RemoteVideoDetailsEntity::class, RemotePdfDetailsEntity::class, RemoteFolderEntity::class,
        app.stillwater.playback.PlaybackStateEntity::class,
        app.stillwater.subscriptions.SubscriptionEntity::class, app.stillwater.subscriptions.SubscriptionSeenEntity::class,
        TagEntity::class, FileTagEntity::class, WatchedFolderEntity::class, WatchedSeenEntity::class,
        app.stillwater.ai.data.AiConnectionEntity::class, app.stillwater.ai.data.AiChatEntity::class,
        app.stillwater.ai.data.AiMessageEntity::class, app.stillwater.ai.data.AiApprovalEntity::class,
        app.stillwater.ai.data.AiSiteRuleEntity::class,
        app.stillwater.versions.FileVersionEntity::class, app.stillwater.versions.RemoteFileVersionEntity::class,
        app.stillwater.versions.FileHashEntity::class, app.stillwater.versions.FileLinkEntity::class,
        MusicLabelEntity::class, FileMusicLabelEntity::class,
    ],
    version = 18,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11), AutoMigration(from = 11, to = 12), AutoMigration(from = 12, to = 13), AutoMigration(from = 13, to = 14), AutoMigration(from = 14, to = 15), AutoMigration(from = 15, to = 16, spec = MusicLabelDefaults.Seed::class), AutoMigration(from = 16, to = 17), AutoMigration(from = 17, to = 18, spec = RemoveConcerts::class)],
    // 8 → 9 moved columns into new tables, which Room can't auto-migrate: see MIGRATION_8_9.
)
abstract class StillwaterDatabase : RoomDatabase() {
    abstract fun localFiles(): LocalFileDao
    abstract fun details(): DetailsDao
    abstract fun folders(): FolderDao
    abstract fun peers(): PeerDao
    abstract fun remote(): RemoteDao
    abstract fun playback(): app.stillwater.playback.PlaybackDao
    abstract fun subscriptions(): app.stillwater.subscriptions.SubscriptionDao
    abstract fun tags(): TagDao
    abstract fun musicLabels(): MusicLabelDao
    abstract fun watchedFolders(): WatchedFolderDao
    abstract fun ai(): app.stillwater.ai.data.AiDao
    abstract fun versions(): app.stillwater.versions.VersionDao

    companion object {
        fun create(context: Context): StillwaterDatabase =
            Room.databaseBuilder(context, StillwaterDatabase::class.java, "stillwater.db")
                .addMigrations(MIGRATION_8_9)
                .addCallback(object : Callback() {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = MusicLabelDefaults.seed(db)
                })
                .build()
    }
}
