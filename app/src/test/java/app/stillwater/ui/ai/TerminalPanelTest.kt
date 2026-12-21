package app.stillwater.ui.ai

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.stillwater.ai.terminal.TerminalAccess
import app.stillwater.ai.terminal.TerminalBackend
import app.stillwater.ai.terminal.TerminalHandle
import app.stillwater.ai.terminal.TerminalLimits
import app.stillwater.ai.terminal.TerminalOpen
import app.stillwater.ai.terminal.TerminalOutput
import app.stillwater.ai.terminal.TerminalResize
import app.stillwater.ai.terminal.TerminalState
import app.stillwater.ai.terminal.TerminalTarget
import app.stillwater.ai.terminal.Terminals
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #105: the standalone terminal panel: notice, deliberate start, input and unsupported hosts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TerminalPanelTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    private lateinit var folder: File
    private lateinit var backend: PanelBackend
    private lateinit var terminals: Terminals

    private class PanelHandle(override val target: TerminalTarget) : TerminalHandle {
        private val _state = MutableStateFlow<TerminalState>(TerminalState.Running(7L))
        override val state: StateFlow<TerminalState> = _state
        private val _output = MutableStateFlow(TerminalOutput())
        override val output: StateFlow<TerminalOutput> = _output
        override var exitCode: Int? = null
        val written = mutableListOf<String>()
        var closed = false

        override suspend fun write(text: String) { written += text }

        override fun resize(cols: Int, rows: Int) = TerminalResize(cols, rows)

        override fun close() {
            closed = true
            _state.value = TerminalState.Closed
        }
    }

    private class PanelBackend : TerminalBackend {
        val opened = mutableListOf<TerminalTarget>()
        val handles = mutableListOf<PanelHandle>()

        override suspend fun open(target: TerminalTarget, limits: TerminalLimits): TerminalOpen {
            opened += target
            return TerminalOpen.Opened(PanelHandle(target).also { handles += it })
        }
    }

    @Before fun setUp() {
        folder = temp.newFolder("sandbox")
        backend = PanelBackend()
        terminals = Terminals(backend, folderOf = { folder }, nameOf = { "Default" })
    }

    @Test fun `shows the notice and starts a shell only when asked`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                TerminalPanel(terminals, TerminalTarget(sandboxId = "default", label = "Default"), "Default")
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Start terminal").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(TerminalAccess.NOTICE).assertExists()
        assertTrue(backend.opened.isEmpty()) // nothing starts until the owner taps
        compose.onNodeWithText("Start terminal").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Stop session").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, backend.opened.size)
        compose.onNodeWithText("Host: This phone", substring = true).assertExists()
    }

    @Test fun `a removed host shows a refusal and no start button`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                TerminalPanel(
                    terminals,
                    TerminalTarget(hostId = "host-1", hostName = "Homelab", sandboxId = "default"),
                    "Default",
                )
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(TerminalAccess.REMOVED_HOST, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Start terminal").assertDoesNotExist()
        assertTrue(backend.opened.isEmpty())
    }

    @Test fun `sends a typed command to the shell and echoes it`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                TerminalPanel(terminals, TerminalTarget(sandboxId = "default"), "Default")
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Start terminal").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Start terminal").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Stop session").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Command").performTextInput("echo hi")
        compose.onNodeWithText("Run").performClick()
        compose.waitUntil(5_000) { backend.handles.singleOrNull()?.written?.contains("echo hi\n") == true }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("\$ echo hi", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
