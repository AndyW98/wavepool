package app.stillwater.ai.sandbox

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** A three-way switch for a sandbox capability; new sandboxes start [OFF]. */
enum class SandboxSwitch { OFF, ASK, ON }

/** The four capability settings of a sandbox, as one value (see [SandboxEntity]). */
data class SandboxSettings(
    val network: SandboxSwitch = SandboxSwitch.OFF,
    val libraryAccess: SandboxLibraryAccess = SandboxLibraryAccess.NONE,
    val codeExecution: SandboxSwitch = SandboxSwitch.OFF,
    val browser: Boolean = false,
) {
    companion object {
        /** What every new sandbox starts with: everything off. */
        val ALL_OFF = SandboxSettings()

        /** Everything on; nothing in the sandbox asks. */
        val ALL_ON = SandboxSettings(SandboxSwitch.ON, SandboxLibraryAccess.READ_WRITE, SandboxSwitch.ON, browser = true)
    }
}

/** How much of the owner's library a sandbox may touch; new sandboxes start with [NONE]. */
enum class SandboxLibraryAccess { NONE, READ_ONLY, READ_WRITE }

/**
 * An assistant sandbox: a named folder of its own under `filesDir/sandboxes/<folder>/` plus the
 * capability settings that apply to chats in it. Every setting defaults to off or none. [SandboxPolicy]
 * enforces them on every assistant tool call.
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

/** This sandbox's capability settings. */
val SandboxEntity.settings: SandboxSettings
    get() = SandboxSettings(network, libraryAccess, codeExecution, browser)

/** A copy of this sandbox with [settings] applied. */
fun SandboxEntity.withSettings(settings: SandboxSettings): SandboxEntity = copy(
    network = settings.network, libraryAccess = settings.libraryAccess,
    codeExecution = settings.codeExecution, browser = settings.browser,
)
