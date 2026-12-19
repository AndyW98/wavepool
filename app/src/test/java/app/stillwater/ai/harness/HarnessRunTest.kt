package app.stillwater.ai.harness

import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.testing.FakeExecutionHost
import app.stillwater.testing.FakeHarnessAdapter
import app.stillwater.testing.FakeHarnessSession
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessRunTest {
    private var settings = SandboxSettings(network = SandboxSwitch.ON, codeExecution = SandboxSwitch.ON)
    private val asked = mutableListOf<PendingApproval>()
    private var answer = Decision.ALLOW_ONCE

    private fun gate(tier: AiTier? = null) = HarnessApprovalGate(
        "Fake harness", { settings },
        decide = { asked += it; answer },
        tierFor = { action -> tier ?: app.stillwater.ai.agent.AiApprovals.defaultTier(action) },
    )

    private val write = HarnessToolCall("edit", HarnessToolKind.WRITE_FILE, """{"file":"a.txt"}""", listOf("a.txt"))
    private val read = HarnessToolCall("read", HarnessToolKind.READ_FILE, paths = listOf("notes/a.md"))

    private suspend fun HarnessRun.collectAll(): List<HarnessEvent> = withTimeout(5000) { events().toList() }

    @Test fun `an approval request is answered by the owner through the approval card`() = runBlocking {
        val session = FakeHarnessSession("s")
        session.push { HarnessEvent.ApprovalRequested(it, "ap1", write) }
        session.push { HarnessEvent.ToolCallStarted(it, "c1", write, approvalId = "ap1") }
        session.push { HarnessEvent.ToolCallFinished(it, "c1", ok = true) }
        session.push { HarnessEvent.SessionEnded(it, EndReason.COMPLETED) }
        val events = HarnessRun(session, gate()).collectAll()
        assertEquals(4, events.size)
        assertEquals(HarnessDecision.ALLOW_ONCE, session.responses["ap1"])
        val card = asked.single()
        assertTrue(card.action is HarnessToolAction)
        assertEquals("harness_write_file", card.action.id)
        assertFalse("a harness call never becomes a standing approval", card.canAlwaysAllow)
        assertEquals("""{"file":"a.txt"}""", card.argumentsJson)
    }

    @Test fun `the owner's denial is passed to the harness`() = runBlocking {
        answer = Decision.DENY
        val session = FakeHarnessSession("s")
        session.push { HarnessEvent.ApprovalRequested(it, "ap1", write) }
        session.push { HarnessEvent.SessionEnded(it, EndReason.COMPLETED) }
        HarnessRun(session, gate()).collectAll()
        assertEquals(HarnessDecision.DENY, session.responses["ap1"])
    }

    @Test fun `the sandbox refuses without asking when it doesn't allow the tool`() = runBlocking {
        settings = SandboxSettings.ALL_OFF
        val session = FakeHarnessSession("s")
        session.push { HarnessEvent.ApprovalRequested(it, "ap1", write) }
        session.push { HarnessEvent.ApprovalRequested(it, "ap2", HarnessToolCall("mystery", HarnessToolKind.OTHER)) }
        session.push { HarnessEvent.SessionEnded(it, EndReason.COMPLETED) }
        HarnessRun(session, gate()).collectAll()
        assertTrue(asked.isEmpty())
        assertEquals(mapOf("ap1" to HarnessDecision.DENY, "ap2" to HarnessDecision.DENY), session.responses)
    }

    @Test fun `unknown tools and paths outside the working directory are denied even with everything on`() = runBlocking {
        settings = SandboxSettings.ALL_ON
        val gate = gate(AiTier.ALLOW)
        assertTrue(gate.preflight(HarnessToolCall("x", HarnessToolKind.OTHER)) is HarnessPreflight.Refuse)
        for (path in listOf("../secret", "/etc/passwd", "a/../../b", ".git/config")) {
            assertTrue(path, gate.preflight(read.copy(paths = listOf(path))) is HarnessPreflight.Refuse)
        }
        assertEquals(HarnessPreflight.Allow, gate.preflight(read))
        assertEquals(HarnessDecision.DENY, gate.decide(HarnessToolCall("x", HarnessToolKind.OTHER)))
        assertTrue(asked.isEmpty())
    }

    @Test fun `harness calls follow the same sandbox switches as native tools`() = runBlocking {
        val gate = gate()
        settings = SandboxSettings(codeExecution = SandboxSwitch.ASK, network = SandboxSwitch.OFF)
        val ask = gate.preflight(read) as HarnessPreflight.Ask
        assertEquals("this sandbox asks before running code", ask.sandboxReason)
        assertTrue(gate.preflight(HarnessToolCall("fetch", HarnessToolKind.NETWORK)) is HarnessPreflight.Refuse)
        settings = SandboxSettings(codeExecution = SandboxSwitch.ON, network = SandboxSwitch.ASK)
        assertEquals(HarnessPreflight.Allow, gate.preflight(read))
        assertTrue(gate.preflight(HarnessToolCall("fetch", HarnessToolKind.NETWORK)) is HarnessPreflight.Ask)
        assertTrue(gate.preflight(write) is HarnessPreflight.Ask)
        assertTrue(gate(AiTier.NEVER).preflight(read) is HarnessPreflight.Refuse)
    }

    @Test fun `a sandbox change while the card is open turns an approval into a denial`() = runBlocking {
        val gate = HarnessApprovalGate("Fake", { settings }, decide = { settings = SandboxSettings.ALL_OFF; Decision.ALLOW_ONCE })
        assertEquals(HarnessDecision.DENY, gate.decide(write))
    }

    @Test fun `a tool call without the owner's approval stops the session`() = runBlocking {
        val session = FakeHarnessSession("s")
        session.push { HarnessEvent.ToolCallStarted(it, "c1", write) }
        session.push { HarnessEvent.ToolCallFinished(it, "c1", ok = true) }
        val events = HarnessRun(session, gate()).collectAll()
        assertEquals(1, session.cancels)
        assertTrue(events[0] is HarnessEvent.Error)
        assertEquals(EndReason.FAILED, (events.last() as HarnessEvent.SessionEnded).reason)
        assertTrue(events.none { it is HarnessEvent.ToolCallStarted || it is HarnessEvent.ToolCallFinished })
    }

    @Test fun `a harness can't approve itself, use a denied approval or reuse one`() = runBlocking {
        for (script in listOf<(FakeHarnessSession) -> Unit>(
            // Claims an approval Wave Pool never gave.
            { s -> s.push { HarnessEvent.ToolCallStarted(it, "c1", write, approvalId = "made-up") } },
            // Runs a call the owner denied.
            { s ->
                answer = Decision.DENY
                s.push { HarnessEvent.ApprovalRequested(it, "ap1", write) }
                s.push { HarnessEvent.ToolCallStarted(it, "c1", write, approvalId = "ap1") }
            },
            // Uses one approval for two calls.
            { s ->
                answer = Decision.ALLOW_ONCE
                s.push { HarnessEvent.ApprovalRequested(it, "ap1", write) }
                s.push { HarnessEvent.ToolCallStarted(it, "c1", write, approvalId = "ap1") }
                s.push { HarnessEvent.ToolCallStarted(it, "c2", write, approvalId = "ap1") }
            },
        )) {
            val session = FakeHarnessSession("s")
            script(session)
            val events = HarnessRun(session, gate()).collectAll()
            assertEquals(1, session.cancels)
            assertEquals(EndReason.FAILED, (events.last() as HarnessEvent.SessionEnded).reason)
        }
    }

    @Test fun `a call the sandbox allows without asking runs without an approval`() = runBlocking {
        val session = FakeHarnessSession("s")
        session.push { HarnessEvent.ToolCallStarted(it, "c1", read) }
        session.push { HarnessEvent.SubagentStarted(it, "sub", "explore", parentCallId = "c1") }
        session.push { HarnessEvent.SubagentFinished(it, "sub", ok = true) }
        session.push { HarnessEvent.ToolCallFinished(it, "c1", ok = true) }
        session.push { HarnessEvent.SessionEnded(it, EndReason.COMPLETED) }
        assertEquals(5, HarnessRun(session, gate()).collectAll().size)
        assertEquals(0, session.cancels)
    }

    @Test fun `resuming from the cursor emits nothing twice and doesn't ask again`() = runBlocking {
        val adapter = FakeHarnessAdapter()
        val host = FakeExecutionHost()
        val request = SessionRequest("chat", "sb", "/work/sb", settings, ProtocolVersion(1, 0))
        val session = (adapter.start(host, request) as HarnessStart.Started).session as FakeHarnessSession
        session.send("build it", requestId = "r1")
        session.push { HarnessEvent.TextDelta(it, "Working") }
        session.push { HarnessEvent.ApprovalRequested(it, "ap1", write) }
        session.push { HarnessEvent.ToolCallStarted(it, "c1", write, approvalId = "ap1") }

        // First connection: handles three events, then the connection drops.
        val first = HarnessRun(session, gate())
        val seen = withTimeout(5000) { first.events().take(3).toList() }.toMutableList()
        val saved = ResumeCursor.decode(first.cursor.encode())!!
        assertEquals(3L, saved.lastSeq)

        // The client retries the prompt; the transport re-delivers old events; then the work continues.
        session.send("build it", requestId = "r1")
        session.duplicate(1, 2, 3)
        session.push { HarnessEvent.ToolCallFinished(it, "c1", ok = true) }
        session.push { HarnessEvent.SessionEnded(it, EndReason.COMPLETED) }

        val attached = (adapter.attach(host, session.id, request) as HarnessStart.Started).session
        seen += HarnessRun(attached, gate(), saved).collectAll()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), seen.map { it.seq })
        assertEquals(listOf("build it"), session.work)
        assertEquals(1, asked.size)
        assertEquals(mapOf("ap1" to HarnessDecision.ALLOW_ONCE), session.responses)
    }

    @Test fun `a re-delivered approval request after reconnect reuses the recorded answer`() = runBlocking {
        val session = FakeHarnessSession("s")
        val cursor = ResumeCursor("s", lastSeq = 0, answered = mapOf("ap1" to HarnessDecision.DENY))
        session.push { HarnessEvent.ApprovalRequested(it, "ap1", write) }
        session.push { HarnessEvent.SessionEnded(it, EndReason.COMPLETED) }
        HarnessRun(session, gate(), cursor).collectAll()
        assertTrue(asked.isEmpty())
        assertEquals(HarnessDecision.DENY, session.responses["ap1"])
    }

    @Test fun `cancel ends the session once and the run completes`() = runBlocking {
        val session = FakeHarnessSession("s")
        session.push { HarnessEvent.TextDelta(it, "Hi") }
        val run = HarnessRun(session, gate())
        run.cancel()
        run.cancel()
        val events = run.collectAll()
        assertEquals(EndReason.CANCELLED, (events.last() as HarnessEvent.SessionEnded).reason)
        assertEquals(1, events.count { it is HarnessEvent.SessionEnded })
        session.send("more", "r2")
        assertTrue("a cancelled session does no new work", session.work.isEmpty())
        // Resuming a finished session replays only its end.
        val resumed = HarnessRun(session, gate(), ResumeCursor("s", lastSeq = 1)).collectAll()
        assertEquals(listOf(2L), resumed.map { it.seq })
    }

    @Test fun `a cursor for another session is refused`() {
        assertTrue(runCatching { HarnessRun(FakeHarnessSession("a"), gate(), ResumeCursor("b")) }.isFailure)
        assertNull(ResumeCursor.decode("not json"))
    }

    @Test fun `scoped files refuse paths that leave the working directory`() = runBlocking {
        val session = FakeHarnessSession("s")
        val files = session.scopedFiles
        files.write("notes//a.md", "hi".encodeToByteArray())
        assertEquals("hi", files.read("./notes/a.md").decodeToString())
        for (path in listOf("../x", "/etc/passwd", "a/../../x", ".ssh/id", "a\\b")) {
            assertTrue(path, runCatching { files.read(path) }.isFailure)
            assertTrue(path, runCatching { files.write(path, ByteArray(0)) }.isFailure)
            assertTrue(path, runCatching { files.delete(path) }.isFailure)
        }
        session.fileStore["../escaped"] = ByteArray(1)
        assertEquals(listOf("notes/a.md"), files.list("").map { it.path })
        assertEquals(listOf("write:notes/a.md", "read:notes/a.md", "list:"), session.fileCalls)
    }
}
