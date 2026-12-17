package app.stillwater.ai.sandbox

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface SandboxActivityDao {
    /** A sandbox's log, newest first. */
    @Query("SELECT * FROM ai_sandbox_activity WHERE sandboxId = :sandboxId ORDER BY at DESC, id DESC")
    fun observe(sandboxId: String): Flow<List<SandboxActivityEntity>>

    @Query("SELECT * FROM ai_sandbox_activity WHERE sandboxId = :sandboxId ORDER BY at DESC, id DESC")
    suspend fun all(sandboxId: String): List<SandboxActivityEntity>

    @Insert
    suspend fun insert(entry: SandboxActivityEntity): Long

    @Query("SELECT EXISTS (SELECT 1 FROM ai_sandboxes WHERE id = :sandboxId)")
    suspend fun sandboxExists(sandboxId: String): Boolean

    /** Keeps the newest [keep] rows of [sandboxId] that are not older than [before]. */
    @Query(
        """DELETE FROM ai_sandbox_activity WHERE sandboxId = :sandboxId AND (at < :before OR id NOT IN (
           SELECT id FROM ai_sandbox_activity WHERE sandboxId = :sandboxId ORDER BY at DESC, id DESC LIMIT :keep))""",
    )
    suspend fun prune(sandboxId: String, before: Long, keep: Int)

    /** Drops every row older than [before], in every sandbox (at start-up). */
    @Query("DELETE FROM ai_sandbox_activity WHERE at < :before")
    suspend fun pruneAll(before: Long)

    /** Adds [entry] (dropped when its sandbox no longer exists) and prunes that sandbox's log. */
    @Transaction
    suspend fun record(entry: SandboxActivityEntity, before: Long, keep: Int) {
        if (!sandboxExists(entry.sandboxId)) return
        insert(entry)
        prune(entry.sandboxId, before, keep)
    }

    @Query("DELETE FROM ai_sandbox_activity WHERE sandboxId = :sandboxId")
    suspend fun clear(sandboxId: String)
}
