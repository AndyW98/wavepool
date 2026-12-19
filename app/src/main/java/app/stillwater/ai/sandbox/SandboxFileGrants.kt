package app.stillwater.ai.sandbox

import android.content.SharedPreferences
import app.stillwater.ai.workspace.SandboxPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Durable read exceptions for individual paths within a sandbox. The app owns a single instance. */
internal class SandboxFileGrants(private val preferences: SharedPreferences) {
    private val mutex = Mutex()
    private val snapshot = MutableStateFlow<Map<String, Set<String>>?>(null)

    suspend fun allows(sandboxId: String, path: String): Boolean =
        SandboxPath.isValid(path) && path in current()[sandboxId].orEmpty()

    suspend fun grant(sandboxId: String, path: String): Boolean {
        if (sandboxId.isBlank() || !SandboxPath.isValid(path)) return false
        return update { previous -> previous + (sandboxId to (previous[sandboxId].orEmpty() + path)) }
    }

    suspend fun revoke(sandboxId: String, path: String): Boolean {
        if (!SandboxPath.isValid(path)) return false
        return update(removesAccess = true) { previous ->
            val remaining = previous[sandboxId].orEmpty() - path
            if (remaining.isEmpty()) previous - sandboxId else previous + (sandboxId to remaining)
        }
    }

    suspend fun clearSandbox(sandboxId: String): Boolean = update(removesAccess = true) { it - sandboxId }

    suspend fun clear(): Boolean = update(removesAccess = true) { emptyMap() }

    fun paths(sandboxId: String): Flow<Set<String>> = flow {
        current()
        emitAll(snapshot.filterNotNull().map { it[sandboxId].orEmpty() }.distinctUntilChanged())
    }

    private suspend fun current(): Map<String, Set<String>> = withContext(Dispatchers.IO) {
        mutex.withLock { load() }
    }

    private suspend fun update(
        removesAccess: Boolean = false,
        change: (Map<String, Set<String>>) -> Map<String, Set<String>>,
    ): Boolean =
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                val updated = change(load())
                val saved = preferences.edit().putString(KEY, Json.encodeToString(updated)).commit()
                // A failed write must never add access or let revoked access continue in this process.
                if (saved || removesAccess) snapshot.value = updated
                saved
            }
        }

    private fun load(): Map<String, Set<String>> {
        return snapshot.value ?: runCatching {
            preferences.getString(KEY, null)?.let { Json.decodeFromString<Map<String, Set<String>>>(it) }.orEmpty()
                .mapValues { (_, paths) -> paths.filter(SandboxPath::isValid).toSet() }
        }.getOrDefault(emptyMap()).also { snapshot.value = it }
    }

    private companion object {
        const val KEY = "persistent_read_paths"
    }
}
