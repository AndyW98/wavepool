package app.stillwater.ai.sandbox

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** A three-way switch for a sandbox capability; new sandboxes start [OFF]. */
enum class SandboxSwitch { OFF, ASK, ON }

/** The settings of a sandbox, as one value (see [SandboxEntity]). */
data class SandboxSettings(
    val network: SandboxSwitch = SandboxSwitch.OFF,
    val libraryAccess: SandboxLibraryAccess = SandboxLibraryAccess.NONE,
    val codeExecution: SandboxSwitch = SandboxSwitch.OFF,
    val browser: Boolean = false,
    /**
     * #24: chats in this sandbox use only the on-device model, so no chat, speech or read-aloud request goes to
     * a cloud or HTTP provider (see [OnDeviceOnly]). Independent of [network], which is about code. Off by default.
     */
    val onDeviceOnly: Boolean = false,
) {
    companion object {
        /** What every new sandbox starts with: everything off. */
        val ALL_OFF = SandboxSettings()

        /** Everything on; nothing in the sandbox asks; any model may be used. */
        val ALL_ON = SandboxSettings(SandboxSwitch.ON, SandboxLibraryAccess.READ_WRITE, SandboxSwitch.ON, browser = true)
    }
}

/** How much of the owner's library a sandbox may touch; new sandboxes start with [NONE]. */
enum class SandboxLibraryAccess { NONE, READ_ONLY, READ_WRITE }

/**
 * An assistant sandbox: a named folder of its own under `filesDir/sandboxes/<folder>/` plus the
 * capability settings that apply to chats in it. Every setting defaults to off or none. [SandboxPolicy]
 * enforces them on every assistant tool call; [OnDeviceOnly] enforces [onDeviceOnly] on every model request.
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
    /** See [SandboxSettings.onDeviceOnly]. */
    @ColumnInfo(defaultValue = "0") val onDeviceOnly: Boolean = false,
    /** #80: the host this sandbox's chats run on unless a chat picks its own; null is This phone. */
    val defaultHostId: String? = null,
    /** #80: the harness (an AgentHarness id) this sandbox's chats run in unless a chat picks its own; null is the default. */
    val defaultHarness: String? = null,
)

/** This sandbox's capability settings. */
val SandboxEntity.settings: SandboxSettings
    get() = SandboxSettings(network, libraryAccess, codeExecution, browser, onDeviceOnly)

/** A copy of this sandbox with [settings] applied. */
fun SandboxEntity.withSettings(settings: SandboxSettings): SandboxEntity = copy(
    network = settings.network, libraryAccess = settings.libraryAccess,
    codeExecution = settings.codeExecution, browser = settings.browser, onDeviceOnly = settings.onDeviceOnly,
)
