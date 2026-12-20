package app.stillwater.ai.terminal

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #105: the terminal session manager: one persistent shell per sandbox and owner, independent of the assistant. */
class TerminalsTest {
    @get:Rule val temp = TemporaryFolder()

    private class FakeHandle(override val target: TerminalTarget) : TerminalHandle {
        private val _state = MutableStateFlow<TerminalState>(TerminalState.Running(1L))
        override val state: StateFlow<TerminalState> = _state
        private val _output = MutableStateFlow(TerminalOutput())
        override val output: StateFlow<TerminalOutput> = _output
        override var exitCode: Int? = null
        val written = mutableListOf<String>()
        var closed = false
        var resized: Pair<Int, Int>? = null

        override suspend fun write(text: String) { written += text }

        override fun resize(cols: Int, rows: Int): TerminalResize {
            resized = cols to rows
            return TerminalResize(cols, rows)
        }

        override fun close() {
            closed = true
            _state.value = TerminalState.Closed
        }

        fun exit(code: Int) {
            exitCode = code
            _state.value = TerminalState.Exited(code)
        }
    }

    private class FakeBackend : TerminalBackend {
        val opened = mutableListOf<TerminalTarget>()
        val handles = mutableListOf<FakeHandle>()
        var refuse: String? = null

        override suspend fun open(target: TerminalTarget, limits: TerminalLimits): TerminalOpen {
            opened += target
            refuse?.let { return TerminalOpen.Refused(it) }
            return TerminalOpen.Opened(FakeHandle(target).also { handles += it })
        }
    }

    private lateinit var folder: File
    private lateinit var backend: FakeBackend
    private lateinit var terminals: Terminals

    private fun setUp(hasFolder: Boolean = true) {
        folder = temp.newFolder("sandbox")
        backend = FakeBackend()
        terminals = Terminals(
            backend = backend,
            folderOf = { id -> if (hasFolder && id == "default") folder else null },
            nameOf = { id ->
                when (id) {
                    "default" -> "Default"
                    "other" -> "Other"
                    else -> null
                }
            },
        )
    }

    @Test fun `opens one persistent shell per sandbox and owner and reuses it while running`() = runBlocking {
        setUp()
        val first = terminals.open(TerminalTarget(sandboxId = "default"))
        assertTrue(first.supported)
        assertEquals(TerminalState.Running(1L), first.state.value)
        assertEquals(folder.canonicalFile, backend.opened.single().workingDir)

        assertSame(first, terminals.open(TerminalTarget(sandboxId = "default")))
        assertEquals(1, backend.opened.size)

        terminals.close("default")
        assertTrue(backend.handles.single().closed)
        assertNull(terminals.session("default"))

        val third = terminals.open(TerminalTarget(sandboxId = "default"))
        assertNotSame(first, third)
        assertEquals(2, backend.opened.size)
        assertEquals(
            setOf(TerminalKey.of("default")),
            terminals.sessions.value.keys,
        )
    }

    @Test fun `a chat and the owner each get their own session`() = runBlocking {
        setUp()
        val owner = terminals.open(TerminalTarget(sandboxId = "default"))
        val chatA = terminals.open(TerminalTarget(sandboxId = "default"), chatId = "chat-a")
        val chatB = terminals.open(TerminalTarget(sandboxId = "default"), chatId = "chat-b")
        assertEquals(3, backend.opened.size)
        assertSame(owner, terminals.open(TerminalTarget(sandboxId = "default")))
        assertEquals(
            setOf(
                TerminalKey.of("default"),
                TerminalKey.of("default", "chat-a"),
                TerminalKey.of("default", "chat-b"),
            ),
            terminals.sessions.value.keys,
        )
        assertSame(chatA, terminals.session("default", "chat-a"))
        assertNotSame(chatA, chatB)
    }

    @Test fun `an ended session is replaced the next time it opens`() = runBlocking {
        setUp()
        val first = terminals.open(TerminalTarget(sandboxId = "default"))
        backend.handles.single().exit(0)
        val second = terminals.open(TerminalTarget(sandboxId = "default"))
        assertNotSame(first, second)
        assertEquals(2, backend.opened.size)
    }

    @Test fun `an unsupported host is refused without calling a local shell`() = runBlocking {
        setUp()
        val session = terminals.open(TerminalTarget(hostId = "host-1", hostName = "Homelab", sandboxId = "default"))
        assertFalse(session.supported)
        assertTrue(backend.opened.isEmpty())
        val state = session.state.value
        assertTrue(state is TerminalState.Unsupported)
        assertTrue((state as TerminalState.Unsupported).reason.contains("Homelab"))
        assertTrue(session.refusal!!.contains(TerminalAccess.NO_REMOTE))
        assertEquals(1, terminals.sessions.value.size)
    }

    @Test fun `a missing sandbox folder is refused instead of using another folder`() = runBlocking {
        setUp()
        val session = terminals.open(TerminalTarget(sandboxId = "gone"))
        assertFalse(session.supported)
        assertTrue(backend.opened.isEmpty())
        assertTrue(session.state.value is TerminalState.Failed)
        assertTrue(session.refusal!!.contains("folder isn't available"))
    }

    @Test fun `a backend refusal is reported on the session`() = runBlocking {
        setUp()
        backend.refuse = "Couldn't start a shell: nope"
        val session = terminals.open(TerminalTarget(sandboxId = "default"))
        assertFalse(session.supported)
        assertEquals("Couldn't start a shell: nope", session.refusal)
        assertTrue(session.state.value is TerminalState.Failed)
    }

    @Test fun `describe reports the sandbox name, host and folder`() = runBlocking {
        setUp()
        val info = terminals.describe(TerminalTarget(sandboxId = "default"))
        assertTrue(info.supported)
        assertEquals("Default", info.sandboxName)
        assertEquals(TerminalAccess.BUILT_IN_HOST_NAME, info.hostName)
        assertEquals(folder.canonicalPath, info.cwd)
        assertTrue(info.notice.contains("This terminal is yours"))
        assertTrue(info.notice.contains("Sandbox: Default"))
        assertTrue(info.notice.contains(folder.canonicalPath))
    }

    @Test fun `session writes and resize go to the shell`() = runBlocking {
        setUp()
        val session = terminals.open(TerminalTarget(sandboxId = "default"))
        session.write("ls\n")
        assertEquals(listOf("ls\n"), backend.handles.single().written)
        val resize = session.resize(80, 24)
        assertEquals(80 to 24, backend.handles.single().resized)
        assertTrue(resize.note.contains("no PTY"))
    }

    @Test fun `closing a sandbox or all sessions ends only the right shells`() = runBlocking {
        setUp()
        terminals.open(TerminalTarget(sandboxId = "default"))
        terminals.open(TerminalTarget(sandboxId = "default"), chatId = "chat-a")
        // A second manager sharing the backend: its "other" sandbox has a folder of its own.
        val other = Terminals(backend, folderOf = { folder }, nameOf = { "Other" })
        assertTrue(other.open(TerminalTarget(sandboxId = "other")).supported)

        terminals.closeSandbox("default")
        assertEquals(2, backend.handles.count { it.closed })
        assertFalse(backend.handles.last().closed)
        assertTrue(terminals.sessions.value.isEmpty())

        other.closeAll()
        assertTrue(backend.handles.all { it.closed })
        assertTrue(other.sessions.value.isEmpty())

        val again = terminals.open(TerminalTarget(sandboxId = "default"))
        terminals.closeAll()
        assertTrue(again.state.value is TerminalState.Closed)
        assertTrue(terminals.sessions.value.isEmpty())
    }

    @Test fun `a terminal session reports unsupported hosts as an unsupported state`() = runBlocking {
        setUp()
        val info = TerminalAccess.info(
            TerminalTarget(hostId = "host-1", hostName = "Homelab", sandboxId = "default"),
            "Default",
            folder,
        )
        val session = TerminalSession(TerminalKey.of("default"), info, null, info.refusal)
        assertFalse(session.supported)
        assertTrue(session.state.value is TerminalState.Unsupported)
        assertNotNull(session.refusal)
    }
}
