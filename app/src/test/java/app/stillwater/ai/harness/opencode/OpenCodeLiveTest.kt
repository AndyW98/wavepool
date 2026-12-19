package app.stillwater.ai.harness.opencode

import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.harness.HarnessApprovalGate
import app.stillwater.ai.harness.HarnessEvent
import app.stillwater.ai.harness.HarnessRegistry
import app.stillwater.ai.harness.HarnessResolution
import app.stillwater.ai.harness.HarnessRun
import app.stillwater.ai.harness.HarnessStart
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.SessionRequest
import app.stillwater.ai.harness.scopedFiles
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import java.io.File
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Drives a real `opencode serve` through the registry, the adapter, `HarnessRun` and the approval gate. Skipped
 * unless `scripts/opencode-live-check.sh` (or `-Pwavepool.opencode.url=…`) points it at a server whose config is
 * [OpenCodePermissions.RECOMMENDED_JSON] with a scripted model that asks to write `notes/todo.md`.
 */
class OpenCodeLiveTest {
    private val url: String? = System.getProperty("wavepool.opencode.url")
    private val password: String = System.getProperty("wavepool.opencode.password").orEmpty()
    private val workspace: String = System.getProperty("wavepool.opencode.workspace").orEmpty()
    private val settings = SandboxSettings(codeExecution = SandboxSwitch.ON, network = SandboxSwitch.OFF)

    private fun host() = OpenCodeHost(
        id = "live", kind = HostKind.REMOTE, displayName = "Live OpenCode",
        api = OpenCodeApi(url!!, OkHttpClient()) { password }, workspaceRoot = workspace,
    )

    private fun turn(sandbox: String, answer: Decision): Triple<List<HarnessEvent>, List<PendingApproval>, File> = runBlocking {
        val registry = HarnessRegistry(adapters = listOf(OpenCodeAdapter))
        val host = host()
        registry.register(host)
        val resolution = registry.resolve(ExecutionTarget(host.id, OpenCodeAdapter.ID), settings)
        assertTrue("$resolution", resolution is HarnessResolution.Available)
        val available = resolution as HarnessResolution.Available
        val dir = host.workingDirFor(sandbox)
        val request = SessionRequest("chat-$sandbox", sandbox, dir, settings, available.protocol)
        val session = (OpenCodeAdapter.start(host, request) as HarnessStart.Started).session
        val asked = mutableListOf<PendingApproval>()
        val gate = HarnessApprovalGate("OpenCode", { settings }, { asked += it; answer })
        val run = HarnessRun(session, gate)
        session.send("Add a todo note", requestId = "live-$sandbox")
        val events = withTimeout(60_000) {
            run.events().transformWhile { emit(it); it !is HarnessEvent.TurnEnded && it !is HarnessEvent.SessionEnded }.toList()
        }
        // A retried prompt (same request id) does no new work.
        session.send("Add a todo note", requestId = "live-$sandbox")
        Triple(events, asked, File(dir, "notes/todo.md"))
    }

    @Test fun `an approved edit is written and the turn ends`() {
        assumeTrue("set -Pwavepool.opencode.url to run", url != null)
        val (events, asked, file) = turn("approved-${System.nanoTime()}", Decision.ALLOW_ONCE)
        assertEquals("one approval card, for the write", 1, asked.size)
        assertEquals(listOf("notes/todo.md"), (asked.single().action as app.stillwater.ai.harness.HarnessToolAction).call.paths)
        val started = events.filterIsInstance<HarnessEvent.ToolCallStarted>().single()
        assertEquals(events.filterIsInstance<HarnessEvent.ApprovalRequested>().single().approvalId, started.approvalId)
        assertTrue(events.filterIsInstance<HarnessEvent.ToolCallFinished>().single().ok)
        assertTrue(events.filterIsInstance<HarnessEvent.TextDelta>().any { it.text == "All done now." })
        assertTrue(events.last() is HarnessEvent.TurnEnded)
        assertEquals("- try OpenCode\n", file.readText())
        assertEquals(events.map { it.seq }.sorted(), events.map { it.seq })
    }

    @Test fun `a denied edit is not written`() {
        assumeTrue("set -Pwavepool.opencode.url to run", url != null)
        val (events, asked, file) = turn("denied-${System.nanoTime()}", Decision.DENY)
        assertEquals(1, asked.size)
        assertTrue(events.none { it is HarnessEvent.ToolCallStarted })
        assertFalse(events.filterIsInstance<HarnessEvent.ToolCallFinished>().single().ok)
        assertTrue(events.last() is HarnessEvent.TurnEnded)
        assertFalse(file.exists())
    }

    @Test fun `files are read through the session and paths outside are refused`() = runBlocking {
        assumeTrue("set -Pwavepool.opencode.url to run", url != null)
        val sandbox = "files-${System.nanoTime()}"
        val host = host()
        val dir = File(host.workingDirFor(sandbox)).apply { mkdirs() }
        File(dir, "hello.txt").writeText("hi")
        val request = SessionRequest("chat", sandbox, dir.path, settings, OpenCodeAdapter.PROTOCOL.max)
        val session = (OpenCodeAdapter.start(host, request) as HarnessStart.Started).session
        assertEquals("hi", session.scopedFiles.read("hello.txt").decodeToString())
        assertEquals(listOf("hello.txt"), session.scopedFiles.list(".").map { it.path })
        assertTrue(runCatching { session.scopedFiles.read("../secret") }.isFailure)
    }

    @Test fun `a wrong password is refused before anything is sent`() = runBlocking {
        assumeTrue("set -Pwavepool.opencode.url to run", url != null)
        val wrong = OpenCodeHost("live", HostKind.REMOTE, "Live", OpenCodeApi(url!!, OkHttpClient()) { "wrong" }, workspace)
        val registry = HarnessRegistry(adapters = listOf(OpenCodeAdapter)).apply { register(wrong) }
        val resolution = registry.resolve(ExecutionTarget("live", OpenCodeAdapter.ID), settings)
        assertTrue("$resolution", resolution is HarnessResolution.Unavailable)
    }
}
