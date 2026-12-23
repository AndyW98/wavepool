package app.stillwater.ai.terminal

import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.opencode.OpenCodeApi
import app.stillwater.ai.harness.opencode.OpenCodeException
import app.stillwater.ai.harness.opencode.OpenCodeHost
import app.stillwater.ai.harness.opencode.OpenCodePty
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * The terminal for a sandbox on an OpenCode host (#153): Termux on this phone or a paired computer. Each session is a
 * PTY on that host (`POST /api/pty`), started in the sandbox's folder there, attached over OpenCode's WebSocket with the
 * host's password (and, for a paired computer, its pinned TLS client). It runs the host user's own login shell; in
 * Termux that's Bash in Wave Pool's Linux.
 *
 * It's the owner's terminal, like the phone shell: no assistant tool, harness or approval reaches it.
 */
class HostShellTerminalBackend(
    /** The saved OpenCode host by id; null when it isn't saved any more. */
    private val hostOf: suspend (String) -> OpenCodeHost?,
    /** Where sessions read and reconnect; the app scope, so leaving a screen doesn't end a shell. */
    private val scope: CoroutineScope,
    /** Starts a Termux host's server when it isn't answering; why it couldn't, or null. Null where not wired. */
    private val startTermux: (suspend (hostId: String) -> String?)? = null,
    private val connectTimeoutMillis: Long = 20_000,
    private val reconnect: PtyReconnect = PtyReconnect(),
) : TerminalBackend {
    override suspend fun open(target: TerminalTarget, limits: TerminalLimits): TerminalOpen {
        val host = hostOf(target.hostId) ?: return TerminalOpen.Unsupported(TerminalAccess.REMOVED_HOST)
        val sandboxDir = host.workingDirFor(target.sandboxId)
        val dir = target.hostFolder(sandboxDir)
        val first = attempt(host, target, dir, limits)
        if (first !is TerminalOpen.Refused || host.kind != HostKind.TERMUX || startTermux == null) return first
        // Android stops Termux in the background now and then: start OpenCode again once, then try again.
        val failed = startTermux.invoke(host.id)
        if (failed != null) return TerminalOpen.Refused("${first.reason} Starting it in Termux didn’t work: $failed")
        return attempt(host, target, dir, limits)
    }

    private suspend fun attempt(host: OpenCodeHost, target: TerminalTarget, dir: String, limits: TerminalLimits): TerminalOpen {
        val api = host.api
        val pty = try {
            api.ensureFolder(host.workspaceRoot, dir)
            api.createPty(dir, "Wave Pool terminal · ${target.label.ifBlank { target.sandboxId }}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenCodeException) {
            return TerminalOpen.Refused(refusal(host, e))
        } catch (e: IllegalArgumentException) {
            return TerminalOpen.Refused("Couldn’t open a shell on ${host.displayName}: ${e.message}")
        }
        val session = OpenCodePtyTerminalSession(target, api, dir, pty, scope, limits, reconnect)
        val state = withTimeoutOrNull(connectTimeoutMillis) { session.state.first { it !is TerminalState.Starting } }
        return when (state) {
            is TerminalState.Running, is TerminalState.Exited -> TerminalOpen.Opened(session)
            is TerminalState.Failed -> {
                session.close()
                TerminalOpen.Refused(state.reason)
            }
            else -> {
                session.close()
                TerminalOpen.Refused("${host.displayName} didn’t connect the shell within ${connectTimeoutMillis / 1000} seconds.")
            }
        }
    }

    private fun refusal(host: OpenCodeHost, e: OpenCodeException): String = when (e.status) {
        404 -> "OpenCode on ${host.displayName} doesn’t offer terminals. Update OpenCode (Settings → AI → Hosts)."
        else -> "Couldn’t open a shell on ${host.displayName}: ${e.message}"
    }
}

/** How a dropped PTY connection is made again: [attempts] tries, [delayMillis] apart. */
data class PtyReconnect(val attempts: Int = 3, val delayMillis: Long = 1_000)

/**
 * One PTY on an OpenCode host, attached over its WebSocket. Output goes through [TerminalTextFilter] into an
 * interactive [TerminalBuffer]. When the connection drops while the shell still runs, it reconnects from the last
 * position it saw ([OpenCodePty.cursorOf]); when the shell exits, the state says so with its exit code. [close] ends
 * the shell on the host (`DELETE /api/pty/{id}`).
 */
internal class OpenCodePtyTerminalSession(
    override val target: TerminalTarget,
    private val api: OpenCodeApi,
    private val directory: String,
    private val pty: OpenCodePty,
    private val scope: CoroutineScope,
    limits: TerminalLimits,
    private val reconnect: PtyReconnect = PtyReconnect(),
) : TerminalHandle {
    private val buffer = TerminalBuffer(limits, interactive = true)
    private val filter = TerminalTextFilter()
    private val lock = Any()
    private val closing = AtomicBoolean(false)

    private val _output = MutableStateFlow(TerminalOutput())
    override val output: StateFlow<TerminalOutput> = _output.asStateFlow()

    private val _state = MutableStateFlow<TerminalState>(TerminalState.Starting)
    override val state: StateFlow<TerminalState> = _state.asStateFlow()

    @Volatile private var code: Int? = null
    override val exitCode: Int? get() = code

    override val interactive: Boolean get() = true
    override val shell: String get() = pty.shell

    /** Characters of output seen, for replaying from there after a reconnect. */
    @Volatile private var position: Long? = null

    @Volatile private var socket: WebSocket? = null
    private var attempts = 0

    init {
        scope.launch { connect() }
    }

    private suspend fun connect() {
        if (closing.get()) return
        try {
            socket = api.connectPty(directory, pty.id, position, Listener())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            dropped(e.message ?: "Couldn’t connect.", null)
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            attempts = 0
            if (!closing.get()) _state.value = TerminalState.Running(null)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            synchronized(lock) {
                position = (position ?: 0L) + text.length
                buffer.append(filter.filter(text))
                _output.value = buffer.snapshot
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            OpenCodePty.cursorOf(bytes.toByteArray())?.let { position = it }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (closing.get()) return
            // OpenCode closes the socket when the shell exits; anything else is a drop to reconnect from.
            scope.launch { afterDrop("The connection closed ($code).") }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (closing.get()) return
            dropped(t.message ?: t.javaClass.simpleName, response?.code)
        }
    }

    private fun dropped(reason: String, status: Int?) {
        when (status) {
            401 -> fail("OpenCode refused the password.")
            403, 404 -> scope.launch { afterDrop("OpenCode answered HTTP $status.") }
            else -> scope.launch { afterDrop(reason) }
        }
    }

    /** After the socket went away: the shell exited, is gone, or still runs and is connected again. */
    private suspend fun afterDrop(reason: String) {
        if (closing.get()) return
        var reachable = true
        val now = try {
            api.pty(directory, pty.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            reachable = false // the host didn't answer: try to reconnect
            null
        }
        when {
            reachable && now == null -> fail("The shell on ${target.hostName} is gone.")
            now != null && !now.running -> {
                code = now.exitCode ?: 0
                _state.value = TerminalState.Exited(code ?: 0)
                runCatching { withContext(NonCancellable) { api.removePty(directory, pty.id) } }
            }
            attempts >= reconnect.attempts -> {
                fail("Lost the connection to ${target.hostName}: $reason")
                runCatching { withContext(NonCancellable) { api.removePty(directory, pty.id) } }
            }
            else -> {
                attempts++
                _state.value = TerminalState.Reconnecting(attempts, reconnect.attempts)
                delay(reconnect.delayMillis)
                connect()
            }
        }
    }

    private fun fail(reason: String) {
        if (!closing.get()) _state.value = TerminalState.Failed(reason)
    }

    override suspend fun write(text: String) {
        if (text.isEmpty() || state.value !is TerminalState.Running) return
        socket?.send(text)
    }

    override suspend fun interrupt() = write(CTRL_C)

    /** Tests only: drops the connection as a network loss would, so it reconnects. */
    internal fun dropForTest() {
        socket?.cancel()
    }

    override fun resize(cols: Int, rows: Int): TerminalResize {
        val size = TerminalResize(cols.coerceAtLeast(1), rows.coerceAtLeast(1), applied = true)
        if (state.value.active) scope.launch { runCatching { api.resizePty(directory, pty.id, size.cols, size.rows) } }
        return size
    }

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        socket?.close(1000, null)
        _state.value = TerminalState.Closed
        scope.launch { runCatching { withContext(NonCancellable) { api.removePty(directory, pty.id) } } }
    }

    private companion object {
        const val CTRL_C = "\u0003"
    }
}

/** How the panel names the connection to an OpenCode host's shell (#153). */
object HostShellConnection {
    fun describe(host: OpenCodeHost): String = describe(host.kind, host.api.base.host + ":" + host.api.base.port, host.pinnedFingerprint != null)

    fun describe(kind: HostKind, address: String, pinned: Boolean): String = when (kind) {
        HostKind.TERMUX -> "OpenCode in Termux at $address on this phone, with its password"
        else -> "OpenCode at $address over ${if (pinned) "HTTPS with its pinned certificate" else "HTTPS"}, with its password"
    }
}
