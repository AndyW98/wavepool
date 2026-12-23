package app.stillwater.ai.worktree

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Worktree records in memory. */
internal class FakeWorktreeDao : WorktreeDao {
    private val items = kotlinx.coroutines.flow.MutableStateFlow<List<WorktreeEntity>>(emptyList())

    override fun observeAll(): Flow<List<WorktreeEntity>> = items

    override fun observeForSandbox(sandboxId: String): Flow<List<WorktreeEntity>> =
        items.map { list -> list.filter { it.sandboxId == sandboxId } }

    override suspend fun forSandbox(sandboxId: String): List<WorktreeEntity> =
        items.value.filter { it.sandboxId == sandboxId }

    override suspend fun get(chatId: String): WorktreeEntity? = items.value.firstOrNull { it.chatId == chatId }

    override fun observeForChat(chatId: String): Flow<WorktreeEntity?> =
        items.map { list -> list.firstOrNull { it.chatId == chatId } }

    override suspend fun upsert(record: WorktreeEntity) {
        items.value = items.value.filterNot { it.chatId == record.chatId } + record
    }

    override suspend fun updateStatus(chatId: String, state: WorktreeState, mergeStatus: WorktreeMergeStatus, at: Long) {
        items.value = items.value.map {
            if (it.chatId == chatId) it.copy(state = state, mergeStatus = mergeStatus, updatedAt = at) else it
        }
    }

    override suspend fun delete(chatId: String) {
        items.value = items.value.filterNot { it.chatId == chatId }
    }
}
