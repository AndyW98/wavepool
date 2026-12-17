package app.stillwater.data.db

import androidx.room.DeleteTable
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 18 → 19: music groups, instruments and genres are gone from Wave Pool (#7). Drops the label tables (they only
 * described files, so no file is lost) and turns the removed "Sheet music" content type into Other, which keeps
 * those PDFs' behaviour: read aloud stays off, as it was for sheet music.
 */
@DeleteTable.Entries(DeleteTable(tableName = "file_music_labels"), DeleteTable(tableName = "music_labels"))
class RemoveMusicLabels : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE local_files SET role = 'OTHER' WHERE role = 'SHEET_MUSIC'")
    }
}
