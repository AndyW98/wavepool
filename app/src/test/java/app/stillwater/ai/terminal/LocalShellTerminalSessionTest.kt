package app.stillwater.ai.terminal

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #105: the local shell backend and session, driven by a fake process and streams (no Android dependencies). */
class LocalShellTerminalSessionTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var scope: CoroutineScope

    @Before fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After fun tearDown() {
        scope.cancel()
    }

    /** A process whose output the test feeds and whose exit it controls. */
    private class FakeProcess : TerminalProcess {
        private val inputWriter = PipedOutputStream()
        private val inputReader = PipedInputStream(inputWriter, 1 shl 16)
        private val written = StringBuilder()
        private val writtenLock = Any()
        private val exited = CountDownLatch(1)

        @Volatile private var exitCode: Int? = null
        @Volatile var destroyed = false
        @Volatile var killed = false
        @Volatile var closedStdin = false

        override val input: InputStream = inputReader
        override val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                synchronized(writtenLock) { written.append(String(b, off, len, Charsets.UTF_8)) }
            }

            override fun close() {
                closedStdin = true
            }
        }
        override val pid: Long? get() = 4242L

        fun feed(text: String) {
            inputWriter.write(text.toByteArray(Charsets.UTF_8))
            inputWriter.flush()
        }

        fun endOutput() {
            runCatching { inputWriter.close() }
        }

        fun finish(code: Int) {
            synchronized(this) {
                if (exitCode == null) exitCode = code
            }
            exited.countDown()
        }

        fun text(): String = synchronized(writtenLock) { written.toString() }

        override fun waitFor(): Int {
            exited.await()
            return exitCode ?: -1
        }

        override fun awaitExit(millis: Long): Boolean = exited.await(millis, TimeUnit.MILLISECONDS)

        override fun destroy() {
            destroyed = true
            endOutput()
            finish(-1)
        }

        override fun destroyForcibly() {
            killed = true
            endOutput()
            finish(-1)
        }
    }

    private fun session(
        process: FakeProcess,
        limits: TerminalLimits = TerminalLimits(),
    ) = LocalShellTerminalSession(TerminalTarget(sandboxId = "default"), process, scope, limits)

    @Test fun `streams merged output and reports the exit code`() = runBlocking {
        val process = FakeProcess()
        val handle = session(process)
        assertEquals(TerminalState.Running(4242L), handle.state.value)

        process.feed("hello ")
        process.feed("world\n")
        val first = withTimeout(3_000) { handle.output.first { it.lines.singleOrNull() == "hello world" } }
        assertEquals(listOf("hello world"), first.lines)
        assertFalse(first.openLine)

        process.endOutput()
        process.finish(3)
        val ended = withTimeout(3_000) { handle.state.first { it is TerminalState.Exited } }
        assertEquals(TerminalState.Exited(3), ended)
        assertEquals(3, handle.exitCode)
        handle.close()
    }

    @Test fun `write sends input to the shell and close reports closed`() = runBlocking {
        val process = FakeProcess()
        val handle = session(process)
        handle.write("echo hi\n")
        handle.write("pwd\n")
        assertEquals("echo hi\npwd\n", process.text())

        handle.close()
        assertTrue(process.destroyed)
        assertTrue(process.closedStdin)
        val closed = withTimeout(3_000) { handle.state.first { it is TerminalState.Closed } }
        assertEquals(TerminalState.Closed, closed)
        // A second close is harmless, and writing to a closed shell does nothing.
        handle.close()
        handle.write("ignored\n")
        assertEquals("echo hi\npwd\n", process.text())
        handle.close()
        assertFalse(process.killed)
    }

    @Test fun `output stays capped in memory while a noisy command runs`() = runBlocking {
        val process = FakeProcess()
        val handle = session(process, TerminalLimits(maxLines = 5, maxBytes = 10_000))
        process.feed((1..20).joinToString("\n", postfix = "\n"))
        val snap = withTimeout(3_000) { handle.output.first { it.totalLines >= 20 } }
        assertEquals(5, snap.lines.size)
        assertEquals(15, snap.droppedLines)
        assertEquals((16..20).map { it.toString() }, snap.lines)
        handle.close()
    }

    @Test fun `resize is reported as a no-op`() = runBlocking {
        val process = FakeProcess()
        val handle = session(process)
        val resize = handle.resize(0, -2)
        assertFalse(resize.applied)
        assertEquals(1, resize.cols)
        assertEquals(1, resize.rows)
        assertTrue(resize.note.contains("no PTY"))
        handle.close()
    }

    @Test fun `backend opens a shell in the sandbox folder and refuses unsupported hosts and missing folders`() = runBlocking {
        val sandbox = temp.newFolder("sandbox")
        val worktree = File(sandbox, ".worktrees/chat").apply { mkdirs() }
        val launched = mutableListOf<Pair<List<String>, File>>()
        val backend = LocalShellTerminalBackend(
            folderOf = { id -> if (id == "default") sandbox else null },
            scope = scope,
            shell = { listOf("fake-sh") },
            launch = { command, dir ->
                launched += command to dir
                FakeProcess()
            },
        )
        val opened = backend.open(TerminalTarget(sandboxId = "default"))
        assertTrue(opened is TerminalOpen.Opened)
        val handle = (opened as TerminalOpen.Opened).handle
        assertEquals(listOf("fake-sh"), launched.single().first)
        assertEquals(sandbox.canonicalFile, launched.single().second)
        assertEquals(sandbox.canonicalFile, handle.target.workingDir)
        handle.close()

        val withWorktree = backend.open(TerminalTarget(sandboxId = "default", workingDir = worktree))
        assertTrue(withWorktree is TerminalOpen.Opened)
        assertEquals(worktree.canonicalFile, launched.last().second)
        (withWorktree as TerminalOpen.Opened).handle.close()

        val unsupported = backend.open(TerminalTarget(hostId = "host-1", hostName = "Homelab", sandboxId = "default"))
        assertTrue(unsupported is TerminalOpen.Unsupported)
        assertEquals(2, launched.size) // a remote host never falls back to a local shell

        val missing = backend.open(TerminalTarget(sandboxId = "gone"))
        assertTrue(missing is TerminalOpen.Refused)

        val missingDir = backend.open(TerminalTarget(sandboxId = "default", workingDir = File(temp.root, "nope")))
        assertTrue(missingDir is TerminalOpen.Refused)
        assertEquals(2, launched.size)
    }
}
