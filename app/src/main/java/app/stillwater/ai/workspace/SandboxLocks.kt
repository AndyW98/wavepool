package app.stillwater.ai.workspace

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * One lock per sandbox folder, shared by everything that changes sandbox files: the assistant's tools and
 * Python ([AiWorkspace]) and the file manager's Sandboxes view. Keyed by the folder's canonical path, so two
 * spellings of the same folder share a lock, while different sandboxes never wait for each other.
 * `AppContainer` holds the one instance.
 */
internal class SandboxLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Runs [block] holding [folder]'s lock (suspends while the assistant or another change holds it). */
    suspend fun <T> withLock(folder: File, block: suspend () -> T): T {
        val key = withContext(Dispatchers.IO) { folder.canonicalPath }
        return locks.getOrPut(key) { Mutex() }.withLock { block() }
    }

    /** Whether [folder]'s lock is held right now (for tests and to say "waiting for the assistant"). */
    suspend fun isLocked(folder: File): Boolean {
        val key = withContext(Dispatchers.IO) { folder.canonicalPath }
        return locks[key]?.isLocked == true
    }
}
