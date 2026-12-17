package app.stillwater.ai.sandbox

import android.content.SharedPreferences
import android.util.Log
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
 * folder. A chat whose `sandboxId` is null belongs to the Default sandbox.
 */
class Sandboxes(
    private val dao: SandboxDao,
    private val root: File,
    /** The pre-sandbox workspace ("assistant_workspace" preferences), migrated once into Default. */
    private val legacyWorkspace: SharedPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val lock = Mutex()

    fun observe(): Flow<List<SandboxEntity>> = dao.observeAll()

    suspend fun all(): List<SandboxEntity> { ensureDefault(); return dao.all() }

    suspend fun get(id: String): SandboxEntity? = dao.get(id)

    /** The sandbox a chat belongs to: null or an unknown id means Default. */
    suspend fun forChat(sandboxId: String?): SandboxEntity =
        sandboxId?.let { dao.get(it) } ?: ensureDefault()

    /** The Default sandbox, created (with its folder, and the legacy workspace moved in) if missing. */
    suspend fun ensureDefault(): SandboxEntity = lock.withLock {
        val now = clock()
        dao.insertIfAbsent(SandboxEntity(DEFAULT_ID, DEFAULT_NAME, DEFAULT_ID, createdAt = now, updatedAt = now))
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

    /** A new sandbox with every setting off and an empty folder of its own. */
    suspend fun create(name: String): SandboxEntity {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "A sandbox needs a name" }
        val id = newId()
        val now = clock()
        val sandbox = SandboxEntity(id, clean, folder = id, createdAt = now, updatedAt = now)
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

    /** Deletes a sandbox, its chats (cascade) and its folder. The Default sandbox can't be deleted. */
    suspend fun delete(id: String) {
        require(id != DEFAULT_ID) { "The Default sandbox can't be deleted" }
        val sandbox = dao.get(id) ?: return
        dao.delete(id)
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

        /** One path segment: letters, digits, `-` and `_`, never `.` or `..`. */
        fun validFolderName(name: String) = folderName.matches(name)
        private fun validLegacyName(name: String) = legacyName.matches(name)
    }
}
