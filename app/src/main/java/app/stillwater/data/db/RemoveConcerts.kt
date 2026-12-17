package app.stillwater.data.db

import androidx.room.DeleteTable
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 17 → 18: concerts are gone from Wave Pool (#4). Drops the concert tables (their pieces were links, so no file is
 * lost) and turns the removed "Concert programme" content type into Other.
 */
@DeleteTable.Entries(DeleteTable(tableName = "concert_pieces"), DeleteTable(tableName = "concerts"))
class RemoveConcerts : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE local_files SET role = 'OTHER' WHERE role = 'CONCERT_PROGRAM'")
    }
}
