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
    /** #86/#88: whether the assistant may read (and later act on) the phone's screen. Off by default. */
    val phoneControl: PhoneControlGrant = PhoneControlGrant.OFF,
) {
    companion object {
        /** What every new sandbox starts with: everything off. */
        val ALL_OFF = SandboxSettings()

        /**
         * Everything on; nothing in the sandbox asks; any model may be used. Phone control stays [PhoneControlGrant.OFF]:
         * it is never implied by "everything", only granted on its own.
         */
        val ALL_ON = SandboxSettings(SandboxSwitch.ON, SandboxLibraryAccess.READ_WRITE, SandboxSwitch.ON, browser = true)
    }
}

/**
 * #157: everything the create flow can choose besides the name; the default is what a quick create gets (every
 * setting off, runs on this phone, the app's default model).
 */
data class NewSandboxConfig(
    val settings: SandboxSettings = SandboxSettings.ALL_OFF,
    /** Null (or [ExecutionTarget.BUILT_IN]) runs on this phone. */
    val target: app.stillwater.ai.agent.ExecutionTarget? = null,
    /** Null follows the app default. */
    val defaultConnectionId: String? = null,
)

/**
 * #86/#88: how much of the phone a sandbox's assistant may use through Wave Pool's accessibility service. New
 * sandboxes start [OFF]; [READ] allows reading the screen only; [READ_AND_ACT] also allows the action tools (#87).
 */
enum class PhoneControlGrant { OFF, READ, READ_AND_ACT }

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
    /** See [SandboxSettings.phoneControl] (database 30). */
    @ColumnInfo(defaultValue = "OFF") val phoneControl: PhoneControlGrant = PhoneControlGrant.OFF,
    /** Null uses the built-in execution host or harness. */
    val executionHostId: String? = null,
    val harnessId: String? = null,
    /** Null follows the app default. A chat can override this within the sandbox model policy. */
    val defaultConnectionId: String? = null,
)

/** This sandbox's capability settings. */
val SandboxEntity.settings: SandboxSettings
    get() = SandboxSettings(network, libraryAccess, codeExecution, browser, onDeviceOnly, phoneControl)

/** A copy of this sandbox with [settings] applied. */
fun SandboxEntity.withSettings(settings: SandboxSettings): SandboxEntity = copy(
    network = settings.network, libraryAccess = settings.libraryAccess,
    codeExecution = settings.codeExecution, browser = settings.browser, onDeviceOnly = settings.onDeviceOnly,
    phoneControl = settings.phoneControl,
)
