package app.stillwater.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.Sandboxes

/**
 * Schema 27 → 28 (#136): every chat is bound to a sandbox for life, so a chat with no sandbox (`sandboxId` null, which
 * meant Default) gets Default's id written down. Nothing in the schema changes; only rows do, which an
 * `AutoMigration` can't do, hence hand-written.
 *
 * `ai_chats.sandboxId` references `ai_sandboxes`, and the Default row is normally created on first use
 * ([Sandboxes.ensureDefault]). If chats need it and it's missing, it's inserted here with [defaultSettings], the same
 * settings `ensureDefault` would have given it (the old Python switches, see [Sandboxes.seedDefault]); its folder is
 * still made on first use. A Default row that exists keeps its settings.
 */
fun migration27To28(
    clock: () -> Long = System::currentTimeMillis,
    defaultSettings: () -> SandboxSettings = { SandboxSettings.ALL_OFF },
): Migration = object : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val unbound = db.query("SELECT COUNT(*) FROM ai_chats WHERE sandboxId IS NULL").use { c ->
            c.moveToFirst() && c.getInt(0) > 0
        }
        if (!unbound) return
        val settings = defaultSettings()
        val now = clock()
        db.execSQL(
            "INSERT OR IGNORE INTO ai_sandboxes (id, name, folder, createdAt, updatedAt, network, libraryAccess, " +
                "codeExecution, browser, onDeviceOnly) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(
                Sandboxes.DEFAULT_ID, Sandboxes.DEFAULT_NAME, Sandboxes.DEFAULT_ID, now, now,
                settings.network.name, settings.libraryAccess.name, settings.codeExecution.name,
                if (settings.browser) 1 else 0, if (settings.onDeviceOnly) 1 else 0,
            ),
        )
        db.execSQL("UPDATE ai_chats SET sandboxId = ? WHERE sandboxId IS NULL", arrayOf<Any>(Sandboxes.DEFAULT_ID))
    }
}
