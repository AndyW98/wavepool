package app.stillwater.ai.terminal

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The built-in host's terminal (#105), shown as the **phone shell** (#153): Android's `sh`, not Termux and not Bash. An
 * ordinary shell process started with [ProcessBuilder] directly (never a
 * shell command string), with its working directory in the sandbox folder or the worktree chosen for it.
 *
 * It is independent of the assistant and of Termux: no harness, no tool, no approval card, no task log. There is no
 * PTY, so the shell is line-oriented: no prompt, no cursor keys and no Ctrl-C on stdin (use **Stop session**, which
 * ends the process). Output is kept in a capped buffer so the UI stays responsive.
 */
class LocalShellTerminalBackend(
    /** Resolves a sandbox id to its folder (AppContainer passes `sandboxes::folderForChat`). */
    private val folderOf: suspend (String) -> File?,
    /** The app scope the shells' reader and waiter run on, so closing a panel doesn't kill its shell. */
    private val scope: CoroutineScope,
    /** The shell command; `/system/bin/sh` on Android, `sh` elsewhere. Tests inject a fake process instead. */
    private val shell: () -> List<String> = ::defaultLocalShell,
    /** Starts [command] in the working folder. Overridable so tests avoid real processes. */
    private val launch: (List<String>, File) -> TerminalProcess = ::startShellProcess,
) : TerminalBackend {
    override suspend fun open(target: TerminalTarget, limits: TerminalLimits): TerminalOpen {
        if (!TerminalAccess.isPhone(target.hostId)) {
            // Never a silent fallback: another host's terminal is a PTY there (HostShellTerminalBackend), not this phone.
            return TerminalOpen.Unsupported("The phone shell only runs for sandboxes on This phone.")
        }
        val sandbox = withContext(Dispatchers.IO) { folderOf(target.sandboxId) }
            ?: return TerminalOpen.Refused("This sandbox's folder isn't available. It may have been deleted.")
        val dir = TerminalAccess.resolveWorkingDir(sandbox, target.workingDir)
            ?: return TerminalOpen.Refused(
                "The starting folder isn't available: ${target.workingDir?.path ?: sandbox.path}",
            )
        val process = try {
            withContext(Dispatchers.IO) { launch(shell(), dir) }
        } catch (e: IOException) {
            return TerminalOpen.Refused("Couldn't start a shell: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: SecurityException) {
            return TerminalOpen.Refused("This phone didn't let Wave Pool start a shell: ${e.message ?: "not allowed"}")
        }
        return TerminalOpen.Opened(
            LocalShellTerminalSession(target.copy(workingDir = dir), process, scope, limits),
        )
    }
}

/**
 * Android's shell is `/system/bin/sh`; `sh` keeps JVM checks working. The list goes straight to [ProcessBuilder]:
 * there is no command string to inject into.
 */
internal fun defaultLocalShell(): List<String> {
    val android = File("/system/bin/sh")
    return if (android.exists() && android.canExecute()) listOf("/system/bin/sh") else listOf("sh")
}

/** Starts the shell process directly (no `sh -c`), with merged stderr and a dumb terminal environment. */
internal fun startShellProcess(command: List<String>, workingDir: File): TerminalProcess {
    val builder = ProcessBuilder(command)
        .directory(workingDir)
        .redirectErrorStream(true) // one stream for the buffer, so the order of stdout and stderr is kept
    builder.environment()["TERM"] = "dumb"
    return ProcessBuilderTerminalProcess(builder.start())
}

/** A [java.lang.Process] behind [TerminalProcess]. */
internal class ProcessBuilderTerminalProcess(private val process: Process) : TerminalProcess {
    override val input: InputStream get() = process.inputStream
    override val output: OutputStream get() = process.outputStream
    // Process.pid() isn't present on every Android level: look it up when there, otherwise report no pid.
    override val pid: Long? get() = runCatching {
        process.javaClass.getMethod("pid").invoke(process) as? Long
    }.getOrNull()

    override fun waitFor(): Int = process.waitFor()

    override fun awaitExit(millis: Long): Boolean = process.waitFor(millis, TimeUnit.MILLISECONDS)

    override fun destroy() {
        process.destroy()
    }

    override fun destroyForcibly() {
        process.destroyForcibly()
    }
}

/**
 * One shell process started by [LocalShellTerminalBackend]. Output is read on [scope] + IO into a capped
 * [TerminalBuffer]; stdin writes go to the process's pipe. State is [TerminalState.Running] until the process ends,
 * then [TerminalState.Exited] (or [TerminalState.Closed] when the owner stopped it).
 */
internal class LocalShellTerminalSession(
    override val target: TerminalTarget,
    private val process: TerminalProcess,
    private val scope: CoroutineScope,
    limits: TerminalLimits,
) : TerminalHandle {
    private val buffer = TerminalBuffer(limits)
    private val bufferLock = Any()
    private val writeLock = Any()
    private val closing = AtomicBoolean(false)

    private val _output = MutableStateFlow(TerminalOutput())
    override val output: StateFlow<TerminalOutput> = _output.asStateFlow()

    private val _state = MutableStateFlow<TerminalState>(TerminalState.Starting)
    override val state: StateFlow<TerminalState> = _state.asStateFlow()

    @Volatile
    private var code: Int? = null
    override val exitCode: Int? get() = code

    @Volatile
    private var readProblem: String? = null

    private val readerJob: Job
    private val waiterJob: Job

    init {
        // Running first, then the jobs: a shell that exits at once must not be overwritten with Running.
        _state.value = TerminalState.Running(process.pid)
        readerJob = scope.launch(Dispatchers.IO) { readLoop() }
        waiterJob = scope.launch(Dispatchers.IO) { waitLoop() }
        // If the app scope is cancelled, don't leave a shell running.
        waiterJob.invokeOnCompletion {
            if (!closing.get() && _state.value.active) runCatching { process.destroy() }
        }
    }

    private fun readLoop() {
        try {
            val reader = InputStreamReader(process.input, Charsets.UTF_8)
            val chars = CharArray(4096)
            while (true) {
                val count = reader.read(chars)
                if (count < 0) break
                if (count > 0) append(String(chars, 0, count))
            }
        } catch (e: IOException) {
            if (!closing.get()) readProblem = e.message ?: "Reading the shell's output failed."
        }
    }

    private fun waitLoop() {
        val ended = runCatching { process.waitFor() }.getOrNull()
        if (ended != null) code = ended
        if (closing.get()) readerJob.cancel() // stopping is explicit: unread pipe bytes can go
        _state.value = if (closing.get()) {
            TerminalState.Closed
        } else if (ended == null) {
            TerminalState.Failed("The shell stopped responding.")
        } else if (readProblem != null && ended != 0) {
            TerminalState.Failed(readProblem ?: "Reading the shell's output failed.")
        } else {
            TerminalState.Exited(ended)
        }
    }

    private fun append(text: String) = synchronized(bufferLock) {
        buffer.append(text)
        _output.value = buffer.snapshot
    }

    override suspend fun write(text: String) {
        if (text.isEmpty() || !state.value.active) return
        withContext(Dispatchers.IO) {
            try {
                synchronized(writeLock) {
                    process.output.write(text.toByteArray(Charsets.UTF_8))
                    process.output.flush()
                }
            } catch (e: IOException) {
                if (!closing.get() && state.value.active) {
                    _state.value = TerminalState.Failed("Couldn't write to the shell: ${e.message ?: "it closed"}")
                }
            }
        }
    }

    override fun resize(cols: Int, rows: Int): TerminalResize =
        TerminalResize(cols.coerceAtLeast(1), rows.coerceAtLeast(1), applied = false)

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        runCatching { process.output.close() }
        runCatching { process.destroy() }
        // A child can hold the pipe open or the shell can ignore SIGTERM: make sure the process ends soon after.
        scope.launch(Dispatchers.IO) {
            if (!runCatching { process.awaitExit(FORCE_CLOSE_MILLIS) }.getOrDefault(true)) {
                runCatching { process.destroyForcibly() }
            }
        }
    }

    private companion object {
        /** How long a stopped shell gets to end before it is killed. */
        const val FORCE_CLOSE_MILLIS = 2_000L
    }
}
