package app.stillwater.ai.worktree

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface WorktreeDao {
    @Query("SELECT * FROM ai_worktrees ORDER BY createdAt, chatId")
    fun observeAll(): Flow<List<WorktreeEntity>>

    @Query("SELECT * FROM ai_worktrees WHERE sandboxId = :sandboxId ORDER BY createdAt, chatId")
    fun observeForSandbox(sandboxId: String): Flow<List<WorktreeEntity>>

    @Query("SELECT * FROM ai_worktrees WHERE sandboxId = :sandboxId ORDER BY createdAt, chatId")
    suspend fun forSandbox(sandboxId: String): List<WorktreeEntity>

    @Query("SELECT * FROM ai_worktrees WHERE chatId = :chatId")
    suspend fun get(chatId: String): WorktreeEntity?

    @Query("SELECT * FROM ai_worktrees WHERE chatId = :chatId")
    fun observeForChat(chatId: String): Flow<WorktreeEntity?>

    @Upsert
    suspend fun upsert(record: WorktreeEntity)

    @Query("UPDATE ai_worktrees SET state = :state, mergeStatus = :mergeStatus, updatedAt = :at WHERE chatId = :chatId")
    suspend fun updateStatus(chatId: String, state: WorktreeState, mergeStatus: WorktreeMergeStatus, at: Long)

    @Query("DELETE FROM ai_worktrees WHERE chatId = :chatId")
    suspend fun delete(chatId: String)
}
