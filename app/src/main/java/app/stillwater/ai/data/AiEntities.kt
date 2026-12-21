package app.stillwater.ai.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class AiProviderType { OPENAI_COMPATIBLE, ON_DEVICE }
enum class AiRole { SYSTEM, USER, ASSISTANT, TOOL }
enum class AiTier { ASK, ALLOW, NEVER }

/** A model endpoint. [encryptedKey] is Tink ciphertext (connection id as associated data), never plain text. */
@Entity(tableName = "ai_connections")
data class AiConnectionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val providerType: AiProviderType,
    val baseUrl: String,
    val model: String,
    val encryptedKey: ByteArray?,
    val canSeeImages: Boolean = false,
    val canUseTools: Boolean = true,
    val isDefault: Boolean,
    val createdAt: Long,
    val contextWindowTokens: Int? = null,
) {
    override fun equals(other: Any?): Boolean =
        this === other || other is AiConnectionEntity &&
            id == other.id && name == other.name && providerType == other.providerType &&
            baseUrl == other.baseUrl && model == other.model && encryptedKey.contentEquals(other.encryptedKey) &&
            canSeeImages == other.canSeeImages && canUseTools == other.canUseTools &&
            isDefault == other.isDefault && createdAt == other.createdAt && contextWindowTokens == other.contextWindowTokens

    override fun hashCode(): Int = java.util.Objects.hash(
        id, name, providerType, baseUrl, model, encryptedKey.contentHashCode(),
        canSeeImages, canUseTools, isDefault, createdAt, contextWindowTokens,
    )

    override fun toString(): String = "AiConnectionEntity(id=$id)"
}

@Entity(
    tableName = "ai_chats",
    foreignKeys = [
        ForeignKey(AiConnectionEntity::class, ["id"], ["connectionId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("connectionId"), Index("sandboxId")],
)
data class AiChatEntity(
    @PrimaryKey val id: String,
    val title: String,
    val connectionId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    /** Per-chat system prompt override; null uses the owner's custom instructions. */
    val systemPrompt: String? = null,
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,
    val collectionJson: String? = null,
    /**
     * The sandbox this chat is bound to, written once when the chat is created and never changed (#136). New chats
     * always get an explicit id ([app.stillwater.ai.sandbox.Sandboxes.DEFAULT_ID] for Default) and migration 27 → 28
     * wrote it into older rows; readers still treat null as Default. No foreign key (30 → 31): the owner may keep a deleted sandbox's chats, which
     * keep the dangling id and show as "Sandbox removed" (read-only). [app.stillwater.ai.sandbox.Sandboxes.delete]
     * deletes the chats itself when asked to.
     */
    val sandboxId: String? = null,
    /** A null override inherits the sandbox selection. */
    val executionHostId: String? = null,
    val harnessId: String? = null,
)

@Entity(
    tableName = "ai_messages",
    foreignKeys = [ForeignKey(AiChatEntity::class, ["id"], ["chatId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("chatId")],
)
data class AiMessageEntity(
    @PrimaryKey val id: String,
    val chatId: String,
    val role: AiRole,
    val content: String,
    val toolCallJson: String?,
    val createdAt: Long,
)

@Entity(tableName = "ai_approvals")
data class AiApprovalEntity(@PrimaryKey val actionId: String, val tier: AiTier)

/**
 * A per-site override of a browser capability tier in one sandbox (#25); [host] also covers its subdomains.
 * Rules never apply outside their [sandboxId]; deleting the sandbox deletes them ([app.stillwater.ai.sandbox.Sandboxes.delete]).
 * Rules from before #25 moved into the Default sandbox (the column default).
 */
@Entity(tableName = "ai_site_rules", primaryKeys = ["sandboxId", "host", "capability"])
data class AiSiteRuleEntity(
    val host: String,
    val capability: String,
    val tier: AiTier,
    @ColumnInfo(defaultValue = "default") val sandboxId: String = app.stillwater.ai.sandbox.Sandboxes.DEFAULT_ID,
)
