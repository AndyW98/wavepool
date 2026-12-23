package app.stillwater.ai.worktree

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.stillwater.ai.data.AiChatEntity

/** Where a chat's worktree is. [ACTIVE] until it is merged or explicitly removed. */
enum class WorktreeState(val label: String) {
    ACTIVE("Active"),
    MERGED("Merged"),
    REMOVED("Removed"),
}

/**
 * What the last check found between the worktree's branch and its base branch. [CLEAN] and [CONFLICT] are
 * the result of `git merge-tree --write-tree`; [MERGED] means the branch's commits are already in the base
 * branch; [UNAVAILABLE] means the branch, the base branch or Git couldn't be read. [UNKNOWN] is an older
 * Git that doesn't support that probe.
 */
enum class WorktreeMergeStatus(val label: String) {
    UNKNOWN("Not checked"),
    CLEAN("Clean"),
    CONFLICT("Conflict"),
    MERGED("Merged"),
    UNAVAILABLE("Unavailable"),
}

/**
 * #84: a Git worktree for one chat, a folder inside its sandbox folder
 * (`<sandbox>/.worktrees/<chatId>`) on its own branch (`wavepool/<chatId>`). Parallel tasks use these so two
 * chats can edit the same repository without stepping on each other; **a worktree is not a security boundary**.
 * The sandbox folder's settings, approvals and activity log still apply to every tool call, and
 * [WorktreeRules] keeps the path inside the sandbox folder.
 *
 * The row goes when its chat goes (foreign key cascade), including when the chat's sandbox is deleted. The
 * worktree folder and branch are removed only by an explicit [Worktrees.remove]; deleting a chat or sandbox
 * leaves them on disk.
 */
@Entity(
    tableName = "ai_worktrees",
    foreignKeys = [ForeignKey(AiChatEntity::class, ["id"], ["chatId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("sandboxId")],
)
data class WorktreeEntity(
    /** One worktree per chat: deleting the chat deletes this row. */
    @PrimaryKey val chatId: String,
    val sandboxId: String,
    /** The branch checked out in the worktree, e.g. `wavepool/<chatId>`. */
    val branch: String,
    /** The branch the worktree branches from and merges back into. */
    val baseBranch: String,
    /** Relative to the sandbox folder, e.g. `.worktrees/<chatId>`; the file manager hides dot-folders. */
    val path: String,
    val createdAt: Long,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "ACTIVE") val state: WorktreeState = WorktreeState.ACTIVE,
    @ColumnInfo(defaultValue = "UNKNOWN") val mergeStatus: WorktreeMergeStatus = WorktreeMergeStatus.UNKNOWN,
    /** #164: the execution host whose folder holds the worktree; null for this phone. */
    val hostId: String? = null,
)
