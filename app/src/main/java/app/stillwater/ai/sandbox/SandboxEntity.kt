package app.stillwater.ai.sandbox

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** A three-way switch for a sandbox capability; new sandboxes start [OFF]. */
enum class SandboxSwitch { OFF, ASK, ON }

/** How much of the owner's library a sandbox may touch; new sandboxes start with [NONE]. */
enum class SandboxLibraryAccess { NONE, READ_ONLY, READ_WRITE }

/**
 * An assistant sandbox: a named folder of its own under `filesDir/sandboxes/<folder>/` plus the
 * capability settings that apply to chats in it. Every setting defaults to off or none. The settings are
 * stored here; the policy check that enforces them is a separate step.
 */
@Entity(tableName = "ai_sandboxes")
data class SandboxEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Directory name under the sandboxes root; a single safe path segment (see [Sandboxes.validFolderName]). */
    val folder: String,
    val createdAt: Long,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "OFF") val network: SandboxSwitch = SandboxSwitch.OFF,
    @ColumnInfo(defaultValue = "NONE") val libraryAccess: SandboxLibraryAccess = SandboxLibraryAccess.NONE,
    @ColumnInfo(defaultValue = "OFF") val codeExecution: SandboxSwitch = SandboxSwitch.OFF,
    @ColumnInfo(defaultValue = "0") val browser: Boolean = false,
)
