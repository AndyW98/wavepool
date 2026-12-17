package app.stillwater.ai.sandbox

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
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

    /** Deletes the row; its chats go with it (foreign key cascade). */
    @Query("DELETE FROM ai_sandboxes WHERE id = :id")
    suspend fun delete(id: String)
}
