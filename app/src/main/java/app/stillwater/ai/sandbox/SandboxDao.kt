package app.stillwater.ai.sandbox

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SandboxDao {
    @Query("SELECT * FROM ai_sandboxes ORDER BY createdAt, id")
    fun observeAll(): Flow<List<SandboxEntity>>

    @Query("SELECT * FROM ai_sandboxes ORDER BY createdAt, id")
    suspend fun all(): List<SandboxEntity>

    @Query("SELECT * FROM ai_sandboxes WHERE id = :id")
    suspend fun get(id: String): SandboxEntity?

    @Query("SELECT * FROM ai_sandboxes WHERE id = :id")
    fun observe(id: String): Flow<SandboxEntity?>

    /** Inserts unless a sandbox with this id exists; returns -1 when it was ignored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(sandbox: SandboxEntity): Long

    @Insert
    suspend fun insert(sandbox: SandboxEntity)

    @Update
    suspend fun update(sandbox: SandboxEntity)

    @Query("UPDATE ai_sandboxes SET name = :name, updatedAt = :at WHERE id = :id")
    suspend fun rename(id: String, name: String, at: Long)

    @Query("UPDATE ai_sandboxes SET network = :network, updatedAt = :at WHERE id = :id")
    suspend fun setNetwork(id: String, network: SandboxSwitch, at: Long)

    @Query("UPDATE ai_sandboxes SET libraryAccess = :access, updatedAt = :at WHERE id = :id")
    suspend fun setLibraryAccess(id: String, access: SandboxLibraryAccess, at: Long)

    @Query("UPDATE ai_sandboxes SET codeExecution = :codeExecution, updatedAt = :at WHERE id = :id")
    suspend fun setCodeExecution(id: String, codeExecution: SandboxSwitch, at: Long)

    @Query("UPDATE ai_sandboxes SET browser = :browser, updatedAt = :at WHERE id = :id")
    suspend fun setBrowser(id: String, browser: Boolean, at: Long)

    @Query("UPDATE ai_sandboxes SET onDeviceOnly = :onDeviceOnly, updatedAt = :at WHERE id = :id")
    suspend fun setOnDeviceOnly(id: String, onDeviceOnly: Boolean, at: Long)

    /** #128: where this sandbox's chats run; null for both is the built-in target. */
    @Query("UPDATE ai_sandboxes SET executionHostId = :hostId, harnessId = :harnessId, updatedAt = :at WHERE id = :id")
    suspend fun setExecutionTarget(id: String, hostId: String?, harnessId: String?, at: Long)

    /** #78: a removed host's sandboxes go back to the built-in target. */
    @Query("UPDATE ai_sandboxes SET executionHostId = NULL, harnessId = NULL, updatedAt = :at WHERE executionHostId = :hostId")
    suspend fun clearExecutionHost(hostId: String, at: Long)

    @Query("""
        UPDATE ai_sandboxes SET defaultConnectionId = :connectionId, updatedAt = :at
        WHERE id = :id AND (:connectionId IS NULL OR EXISTS (
            SELECT 1 FROM ai_connections WHERE id = :connectionId
                AND (ai_sandboxes.onDeviceOnly = 0 OR providerType = 'ON_DEVICE')
        ))
    """)
    suspend fun setDefaultConnection(id: String, connectionId: String?, at: Long)

    @Query("DELETE FROM ai_sandboxes WHERE id = :id")
    suspend fun deleteRow(id: String)

    /** #25: the sandbox's site rules have no foreign key (Default's row is created lazily), so they go here. */
    @Query("DELETE FROM ai_site_rules WHERE sandboxId = :id")
    suspend fun deleteSiteRules(id: String)

    /** Deletes the row and its site rules; its chats go with it (foreign key cascade). */
    @Transaction
    suspend fun delete(id: String) {
        deleteSiteRules(id)
        deleteRow(id)
    }
}
