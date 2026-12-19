package app.stillwater.ai.hosts

import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * #80: execution hosts (rows in `ai_hosts`) and the host and harness each sandbox and chat thread uses.
 *
 * The hierarchy is host, then sandbox, then thread: a sandbox names a default host and harness (null = the app's),
 * and each chat inherits them unless it overrides either one. [environmentFor] resolves that for a chat; ChatSession
 * checks it before every reply and refuses a thread its harness or host can't run ([ThreadEnvironment.refusal]).
 *
 * The built-in host ([THIS_DEVICE_ID], "This phone") always exists: [ensureBuiltIn] creates it on first use, including
 * after "Delete all AI data". It can't be deleted. Other hosts come with #77 (on-device processes) and #78 (the owner's
 * own machines); deleting one sends the sandboxes and chats that named it back to inheriting.
 */
class ExecutionHosts(
    private val dao: HostDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val lock = Mutex()

    /** Every host, the built-in one first (it is created when this is first collected). */
    fun observe(): Flow<List<ExecutionHostEntity>> = dao.observeAll().onStart { ensureBuiltIn() }

    suspend fun all(): List<ExecutionHostEntity> { ensureBuiltIn(); return dao.all() }

    suspend fun get(id: String): ExecutionHostEntity? =
        if (id == THIS_DEVICE_ID) ensureBuiltIn() else dao.get(id)

    /** The built-in host, created if missing. */
    suspend fun ensureBuiltIn(): ExecutionHostEntity = lock.withLock {
        dao.get(THIS_DEVICE_ID) ?: run {
            val now = clock()
            dao.insertIfAbsent(ExecutionHostEntity(THIS_DEVICE_ID, THIS_DEVICE_NAME, HostKind.THIS_DEVICE.name, now, now))
            checkNotNull(dao.get(THIS_DEVICE_ID))
        }
    }

    /** Adds a host. No kind but [HostKind.THIS_DEVICE] exists yet; #77 and #78 add theirs and the UI for it. */
    internal suspend fun add(name: String, kind: String): ExecutionHostEntity {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "A host needs a name" }
        val now = clock()
        return ExecutionHostEntity(newId(), clean, kind, now, now).also { dao.insert(it) }
    }

    /** Deletes a host; sandboxes and chats that named it inherit again. The built-in host can't be deleted. */
    suspend fun delete(id: String) {
        require(id != THIS_DEVICE_ID) { "This phone can't be removed" }
        dao.delete(id)
    }

    /** The host and harness [chat] runs with, after inheriting from [sandbox] (its sandbox; null = none, app defaults). */
    suspend fun environmentFor(chat: AiChatEntity, sandbox: SandboxEntity?): ThreadEnvironment {
        val hostId = chat.hostId ?: sandbox?.defaultHostId ?: THIS_DEVICE_ID
        val host = get(hostId)
        return ThreadEnvironment.resolve(chat.hostId, chat.harness, sandbox?.defaultHostId, sandbox?.defaultHarness) {
            host?.takeIf { it.id == hostId }
        }
    }

    /** What a sandbox's chats run with by default: null for either means the app's default. */
    suspend fun setSandboxDefaults(sandboxId: String, hostId: String?, harness: AgentHarness?) {
        hostId?.let { requireHost(it) }
        dao.setSandboxDefaults(sandboxId, hostId, harness?.id, clock())
    }

    /** A chat thread's own host and harness: null for either inherits the sandbox's. Applies from the next reply. */
    suspend fun setChatOverrides(chatId: String, hostId: String?, harness: AgentHarness?) {
        hostId?.let { requireHost(it) }
        dao.setChatOverrides(chatId, hostId, harness?.id)
    }

    private suspend fun requireHost(id: String) = requireNotNull(get(id)) { "No such host" }

    companion object {
        const val THIS_DEVICE_ID = "this-device"
        const val THIS_DEVICE_NAME = "This phone"
    }
}
