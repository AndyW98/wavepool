package app.stillwater.ai.terminal

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.StateFlow

/** The result of asking a [TerminalBackend] for a shell. Nothing falls back to another host. */
sealed interface TerminalOpen {
    data class Opened(val handle: TerminalHandle) : TerminalOpen

    /** The host has a backend but couldn't start here (for example, the sandbox folder is unavailable). */
    data class Refused(val reason: String) : TerminalOpen

    /** The chosen host has no shell backend yet (remote hosts and Termux; see [TerminalAccess.NO_REMOTE]). */
    data class Unsupported(val reason: String) : TerminalOpen
}

/**
 * Where a user terminal's shell comes from (#105): the built-in local shell today; a remote or Termux host shell
 * is a later slice and refuses rather than pretending. Nothing in the assistant's tools or harnesses uses this.
 */
interface TerminalBackend {
    /** Starts an independent shell for [target]. The caller ([Terminals]) is the owner's explicit open action. */
    suspend fun open(target: TerminalTarget, limits: TerminalLimits = TerminalLimits()): TerminalOpen
}

/**
 * One running shell (#105). Owned by the [Terminals] manager, not by Compose: leaving a screen doesn't end it.
 * A user terminal is independent of the assistant's harnesses and approvals and is never offered as a tool.
 */
interface TerminalHandle {
    val target: TerminalTarget
    val state: StateFlow<TerminalState>

    /** Output (stdout and stderr merged) kept in a capped in-memory buffer; a late collector sees the latest snapshot. */
    val output: StateFlow<TerminalOutput>

    /** The shell's exit code once it ended; null while running or when it never started. */
    val exitCode: Int?

    /** Writes [text] to the shell's stdin (a command line usually ends with `\n`). */
    suspend fun write(text: String)

    /** Asks the terminal to change size. No PTY yet, so this only reports the no-op note. */
    fun resize(cols: Int, rows: Int): TerminalResize

    /** Ends the shell. Idempotent; doesn't wait for the process to exit. */
    fun close()
}

/**
 * One started shell process behind an interface, so the session logic can be tested on the JVM with a fake process
 * and its streams (no Android dependencies).
 */
interface TerminalProcess {
    /** Merged stdout and stderr. */
    val input: InputStream

    /** The shell's stdin. */
    val output: OutputStream

    val pid: Long? get() = null

    /** Blocks until the process ends and returns its exit code. */
    fun waitFor(): Int

    /** Waits up to [millis] for the process to end; true when it did. */
    fun awaitExit(millis: Long): Boolean

    /** Asks the process to stop (SIGTERM). */
    fun destroy()

    /** Stops the process at once (SIGKILL). */
    fun destroyForcibly()
}
