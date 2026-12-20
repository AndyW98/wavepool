package app.stillwater.ai.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AiDao {
    // Connections
    @Query("SELECT * FROM ai_connections ORDER BY createdAt")
    fun observeConnections(): Flow<List<AiConnectionEntity>>

    @Query("SELECT * FROM ai_connections ORDER BY createdAt")
    suspend fun connections(): List<AiConnectionEntity>

    @Query("SELECT * FROM ai_connections WHERE id = :id")
    suspend fun getConnection(id: String): AiConnectionEntity?

    @Query("SELECT * FROM ai_connections WHERE isDefault = 1 LIMIT 1")
    suspend fun getDefaultConnection(): AiConnectionEntity?

    @Upsert
    suspend fun upsertConnection(c: AiConnectionEntity)

    @Query("DELETE FROM ai_connections WHERE id = :id")
    suspend fun deleteConnection(id: String)

    @Query("UPDATE ai_sandboxes SET defaultConnectionId = NULL WHERE defaultConnectionId = :connectionId")
    suspend fun clearSandboxDefault(connectionId: String)

    @Query("UPDATE ai_connections SET isDefault = (id = :id)")
    suspend fun markOnlyDefault(id: String)

    suspend fun setDefault(id: String) = markOnlyDefault(id)

    @Transaction
    suspend fun saveConnection(connection: AiConnectionEntity, makeDefault: Boolean) {
        val needsDefault = defaultCount() == 0 || makeDefault
        val keepDefault = getConnection(connection.id)?.isDefault == true
        upsertConnection(connection.copy(isDefault = keepDefault))
        if (needsDefault) markOnlyDefault(connection.id)
    }

    @Query("UPDATE ai_connections SET encryptedKey = NULL")
    suspend fun clearSavedKeys()

    @Query("SELECT id FROM ai_connections ORDER BY createdAt DESC LIMIT 1")
    suspend fun newestConnectionId(): String?

    @Query("SELECT COUNT(*) FROM ai_connections WHERE isDefault = 1")
    suspend fun defaultCount(): Int

    /** Deletes a connection; if no default remains, the newest remaining one becomes the default. */
    @Transaction
    suspend fun deleteAndRepairDefault(id: String) {
        clearSandboxDefault(id)
        deleteConnection(id)
        if (defaultCount() == 0) newestConnectionId()?.let { markOnlyDefault(it) }
    }

    // Chats
    @Query("SELECT * FROM ai_chats ORDER BY pinned DESC, updatedAt DESC, id")
    fun observeChats(): Flow<List<AiChatEntity>>

    @Query("""
        SELECT * FROM ai_chats AS chat
        WHERE instr(lower(chat.title), lower(:term)) > 0 OR EXISTS (
            SELECT 1 FROM ai_messages AS message WHERE message.chatId = chat.id
                AND message.role IN ('USER', 'ASSISTANT') AND instr(lower(message.content), lower(:term)) > 0
        )
        ORDER BY chat.pinned DESC, chat.updatedAt DESC, chat.id
    """)
    fun searchChats(term: String): Flow<List<AiChatEntity>>

    @Query("SELECT * FROM ai_chats WHERE id = :id")
    suspend fun getChat(id: String): AiChatEntity?

    @Insert
    suspend fun createChat(chat: AiChatEntity)

    @Query("UPDATE ai_chats SET title = :title, updatedAt = :at WHERE id = :id")
    suspend fun renameChat(id: String, title: String, at: Long)

    @Query("UPDATE ai_chats SET pinned = :pinned WHERE id = :chatId")
    suspend fun setPinned(chatId: String, pinned: Boolean)

    @Query("UPDATE ai_chats SET collectionJson = :collection WHERE id = :chatId")
    suspend fun setChatCollection(chatId: String, collection: String?)

    @Query("UPDATE ai_chats SET systemPrompt = :prompt WHERE id = :chatId")
    suspend fun setSystemPrompt(chatId: String, prompt: String?)

    @Query("UPDATE ai_chats SET connectionId = :connectionId WHERE id = :chatId")
    suspend fun setChatConnection(chatId: String, connectionId: String?)

    /** #128: the chat's own host and harness; null for both follows its sandbox. */
    @Query("UPDATE ai_chats SET executionHostId = :hostId, harnessId = :harnessId WHERE id = :chatId")
    suspend fun setChatExecutionTarget(chatId: String, hostId: String?, harnessId: String?)

    /** #78: chats that picked a removed host follow their sandbox again. */
    @Query("UPDATE ai_chats SET executionHostId = NULL, harnessId = NULL WHERE executionHostId = :hostId")
    suspend fun clearChatExecutionHost(hostId: String)

    // #136: there is deliberately no query that changes a chat's sandboxId. A chat is bound to the sandbox it was
    // created in for life; "New chat in another sandbox…" creates a new chat instead.

    /** How many chats belong to a sandbox (a sandbox's chats are deleted with it). */
    @Query("SELECT COUNT(*) FROM ai_chats WHERE sandboxId = :sandboxId")
    suspend fun countChatsInSandbox(sandboxId: String): Int

    @Query("DELETE FROM ai_chats WHERE id = :id")
    suspend fun deleteChat(id: String)

    // Messages
    @Query("SELECT * FROM ai_messages WHERE chatId = :chatId ORDER BY createdAt, rowid")
    fun observeMessages(chatId: String): Flow<List<AiMessageEntity>>

    @Insert
    suspend fun insertMessage(m: AiMessageEntity)

    @Query("UPDATE ai_messages SET content = :content WHERE id = :id")
    suspend fun updateMessageContent(id: String, content: String)

    @Update
    suspend fun updateMessage(message: AiMessageEntity)

    @Insert
    suspend fun insertMessages(messages: List<AiMessageEntity>)

    @Transaction
    suspend fun createChatWithMessages(chat: AiChatEntity, messages: List<AiMessageEntity>) {
        createChat(chat)
        if (messages.isNotEmpty()) insertMessages(messages)
    }

    @Query(
        """UPDATE ai_messages SET content = CASE WHEN content = '' THEN '(Stopped)'
           ELSE content || char(10) || char(10) || '(Stopped)' END, toolCallJson = :resultMarker
           WHERE chatId = :chatId AND role = 'ASSISTANT' AND toolCallJson = :marker""",
    )
    suspend fun stopDrafts(chatId: String, marker: String, resultMarker: String = "stopped")

    @Query(
        """SELECT createdAt FROM ai_messages WHERE chatId = :chatId AND role = 'ASSISTANT'
           AND toolCallJson = :marker ORDER BY createdAt DESC, rowid DESC LIMIT 1""",
    )
    suspend fun latestDraftTime(chatId: String, marker: String): Long?

    @Query("DELETE FROM ai_messages WHERE id = :id")
    suspend fun deleteMessage(id: String)

    @Transaction
    suspend fun recordToolRound(assistant: AiMessageEntity, results: List<AiMessageEntity>, next: AiMessageEntity) {
        updateMessage(assistant)
        insertMessages(results)
        insertMessage(next)
    }

    @Transaction
    suspend fun replaceDraft(draftId: String, messages: List<AiMessageEntity>) {
        deleteMessage(draftId)
        insertMessages(messages)
    }

    // Approvals
    @Query("SELECT * FROM ai_approvals WHERE actionId = :actionId")
    suspend fun getApproval(actionId: String): AiApprovalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setApproval(a: AiApprovalEntity)

    @Query("SELECT * FROM ai_approvals")
    fun observeApprovals(): Flow<List<AiApprovalEntity>>

    // Site rules, each in one sandbox (#25)
    @Query("SELECT * FROM ai_site_rules WHERE sandboxId = :sandboxId ORDER BY host, capability")
    suspend fun siteRules(sandboxId: String): List<AiSiteRuleEntity>

    @Query("SELECT * FROM ai_site_rules WHERE sandboxId = :sandboxId ORDER BY host, capability")
    fun observeSiteRules(sandboxId: String): Flow<List<AiSiteRuleEntity>>

    @Query("SELECT * FROM ai_site_rules ORDER BY sandboxId, host, capability")
    suspend fun allSiteRules(): List<AiSiteRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSiteRule(rule: AiSiteRuleEntity)

    /** Stores the rule under its canonical host; a host that can't be normalised is ignored. */
    suspend fun setSiteRule(rule: AiSiteRuleEntity) {
        val host = app.stillwater.ai.browser.SiteRules.normalizeHost(rule.host) ?: return
        insertSiteRule(rule.copy(host = host))
    }

    @Query("DELETE FROM ai_site_rules WHERE sandboxId = :sandboxId AND host = :host AND capability = :capability")
    suspend fun deleteSiteRuleRow(sandboxId: String, host: String, capability: String)

    /** Deletes by canonical host, matching how [setSiteRule] stores it. */
    suspend fun deleteSiteRule(sandboxId: String, host: String, capability: String) {
        deleteSiteRuleRow(sandboxId, app.stillwater.ai.browser.SiteRules.normalizeHost(host) ?: return, capability)
    }

    // Wipe
    @Query("DELETE FROM ai_messages") suspend fun deleteAllMessages()
    @Query("DELETE FROM ai_chats") suspend fun deleteAllChats()
    @Query("DELETE FROM ai_connections") suspend fun deleteAllConnections()
    @Query("DELETE FROM ai_approvals") suspend fun deleteAllApprovals()
    @Query("DELETE FROM ai_site_rules") suspend fun deleteAllSiteRules()
    @Query("DELETE FROM ai_sandboxes") suspend fun deleteAllSandboxes()
    @Query("DELETE FROM ai_sandbox_activity") suspend fun deleteAllSandboxActivity()

    @Query("DELETE FROM ai_harness_sessions") suspend fun deleteAllHarnessSessions()
    @Query("DELETE FROM ai_hosts") suspend fun deleteAllExecutionHosts()
    @Query("DELETE FROM ai_worktrees") suspend fun deleteAllWorktrees()

    @Transaction
    suspend fun wipeAll() {
        deleteAllHarnessSessions(); deleteAllExecutionHosts()
        deleteAllWorktrees()
        deleteAllMessages(); deleteAllChats(); deleteAllConnections(); deleteAllApprovals(); deleteAllSiteRules()
        deleteAllSandboxActivity()
        deleteAllSandboxes() // after the chats that reference them; Default is recreated on next use
    }
}
