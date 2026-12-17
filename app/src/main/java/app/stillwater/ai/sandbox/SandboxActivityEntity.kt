package app.stillwater.ai.sandbox

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Who did something in a sandbox: the assistant (in a chat) or the owner by hand ("you"). */
enum class ActivityActor { ASSISTANT, OWNER }

/** What kind of activity a row records. */
enum class ActivityKind {
    /** One assistant tool call (a plugin's steps are rows of their own). */
    TOOL,
    /** One network request made by Python code. */
    NETWORK,
    /** One Python run: its duration and how many files it changed. */
    PYTHON_RUN,
    /** Something the owner did to the sandbox's files by hand (delete, copy). */
    FILE,
    /** #27: a file the browser downloaded into the sandbox's Downloads folder (by the owner or the assistant). */
    DOWNLOAD,
}

/** How it ended. */
enum class ActivityOutcome {
    DONE,
    /** The sandbox's settings refused it. */
    REFUSED,
    /** The owner said no (on the approval card, or with a Never approval). */
    DENIED,
    FAILED,
}

/**
 * One entry in a sandbox's activity log (#20). Never holds file contents, API keys or other secrets: [summary] and
 * [result] are short, redacted lines made by [SandboxActivityLog]. Rows go with their sandbox (foreign key cascade)
 * and with "Delete all AI data"; each sandbox keeps at most [SandboxActivityLog.KEEP_ENTRIES] rows and
 * [SandboxActivityLog.KEEP_DAYS] days.
 */
@Entity(
    tableName = "ai_sandbox_activity",
    foreignKeys = [ForeignKey(SandboxEntity::class, ["id"], ["sandboxId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["sandboxId", "at"])],
)
data class SandboxActivityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sandboxId: String,
    val at: Long,
    val actor: ActivityActor,
    val kind: ActivityKind,
    /** The chat the assistant was in; null for the owner's own actions. Not a foreign key: the log outlives a chat. */
    val chatId: String?,
    /** The tool id, the HTTP method, "python", "browser_download", or the owner's action ("delete", "copy_to_library", "copy_to_sandbox"). */
    val action: String,
    /** A short, redacted summary of the arguments (a path, a host and path, …). */
    val summary: String,
    val outcome: ActivityOutcome,
    /** A short, redacted result line. */
    val result: String,
    /** How long a Python run took; null for other rows. */
    val durationMs: Long? = null,
    /** How many files a Python run changed or deleted; null for other rows. */
    val filesChanged: Int? = null,
)
