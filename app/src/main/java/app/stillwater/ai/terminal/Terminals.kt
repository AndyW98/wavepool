package app.stillwater.ai.terminal

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One persistent user terminal per sandbox and owner (#105): [USER] for the owner's own terminal, or a chat's id
 * (`chatId`) when a chat's code workspace opens one.
 */
data class TerminalKey(val sandboxId: String, val owner: String = USER) {
    companion object {
        const val USER = "user"

        fun of(sandboxId: String, chatId: String? = null) = TerminalKey(sandboxId, chatId ?: USER)
    }
}

/**
 * One user terminal session (#105). A supported session has a live [handle]; an unsupported host or a refused
 * start has none and [refusal] says why, rather than falling back to this phone.
 */
class TerminalSession(
    val key: TerminalKey,
    val info: TerminalInfo,
    private val handle: TerminalHandle?,
    /** Why the session can't run here; null when [supported]. */
    val refusal: String? = null,
) {
    val target: TerminalTarget get() = info.target
    val supported: Boolean get() = handle != null

    private val emptyState = MutableStateFlow<TerminalState>(
        // A host that can give a shell but didn't (no folder, unreachable) failed to open; a removed host is
        // unsupported here rather than silently run on this phone.
        if (TerminalAccess.supports(info.target)) {
            TerminalState.Failed(refusal ?: info.refusal ?: "Couldn't open a terminal.")
        } else {
            TerminalState.Unsupported(refusal ?: TerminalAccess.REMOVED_HOST)
        },
    )
    private val emptyOutput = MutableStateFlow(TerminalOutput())

    val state: StateFlow<TerminalState> = handle?.state ?: emptyState
    val output: StateFlow<TerminalOutput> = handle?.output ?: emptyOutput
    val exitCode: Int? get() = handle?.exitCode

    /** Writes [text] to the shell's stdin; a no-op when the session isn't supported. */
    suspend fun write(text: String) { handle?.write(text) }

    /** Asks the terminal to change size; only a PTY applies it. */
    fun resize(cols: Int, rows: Int): TerminalResize =
        handle?.resize(cols, rows) ?: TerminalResize(cols.coerceAtLeast(1), rows.coerceAtLeast(1))

    /** A real terminal (a PTY on an OpenCode host): it echoes input itself and takes Ctrl-C. */
    val interactive: Boolean get() = handle?.interactive == true

    /** The shell the host started, e.g. `/bin/bash -l`; null for the phone shell or when unknown. */
    val shell: String? get() = handle?.shell

    /** Sends Ctrl-C (interactive shells only). */
    suspend fun interrupt() { handle?.interrupt() }

    /** Ends the shell process; the manager keeps the session until it is closed or replaced. */
    fun close() { handle?.close() }
}

/**
 * The app's user terminals (#105, #153): one persistent shell per (sandbox, chat or "user"), on This phone (the phone
 * shell) or on the sandbox's OpenCode host (a PTY there). It is deliberately independent
 * of the assistant's harnesses and tools: nothing in `AiAgent`, the action registry or a `HarnessAdapter` can reach
 * it. The owner opens and closes sessions from the terminal panel (`ui/ai/TerminalPanel.kt`); opening is the
 * confirmation. Shells run in the app scope, so leaving a screen doesn't end a running command, and turning AI off,
 * deleting a sandbox or "Delete all AI data" closes them.
 */
class Terminals(
    /** This phone's shell ([LocalShellTerminalBackend]). */
    private val backend: TerminalBackend,
    /** A sandbox's folder, like `Sandboxes.folderForChat`; null when the sandbox is gone. */
    private val folderOf: suspend (String) -> File?,
    /** A sandbox's name for the panel; null when the sandbox is gone. */
    private val nameOf: suspend (String) -> String?,
    private val limits: TerminalLimits = TerminalLimits(),
    /** Termux and paired computers' shells ([HostShellTerminalBackend], #153); null where none is wired. */
    private val hostBackend: TerminalBackend? = null,
    /** An OpenCode host by id and the sandbox's folder there (#153); null when the host isn't saved any more. */
    private val hostOf: suspend (hostId: String, sandboxId: String) -> TerminalHost? = { _, _ -> null },
) {
    private val openLock = Mutex()
    private val mapLock = Any()
    private val _sessions = MutableStateFlow<Map<TerminalKey, TerminalSession>>(emptyMap())

    /** Live sessions by key. Each session exposes its own state, output and handle; collect this to follow the map. */
    val sessions: StateFlow<Map<TerminalKey, TerminalSession>> = _sessions.asStateFlow()

    /** What the panel shows before a session opens: host, sandbox, folder, notice and why it can't start (if so). */
    suspend fun describe(target: TerminalTarget): TerminalInfo {
        val phone = TerminalAccess.isPhone(target.hostId)
        val folder = if (phone) folderOf(target.sandboxId) else null
        val name = nameOf(target.sandboxId).orEmpty()
        val host = if (phone) null else hostOf(target.hostId, target.sandboxId)
        return TerminalAccess.info(target, name, folder, host)
    }

    fun session(sandboxId: String, chatId: String? = null): TerminalSession? =
        _sessions.value[TerminalKey.of(sandboxId, chatId)]

    /**
     * Opens a terminal for [target], the owner's explicit action. Reuses a running session for the same sandbox and
     * [chatId]; an ended, refused or unsupported one is replaced. Returns the stored session in every case, with its
     * state saying why if it couldn't open.
     */
    suspend fun open(target: TerminalTarget, chatId: String? = null): TerminalSession = openLock.withLock {
        val key = TerminalKey.of(target.sandboxId, chatId)
        val existing = session(key.sandboxId, chatId)
        if (existing != null && existing.state.value.active) return@withLock existing
        existing?.close()

        val info = describe(target)
        val resolved = info.copy(target = target.copy(workingDir = info.workingDir))
        val phone = TerminalAccess.isPhone(target.hostId)
        val opened = when {
            !TerminalAccess.supports(target) -> TerminalOpen.Unsupported(info.refusal ?: TerminalAccess.REMOVED_HOST)
            info.refusal != null -> TerminalOpen.Refused(info.refusal)
            phone -> backend.open(resolved.target, limits)
            else -> hostBackend?.open(resolved.target, limits)
                ?: TerminalOpen.Unsupported("Host terminals aren't available in this build.")
        }
        val next = when (opened) {
            is TerminalOpen.Opened -> TerminalSession(key, resolved, opened.handle)
            is TerminalOpen.Refused -> TerminalSession(key, resolved.copy(refusal = opened.reason), null, opened.reason)
            is TerminalOpen.Unsupported -> TerminalSession(
                key,
                resolved.copy(supported = false, refusal = opened.reason),
                null,
                opened.reason,
            )
        }
        synchronized(mapLock) { _sessions.value = _sessions.value + (key to next) }
        next
    }

    /** Closes one session and forgets it, so the panel shows its start screen again. */
    fun close(key: TerminalKey) {
        val gone = synchronized(mapLock) {
            val current = _sessions.value
            val found = current[key]
            if (found != null) _sessions.value = current - key
            found
        }
        gone?.close()
    }

    fun close(sandboxId: String, chatId: String? = null) = close(TerminalKey.of(sandboxId, chatId))

    /** Closes every session in [sandboxId], e.g. when the sandbox is deleted. */
    fun closeSandbox(sandboxId: String) {
        val gone = synchronized(mapLock) {
            val current = _sessions.value
            val matching = current.filterKeys { it.sandboxId == sandboxId }
            if (matching.isNotEmpty()) _sessions.value = current - matching.keys
            matching.values.toList()
        }
        gone.forEach { runCatching { it.close() } }
    }

    /** Closes every session, e.g. when AI turns off or "Delete all AI data" runs. */
    fun closeAll() {
        val gone = synchronized(mapLock) {
            val current = _sessions.value
            _sessions.value = emptyMap()
            current.values.toList()
        }
        gone.forEach { runCatching { it.close() } }
    }
}
