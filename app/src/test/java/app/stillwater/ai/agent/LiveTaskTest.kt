package app.stillwater.ai.agent

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.sandbox.SandboxPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTaskTest {
    private val action = object : AiAction {
        override val id = "delete_file"
        override val description = "Delete a file"
        override val parametersJsonSchema = "{}"
        override val readOnly = false
        override suspend fun run(argumentsJson: String) = ""
    }
    private val start = LiveTask("chat", startedAt = 10)

    @Test fun `a reply goes from thinking to writing to done`() {
        assertEquals(TaskPhase.THINKING, start.phase)
        assertTrue(start.active)
        val writing = start.on(AgentEvent.Text("Hel"))
        assertEquals(TaskPhase.WRITING, writing.phase)
        val done = writing.on(AgentEvent.Done)
        assertEquals(TaskPhase.DONE, done.phase)
        assertFalse(done.active)
    }

    @Test fun `pausing at the step limit ends the reply as stopped and continuable, not failed`() {
        val running = start.on(AgentEvent.ActionStarted("search_library"))
            .on(AgentEvent.ActionResult("search_library", "Found"))
            .on(AgentEvent.ToolRound(emptyList(), emptyList()))
        val paused = running.on(AgentEvent.Paused(25))
        assertEquals(TaskPhase.STOPPED, paused.phase)
        assertFalse(paused.active)
        assertTrue(paused.recoverable)
        assertEquals(25, paused.pausedAfterRounds)
        assertNull(paused.error)
        assertEquals(listOf(StepState.DONE), paused.steps.map { it.state })
        // The session's completion hook leaves an ended task as it is.
        assertSame(paused, paused.ended(null))
    }

    @Test fun `blank text and context reports change nothing`() {
        assertSame(start, start.on(AgentEvent.Text(" ")))
        assertSame(start, start.on(AgentEvent.Context(images = 0, tools = 3)))
    }

    @Test fun `actions become steps with their outcome and first line of result`() {
        val running = start.on(AgentEvent.ActionStarted("search_library"))
        assertEquals(TaskPhase.RUNNING, running.phase)
        assertEquals("search library", running.running?.label)
        val done = running.on(AgentEvent.ActionResult("search_library", "\nFound 3 items\nmore detail"))
        assertEquals(TaskPhase.THINKING, done.phase)
        assertNull(done.running)
        assertEquals(TaskStep("search_library", "search library", StepState.DONE, "Found 3 items"), done.steps.single())

        val failed = done.on(AgentEvent.ActionStarted("read_file")).on(AgentEvent.ActionResult("read_file", "Couldn't read it"))
        assertEquals(StepState.FAILED, failed.steps.last().state)
        val refused = failed.on(AgentEvent.ActionStarted("run_python"))
            .on(AgentEvent.ActionResult("run_python", SandboxPolicy.REFUSAL_PREFIX + " code execution is off"))
        assertEquals(StepState.REFUSED, refused.steps.last().state)
    }

    @Test fun `a plugin's nested steps keep the outer step running until it returns`() {
        val task = start.on(AgentEvent.ActionStarted("plugin"))
            .on(AgentEvent.ActionStarted("search_library"))
            .on(AgentEvent.ActionResult("search_library", "Found"))
        assertEquals(TaskPhase.RUNNING, task.phase)
        assertEquals("plugin", task.running?.id)
        val done = task.on(AgentEvent.ActionResult("plugin", "search_library: Found"))
        assertTrue(done.steps.all { it.state == StepState.DONE })
    }

    @Test fun `an approval waits, and a denial is recorded as a step`() {
        val approval = PendingApproval(action, "{}")
        val waiting = start.on(AgentEvent.NeedsApproval(approval))
        assertEquals(TaskPhase.WAITING_FOR_APPROVAL, waiting.phase)
        assertSame(approval, waiting.approval)
        val denied = waiting.decided(Decision.DENY)
        assertNull(denied.approval)
        assertEquals(TaskStep("delete_file", "delete file", StepState.DENIED, "Denied"), denied.steps.single())

        val allowed = waiting.decided(Decision.ALLOW_ONCE)
        assertTrue(allowed.steps.isEmpty())
        assertEquals(TaskPhase.THINKING, allowed.phase)
        assertEquals(TaskPhase.RUNNING, allowed.on(AgentEvent.ActionStarted("delete_file")).phase)
        // Without an open approval a decision changes nothing.
        assertSame(start, start.decided(Decision.DENY))
    }

    @Test fun `stopping or failing ends running steps`() {
        val running = start.on(AgentEvent.ActionStarted("search_library"))
        val stopped = running.stopped()
        assertEquals(TaskPhase.STOPPED, stopped.phase)
        assertEquals(StepState.STOPPED, stopped.steps.single().state)
        val failed = running.on(AgentEvent.Failed("Server busy"))
        assertEquals(TaskPhase.FAILED, failed.phase)
        assertEquals("Server busy", failed.error)
        assertEquals(StepState.STOPPED, failed.steps.single().state)
        // A finished task isn't stopped again.
        assertSame(failed, failed.stopped())
    }

    @Test fun `a reply that ends without Done is a failure when there is an error`() {
        assertEquals(TaskPhase.FAILED, start.ended("Add a connection in Settings → AI.").phase)
        assertEquals(TaskPhase.DONE, start.ended(null).phase)
        val done = start.on(AgentEvent.Done)
        assertSame(done, done.ended("late error"))
    }

    @Test fun `long results are cut to one short line`() {
        assertEquals("a".repeat(9) + "…", LiveTask.preview("a".repeat(30), max = 10))
        assertEquals("", LiveTask.preview("\n \n"))
    }
}
