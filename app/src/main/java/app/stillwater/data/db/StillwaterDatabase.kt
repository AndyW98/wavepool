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
        app.stillwater.ai.data.AiSiteRuleEntity::class, app.stillwater.ai.sandbox.SandboxEntity::class,
        app.stillwater.ai.sandbox.SandboxActivityEntity::class,
        app.stillwater.versions.FileVersionEntity::class, app.stillwater.versions.RemoteFileVersionEntity::class,
        app.stillwater.versions.FileHashEntity::class, app.stillwater.versions.FileLinkEntity::class,
        app.stillwater.ai.harness.HarnessSessionEntity::class, app.stillwater.ai.harness.ExecutionHostEntity::class,
        app.stillwater.ai.worktree.WorktreeEntity::class,
    ],
    version = 32,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11), AutoMigration(from = 11, to = 12), AutoMigration(from = 12, to = 13), AutoMigration(from = 13, to = 14), AutoMigration(from = 14, to = 15), AutoMigration(from = 15, to = 16), AutoMigration(from = 16, to = 17), AutoMigration(from = 17, to = 18, spec = RemoveConcerts::class), AutoMigration(from = 18, to = 19, spec = RemoveMusicLabels::class), AutoMigration(from = 19, to = 20), AutoMigration(from = 20, to = 21), AutoMigration(from = 21, to = 22), AutoMigration(from = 22, to = 23), AutoMigration(from = 23, to = 24), AutoMigration(from = 24, to = 25), AutoMigration(from = 25, to = 26), AutoMigration(from = 26, to = 27), AutoMigration(from = 28, to = 29), AutoMigration(from = 29, to = 30), AutoMigration(from = 30, to = 31), AutoMigration(from = 31, to = 32)],
    // 15 → 16 used to seed starter genres; those tables are dropped again in 18 → 19, so it no longer does.
    // 19 → 20 adds ai_sandboxes and ai_chats.sandboxId; the Default sandbox row is created on first use (Sandboxes.ensureDefault).
    // 20 → 21 adds local_files.trashedAt (the Trash, #18).
    // 21 → 22 adds ai_sandbox_activity (each sandbox's activity log, #20).
    // 23 → 24 adds ai_site_rules.sandboxId (site rules per sandbox, #25); existing rules move to Default.
    // 28 → 29 adds ai_worktrees (parallel tasks' Git worktrees, #84); rows cascade with their chat.
    // 8 → 9 moved columns into new tables, which Room can't auto-migrate: see MIGRATION_8_9.
    // 27 → 28 binds chats with no sandbox to Default explicitly (#136): see migration27To28.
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
    abstract fun watchedFolders(): WatchedFolderDao
    abstract fun ai(): app.stillwater.ai.data.AiDao
    abstract fun sandboxes(): app.stillwater.ai.sandbox.SandboxDao
    abstract fun sandboxActivity(): app.stillwater.ai.sandbox.SandboxActivityDao
    abstract fun versions(): app.stillwater.versions.VersionDao
    abstract fun harness(): app.stillwater.ai.harness.HarnessDao
    abstract fun worktrees(): app.stillwater.ai.worktree.WorktreeDao

    companion object {
        /**
         * [defaultSandbox] gives the Default sandbox's settings if migration 27 → 28 has to create its row (see
         * [migration27To28]); it is read only then.
         */
        fun create(
            context: Context,
            defaultSandbox: () -> app.stillwater.ai.sandbox.SandboxSettings = { app.stillwater.ai.sandbox.SandboxSettings.ALL_OFF },
        ): StillwaterDatabase =
            Room.databaseBuilder(context, StillwaterDatabase::class.java, "stillwater.db")
                .addMigrations(*migrations(defaultSandbox))
                .build()

        /** The hand-written migrations, in order. */
        fun migrations(
            defaultSandbox: () -> app.stillwater.ai.sandbox.SandboxSettings = { app.stillwater.ai.sandbox.SandboxSettings.ALL_OFF },
        ): Array<androidx.room.migration.Migration> =
            arrayOf(MIGRATION_8_9, migration27To28(defaultSettings = defaultSandbox))
    }
}
