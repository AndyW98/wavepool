package app.stillwater.ai.hosts

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface HostDao {
    @Query("SELECT * FROM ai_hosts ORDER BY createdAt, id")
    fun observeAll(): Flow<List<ExecutionHostEntity>>

    @Query("SELECT * FROM ai_hosts ORDER BY createdAt, id")
    suspend fun all(): List<ExecutionHostEntity>

    @Query("SELECT * FROM ai_hosts WHERE id = :id")
    suspend fun get(id: String): ExecutionHostEntity?

    /** Inserts unless a host with this id exists; returns -1 when it was ignored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(host: ExecutionHostEntity): Long

    @Insert
    suspend fun insert(host: ExecutionHostEntity)

    /** A sandbox's default host and harness; null means the app's defaults. */
    @Query("UPDATE ai_sandboxes SET defaultHostId = :hostId, defaultHarness = :harness, updatedAt = :at WHERE id = :sandboxId")
    suspend fun setSandboxDefaults(sandboxId: String, hostId: String?, harness: String?, at: Long)

    /** A chat's own host and harness; null inherits its sandbox's. */
    @Query("UPDATE ai_chats SET hostId = :hostId, harness = :harness WHERE id = :chatId")
    suspend fun setChatOverrides(chatId: String, hostId: String?, harness: String?)

    @Query("UPDATE ai_sandboxes SET defaultHostId = NULL WHERE defaultHostId = :hostId")
    suspend fun clearSandboxDefaults(hostId: String)

    @Query("UPDATE ai_chats SET hostId = NULL WHERE hostId = :hostId")
    suspend fun clearChatOverrides(hostId: String)

    @Query("DELETE FROM ai_hosts WHERE id = :id")
    suspend fun deleteRow(id: String)

    /**
     * Deletes a host. Sandboxes and chats that named it go back to inheriting (no foreign key: the built-in host's
     * row is created lazily, like the Default sandbox's).
     */
    @Transaction
    suspend fun delete(id: String) {
        clearSandboxDefaults(id)
        clearChatOverrides(id)
        deleteRow(id)
    }
}
