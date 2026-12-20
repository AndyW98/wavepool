package app.stillwater.ui.ai

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.speech.VoicePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveStatusTest {
    private val action = object : AiAction {
        override val id = "delete_file"
        override val description = "Delete a file"
        override val parametersJsonSchema = "{}"
        override val readOnly = false
        override suspend fun run(argumentsJson: String) = ""
    }

    @Test fun `elapsed time reads like a clock`() {
        assertEquals("0:00", formatElapsed(-5))
        assertEquals("0:07", formatElapsed(7_900))
        assertEquals("12:03", formatElapsed((12 * 60 + 3) * 1000L))
        assertEquals("1:02:03", formatElapsed((3600 + 2 * 60 + 3) * 1000L))
    }

    @Test fun `density follows the mode`() {
        assertEquals(TaskDensity.VOICE, taskDensity(fullScreen = true, inVoiceCall = true))
        assertEquals(TaskDensity.FULL, taskDensity(fullScreen = true, inVoiceCall = false))
        assertEquals(TaskDensity.COMPACT, taskDensity(fullScreen = false, inVoiceCall = false))
        assertTrue(TaskDensity.FULL.expandedByDefault)
        assertFalse(TaskDensity.COMPACT.expandedByDefault)
        assertFalse(TaskDensity.VOICE.showsResults)
    }

    @Test fun `a reply paused at the step limit says so and why`() {
        val paused = LiveTask("chat", 0).on(AgentEvent.Paused(25))
        assertEquals("Paused at the step limit", taskSummary(paused, 5_000))
        assertTrue(paused.showsCard())
        assertTrue(stepLimitNote(25).startsWith("Paused after 25 rounds of actions"))
        assertEquals("Stopped", taskSummary(LiveTask("chat", 0).stopped(), 0))
    }

    @Test fun `summary names what runs, the steps and the time`() {
        val task = LiveTask("chat", 0)
        assertEquals("Thinking · 0:05", taskSummary(task, 5_000))
        val running = task.on(AgentEvent.ActionStarted("search_library"))
        assertEquals("Running search library · 1 step · 0:05", taskSummary(running, 5_000))
        val two = running.on(AgentEvent.ActionResult("search_library", "ok")).on(AgentEvent.ActionStarted("read_file"))
        assertEquals("Running read file · 2 steps · 1:00", taskSummary(two, 60_000))
        val waiting = task.on(AgentEvent.NeedsApproval(PendingApproval(action, "{}")))
        assertEquals("Needs your approval: delete file · 0:01", taskSummary(waiting, 1_000))
        // A finished task has no clock.
        assertEquals("Couldn't finish · 1 step", taskSummary(running.failed("Busy"), 9_000))
    }

    @Test fun `the card shows while running and after a failure`() {
        val task = LiveTask("chat", 0)
        assertTrue(task.showsCard())
        assertTrue(task.failed("x").showsCard())
        assertFalse(task.on(AgentEvent.Done).showsCard())
        assertFalse(task.stopped().showsCard())
    }

    @Test fun `call summary names the phase without its ellipsis`() {
        assertEquals("Voice call · Listening · 1:23", callSummary(VoicePhase.LISTENING, 83_000))
        assertEquals("Voice call · 0:00", callSummary(VoicePhase.IDLE, 0))
    }
}
