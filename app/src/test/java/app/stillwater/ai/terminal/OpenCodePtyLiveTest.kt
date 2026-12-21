package app.stillwater.ai.terminal

import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.opencode.OpenCodeApi
import app.stillwater.ai.harness.opencode.OpenCodeHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * #153: the terminal against a real `opencode serve`. Skipped unless `scripts/opencode-live-check.sh` (or
 * `-Pwavepool.opencode.url=…`, `.password`, `.workspace`) points it at a server.
 */
class OpenCodePtyLiveTest {
    private val url: String? = System.getProperty("wavepool.opencode.url")
    private val password: String = System.getProperty("wavepool.opencode.password").orEmpty()
    private val workspace: String = System.getProperty("wavepool.opencode.workspace").orEmpty()

    @Test fun `pwd runs in the sandbox's folder, the size applies, and the shell ends with its code`() = runBlocking {
        assumeTrue("set -Pwavepool.opencode.url to run", url != null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val api = OpenCodeApi(url!!, OkHttpClient()) { password }
            val host = OpenCodeHost("live", HostKind.REMOTE, "Live", api, workspace)
            val backend = HostShellTerminalBackend({ host }, scope, reconnect = PtyReconnect(attempts = 3, delayMillis = 200))
            val sandbox = "terminal-${System.nanoTime()}"
            val target = TerminalTarget(hostId = "live", hostName = "Live", sandboxId = sandbox, hostKind = HostKind.REMOTE)
            val opened = backend.open(target, TerminalLimits())
            assertTrue("$opened", opened is TerminalOpen.Opened)
            val handle = (opened as TerminalOpen.Opened).handle
            val dir = host.workingDirFor(sandbox)

            handle.write("pwd\n")
            withTimeout(15_000) { handle.output.first { dir in it.lines } }
            assertTrue(handle.output.value.lines.none { '\u001b' in it })

            assertTrue(handle.resize(91, 27).applied)
            delay(500)
            handle.write("stty size\n")
            withTimeout(15_000) { handle.output.first { "27 91" in it.lines } }

            // A dropped connection comes back and carries on without repeating what was shown.
            val before = handle.output.value.lines.count { it == dir }
            (handle as OpenCodePtyTerminalSession).dropForTest()
            withTimeout(15_000) { handle.state.first { it is TerminalState.Reconnecting } }
            withTimeout(15_000) { handle.state.first { it is TerminalState.Running } }
            handle.write("echo again-\$((40+2))\n")
            withTimeout(15_000) { handle.output.first { "again-42" in it.lines } }
            assertEquals(before, handle.output.value.lines.count { it == dir })

            handle.write("exit 3\n")
            val ended = withTimeout(15_000) { handle.state.first { it is TerminalState.Exited } }
            assertEquals(TerminalState.Exited(3), ended)
        } finally {
            scope.cancel()
        }
    }
}
