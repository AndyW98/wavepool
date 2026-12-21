package app.stillwater.ai.sandbox

import android.content.SharedPreferences
import android.util.Log
import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.browser.BrowserSandbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * The assistant's sandboxes: rows in `ai_sandboxes` and one folder each under [root]
 * (`filesDir/sandboxes/<folder>/`). The database is the source of truth; folders follow it.
 *
 * The Default sandbox (id [DEFAULT_ID]) always exists: [ensureDefault] creates it on first use, including
 * after an upgrade or after "Delete all AI data", and moves the old SharedPreferences workspace into its
 * folder. Chats are bound to their sandbox for life (#136) and store Default's id explicitly; a null `sandboxId`
 * (only in rows from before database 28) still means Default. When Default is created its
 * settings come from [defaultSettings] (see [seedDefault]), so the assistant keeps what it could do before
 * sandboxes existed; every other new sandbox starts with everything off.
 */
class Sandboxes(
    private val dao: SandboxDao,
    private val root: File,
    /** The pre-sandbox workspace ("assistant_workspace" preferences), migrated once into Default. */
    private val legacyWorkspace: SharedPreferences,
    /** Settings for the Default sandbox, read once when the row is created. */
    private val defaultSettings: () -> SandboxSettings = { SandboxSettings.ALL_OFF },
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /**
     * #25: called after a sandbox's row (and its site rules) is deleted, to delete its browser profile. `AppContainer`
     * passes [app.stillwater.ai.browser.BrowserSession.forget] on the main thread.
     */
    private val onDeleted: suspend (SandboxEntity) -> Unit = {},
) {
    private val lock = Mutex()

    fun observe(): Flow<List<SandboxEntity>> = dao.observeAll()

    suspend fun all(): List<SandboxEntity> { ensureDefault(); return dao.all() }

    suspend fun get(id: String): SandboxEntity? = dao.get(id)

    /** One sandbox, updated as its name or settings change; null once it is deleted. */
    fun observe(id: String): Flow<SandboxEntity?> = dao.observe(id)

    /**
     * #136: whether a chat's sandbox no longer exists. Such a chat is read-only: its tools get nothing (see
     * [settingsForChat]) and it can't send; the owner continues in a new chat. Null and Default are never removed.
     */
    suspend fun isRemoved(sandboxId: String?): Boolean =
        sandboxId != null && sandboxId != DEFAULT_ID && dao.get(sandboxId) == null

    /** The sandbox a chat belongs to: null or an unknown id means Default. For what to show, never for enforcement. */
    suspend fun forChat(sandboxId: String?): SandboxEntity =
        sandboxId?.let { dao.get(it) } ?: ensureDefault()

    /**
     * The settings a chat's tool calls are checked against, read on every check. Null (or [DEFAULT_ID]) is
     * Default. An id that no longer exists, e.g. a sandbox deleted after the chat's row was read, gets
     * [SandboxSettings.ALL_OFF], never Default's settings: enforcement fails closed, unlike [forChat], which
     * the UI uses to pick what to show.
     */
    suspend fun settingsForChat(sandboxId: String?): SandboxSettings =
        if (sandboxId == null || sandboxId == DEFAULT_ID) ensureDefault().settings
        else dao.get(sandboxId)?.settings ?: SandboxSettings.ALL_OFF

    suspend fun defaultConnectionForChat(sandboxId: String?): String? =
        dao.get(sandboxId ?: DEFAULT_ID)?.defaultConnectionId

    suspend fun setDefaultConnection(id: String, connectionId: String?) =
        dao.setDefaultConnection(id, connectionId, clock())

    suspend fun executionTargetForChat(sandboxId: String?): ExecutionTarget? {
        val sandbox = if (sandboxId == null || sandboxId == DEFAULT_ID) ensureDefault() else dao.get(sandboxId) ?: return null
        val builtIn = ExecutionTarget.BUILT_IN
        return ExecutionTarget(
            sandbox.executionHostId ?: builtIn.hostId,
            sandbox.harnessId ?: builtIn.harnessId,
        )
    }

    /** The folder a chat's tools use, like [settingsForChat]: Default's for null, none for a sandbox that no longer exists. */
    suspend fun folderForChat(sandboxId: String?): File? =
        if (sandboxId == null || sandboxId == DEFAULT_ID) defaultFolder()
        else dao.get(sandboxId)?.let(::folderOf)

    /**
     * #25: the sandbox a chat's browser calls run in, like [folderForChat]: Default for null, none for a sandbox
     * that no longer exists (browser calls are then refused).
     */
    suspend fun browserSandboxForChat(sandboxId: String?): BrowserSandbox? =
        if (sandboxId == null || sandboxId == DEFAULT_ID) ensureDefault().browserSandbox()
        else dao.get(sandboxId)?.browserSandbox()

    /** The Default sandbox, created (with its folder, and the legacy workspace moved in) if missing. */
    suspend fun ensureDefault(): SandboxEntity = lock.withLock {
        val now = clock()
        if (dao.get(DEFAULT_ID) == null) {
            val fresh = SandboxEntity(DEFAULT_ID, DEFAULT_NAME, DEFAULT_ID, createdAt = now, updatedAt = now)
            dao.insertIfAbsent(fresh.withSettings(defaultSettings()))
        }
        val sandbox = checkNotNull(dao.get(DEFAULT_ID))
        withContext(Dispatchers.IO) {
            val dir = folderOf(sandbox).apply { mkdirs() }
            migrateLegacyWorkspace(dir)
        }
        sandbox
    }

    /** The folder of [sandbox]; not created here. */
    fun folderOf(sandbox: SandboxEntity): File {
        require(validFolderName(sandbox.folder)) { "Invalid sandbox folder" }
        return File(root, sandbox.folder)
    }

    /** The Default sandbox's folder, created if missing. */
    suspend fun defaultFolder(): File = folderOf(ensureDefault())

    /**
     * A new sandbox and an empty folder of its own. With no [config] every setting is off; otherwise the chosen
     * settings, where it runs and its default model are written in the same insert as the sandbox (#157).
     */
    suspend fun create(name: String, config: NewSandboxConfig = NewSandboxConfig()): SandboxEntity {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "A sandbox needs a name" }
        val id = newId()
        val now = clock()
        val target = config.target?.takeIf { it != ExecutionTarget.BUILT_IN }
        val sandbox = SandboxEntity(
            id, clean, folder = id, createdAt = now, updatedAt = now,
            executionHostId = target?.hostId, harnessId = target?.harnessId,
            defaultConnectionId = config.defaultConnectionId,
        ).withSettings(config.settings)
        folderOf(sandbox) // validates the folder name before anything is written
        dao.insert(sandbox)
        withContext(Dispatchers.IO) { folderOf(sandbox).mkdirs() }
        return sandbox
    }

    suspend fun rename(id: String, name: String) {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "A sandbox needs a name" }
        dao.rename(id, clean, clock())
    }

    suspend fun setNetwork(id: String, network: SandboxSwitch) = dao.setNetwork(id, network, clock())

    suspend fun setLibraryAccess(id: String, access: SandboxLibraryAccess) = dao.setLibraryAccess(id, access, clock())

    suspend fun setCodeExecution(id: String, codeExecution: SandboxSwitch) =
        dao.setCodeExecution(id, codeExecution, clock())

    suspend fun setBrowser(id: String, browser: Boolean) = dao.setBrowser(id, browser, clock())

    /** #24: whether chats in the sandbox may use only the on-device model. */
    suspend fun setOnDeviceOnly(id: String, onDeviceOnly: Boolean) = dao.setOnDeviceOnly(id, onDeviceOnly, clock())

    /** #86/#88: whether the sandbox's assistant may read (and later act on) the phone's screen. */
    suspend fun setPhoneControl(id: String, grant: PhoneControlGrant) {
        if (id == DEFAULT_ID) ensureDefault()
        dao.setPhoneControl(id, grant, clock())
    }

    /** #86: turns phone control off in every sandbox (the notification's Stop); returns how many sandboxes changed. */
    suspend fun revokeAllPhoneControl(): Int = dao.revokeAllPhoneControl(clock())

    /** #86: whether any sandbox grants phone control. */
    fun observeAnyPhoneControl(): Flow<Boolean> = dao.observeAnyPhoneControl()

    /** #128: where the sandbox's chats run; [ExecutionTarget.BUILT_IN] (or null) is stored as null, the default. */
    suspend fun setExecutionTarget(id: String, target: ExecutionTarget?) {
        val stored = target?.takeIf { it != ExecutionTarget.BUILT_IN }
        if (id == DEFAULT_ID) ensureDefault()
        dao.setExecutionTarget(id, stored?.hostId, stored?.harnessId, clock())
    }

    /** #78: sandboxes on a removed host go back to the built-in target. */
    suspend fun clearExecutionHost(hostId: String) = dao.clearExecutionHost(hostId, clock())

    /**
     * Deletes a sandbox, its site rules, its folder and its browser profile (#25), and its chats when [deleteChats]
     * (the default). Kept chats are never moved to another sandbox (#136): they keep the deleted id, so
     * [isRemoved] is true for them and they are read-only. The Default sandbox can't be deleted.
     */
    suspend fun delete(id: String, deleteChats: Boolean = true) {
        require(id != DEFAULT_ID) { "The Default sandbox can't be deleted" }
        val sandbox = dao.get(id) ?: return
        dao.delete(id, deleteChats)
        // Close owner shells and forget other per-sandbox resources before the folder disappears (#105).
        onDeleted(sandbox)
        withContext(Dispatchers.IO) { folderOf(sandbox).deleteRecursively() }
    }

    /**
     * The on-device part of "Delete all AI data": every sandbox folder and the legacy workspace.
     * The rows are deleted by the AI data wipe; Default comes back empty on next use.
     */
    fun deleteAllFiles() {
        root.deleteRecursively()
        legacyWorkspace.edit().clear().commit()
    }

    /** Copies the old JSON workspace into [dir] as files (never overwriting), then forgets it. */
    private fun migrateLegacyWorkspace(dir: File) {
        val json = legacyWorkspace.getString(LEGACY_KEY, null) ?: return
        val files = try {
            Json.decodeFromString<Map<String, String>>(json)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Dropping an unreadable legacy workspace", e)
            emptyMap()
        }
        for ((name, text) in files) {
            if (!validLegacyName(name)) continue
            val target = File(dir, name)
            if (!target.exists()) target.writeText(text)
        }
        legacyWorkspace.edit().remove(LEGACY_KEY).commit()
    }

    companion object {
        const val DEFAULT_ID = "default"
        const val DEFAULT_NAME = "Default"
        internal const val LEGACY_KEY = "files"
        private const val TAG = "Sandboxes"
        private val folderName = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
        private val legacyName = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

        /**
         * The Default sandbox's settings when it is first created, from the assistant's settings before
         * sandboxes existed, so that enforcing per-sandbox settings doesn't silently take anything away. The two
         * global switches no longer exist; `AppContainer` passes their stored values
         * (`AiSettings.legacyPythonSandbox`/`legacySandboxNetwork`, false when never set):
         * - code execution is on when the global "Python sandbox" was on (each run still needs its approval);
         * - network is on when "Sandbox network access" was also on, otherwise Ask each time: since #26 the browser
         *   needs Network, so Off would take the browser away; Ask lets it work, asking once per new site in a session
         *   (and code, if it runs, asks before each request);
         * - library access is read and write: searching and opening files and queueing downloads into the
         *   library were always offered (queueing is a write and keeps its Ask approval);
         * - the browser is on: it was always offered while AI is on (where Android System WebView works).
         * With the global settings at their defaults (new installs, or after "Delete all AI data") that gives
         * code off, network ask each time, library read and write, browser on. An existing Default row keeps its settings.
         */
        fun seedDefault(pythonEnabled: Boolean, pythonNetwork: Boolean) = SandboxSettings(
            network = if (pythonEnabled && pythonNetwork) SandboxSwitch.ON else SandboxSwitch.ASK,
            libraryAccess = SandboxLibraryAccess.READ_WRITE,
            codeExecution = if (pythonEnabled) SandboxSwitch.ON else SandboxSwitch.OFF,
            browser = true,
        )

        /** One path segment: letters, digits, `-` and `_`, never `.` or `..`. */
        fun validFolderName(name: String) = folderName.matches(name)
        private fun validLegacyName(name: String) = legacyName.matches(name)
    }
}

/** #25: this sandbox for the browser, with its own WebView profile (see [BrowserSandbox.profileName]). */
fun SandboxEntity.browserSandbox() = BrowserSandbox(id, name, BrowserSandbox.profileName(id, createdAt))
