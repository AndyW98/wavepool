package app.stillwater.ai.harness

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * The external harness session a chat talks to (#128), so the next message, a reconnect or a restart of the app goes
 * on in the same session from [cursor] ([ResumeCursor.encode]). Kept per chat and dropped when the chat's host or
 * harness changes, or the session can't be attached any more.
 */
@Entity(tableName = "ai_harness_sessions")
data class HarnessSessionEntity(
    @PrimaryKey val chatId: String,
    val hostId: String,
    val harnessId: String,
    val sessionId: String,
    val cursor: String,
    /**
     * A prompt was sent and its turn hasn't ended yet. If the app stops in between, the rest of that turn would be
     * replayed into the next reply, so the next message interrupts the old turn and starts a new session instead.
     */
    val turnOpen: Boolean,
    val updatedAt: Long,
)

/**
 * A host set up on this device (#78 paired desktop or homelab, #77 Termux): where its harness server answers, the
 * folder its sandboxes live under and, for a remote host, the certificate fingerprint pinned at pairing. The server's
 * password is stored encrypted with `AiKeyStore` ([passwordCipher], bound to `host:<id>`).
 */
@Entity(tableName = "ai_hosts")
data class ExecutionHostEntity(
    @PrimaryKey val id: String,
    /** A [HostKind] name: `REMOTE` or `TERMUX`. */
    val kind: String,
    val name: String,
    /** The harness server's base address, e.g. `https://homelab.local:4096` or `http://127.0.0.1:4096`. */
    val url: String,
    /** The absolute folder on the host that holds a folder per sandbox. */
    val workspaceRoot: String,
    /** The SHA-256 fingerprint of the host's certificate; null for a server on this device. */
    val fingerprint: String?,
    val passwordCipher: ByteArray?,
    val createdAt: Long,
) {
    override fun equals(other: Any?): Boolean = other is ExecutionHostEntity && id == other.id && kind == other.kind &&
        name == other.name && url == other.url && workspaceRoot == other.workspaceRoot && fingerprint == other.fingerprint &&
        passwordCipher.contentEqualsNullable(other.passwordCipher) && createdAt == other.createdAt

    override fun hashCode(): Int = id.hashCode()

    private fun ByteArray?.contentEqualsNullable(other: ByteArray?) =
        if (this == null || other == null) this === other else contentEquals(other)
}

@Dao
interface HarnessDao {
    @Query("SELECT * FROM ai_harness_sessions WHERE chatId = :chatId")
    suspend fun session(chatId: String): HarnessSessionEntity?

    @Upsert
    suspend fun saveSession(session: HarnessSessionEntity)

    @Query(
        "UPDATE ai_harness_sessions SET cursor = :cursor, turnOpen = :turnOpen, updatedAt = :at " +
            "WHERE chatId = :chatId AND sessionId = :sessionId",
    )
    suspend fun saveCursor(chatId: String, sessionId: String, cursor: String, turnOpen: Boolean, at: Long)

    @Query("DELETE FROM ai_harness_sessions WHERE chatId = :chatId")
    suspend fun forgetSession(chatId: String)

    @Query("DELETE FROM ai_harness_sessions WHERE hostId = :hostId")
    suspend fun forgetSessionsOn(hostId: String)

    @Query("SELECT * FROM ai_hosts ORDER BY createdAt")
    fun observeHosts(): Flow<List<ExecutionHostEntity>>

    @Query("SELECT * FROM ai_hosts ORDER BY createdAt")
    suspend fun hosts(): List<ExecutionHostEntity>

    @Query("SELECT * FROM ai_hosts WHERE id = :id")
    suspend fun host(id: String): ExecutionHostEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveHost(host: ExecutionHostEntity)

    @Query("DELETE FROM ai_hosts WHERE id = :id")
    suspend fun deleteHost(id: String)

    @Query("DELETE FROM ai_hosts")
    suspend fun deleteAllHosts()

    @Query("DELETE FROM ai_harness_sessions")
    suspend fun deleteAllSessions()
}
