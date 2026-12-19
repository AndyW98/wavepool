package app.stillwater.ai.speech

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.PendingApproval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceProgressTest {
    private fun action(id: String) = object : AiAction {
        override val id = id
        override val description = id
        override val parametersJsonSchema = "{}"
        override val readOnly = false
        override suspend fun run(argumentsJson: String) = ""
    }

    private val start = LiveTask("chat", startedAt = 0)
    private fun LiveTask.ran(id: String, result: String = "ok") =
        on(AgentEvent.ActionStarted(id)).on(AgentEvent.ActionResult(id, result))

    @Test fun `a short action isn't mentioned, a long one is, then less and less often`() {
        val narrator = ProgressNarrator()
        val running = start.on(AgentEvent.ActionStarted("run_python"))
        assertNull(narrator.next(running, 0))
        assertNull(narrator.next(running, 9_000))
        assertEquals("Still working: run python.", narrator.next(running, 10_000))
        narrator.said(10_000)
        assertNull(narrator.next(running, 29_000))
        assertEquals("Still working: run python, 30 seconds so far.", narrator.next(running, 30_000))
        narrator.said(30_000)
        assertNull(narrator.next(running, 60_000))
        assertEquals("Still working: run python, about a minute so far.", narrator.next(running, 70_000))
    }

    @Test fun `a new action starts its own clock`() {
        val narrator = ProgressNarrator()
        val first = start.on(AgentEvent.ActionStarted("list_files"))
        assertNull(narrator.next(first, 0))
        val second = first.on(AgentEvent.ActionResult("list_files", "3 files")).on(AgentEvent.ActionStarted("search_library"))
        assertNull(narrator.next(second, 8_000))
        assertNull(narrator.next(second, 17_000))
        assertEquals("Still working: search library.", narrator.next(second, 18_000))
        assertEquals(18_000L, narrator.runningSince(second)?.plus(10_000))
    }

    @Test fun `an approval is said at once and only once`() {
        val narrator = ProgressNarrator()
        narrator.said(0)
        val waiting = start.on(AgentEvent.NeedsApproval(PendingApproval(action("delete_file"), "{}")))
        assertEquals("I need your approval to delete file. It's in the chat.", narrator.next(waiting, 1_000))
        assertNull(narrator.next(waiting, 60_000))
    }

    @Test fun `nothing is used up while speech can't say it`() {
        val narrator = ProgressNarrator()
        val waiting = start.on(AgentEvent.NeedsApproval(PendingApproval(action("delete_file"), "{}")))
        assertNull(narrator.next(waiting, 0, canSpeak = false))
        assertEquals("I need your approval to delete file. It's in the chat.", narrator.next(waiting, 1_000))
    }

    @Test fun `updates keep a gap between them`() {
        val narrator = ProgressNarrator()
        val running = start.on(AgentEvent.ActionStarted("run_python"))
        narrator.next(running, 0)
        narrator.said(5_000)
        assertNull(narrator.next(running, 10_000))
        assertEquals("Still working: run python.", narrator.next(running, 13_000))
    }

    @Test fun `long thinking after actions is mentioned once, writing never`() {
        val narrator = ProgressNarrator()
        val thinking = start.ran("list_files")
        assertNull(narrator.next(thinking, 0))
        assertEquals("Still working on it. Done so far: list files.", narrator.next(thinking, 15_000))
        assertNull(narrator.next(thinking, 100_000))
        val writing = thinking.on(AgentEvent.Text("Here"))
        assertNull(narrator.next(writing, 200_000))
        // Thinking before any action is the model answering: not mentioned.
        val fresh = ProgressNarrator()
        assertNull(fresh.next(start, 0))
        assertNull(fresh.next(start, 60_000))
    }

    @Test fun `describe says what the reply is doing`() {
        assertEquals("Nothing is running right now.", ProgressNarrator.describe(null, 0))
        assertEquals("I'm thinking about it.", ProgressNarrator.describe(start, 0))
        val running = start.ran("list_files").ran("search_library", "Couldn't search").on(AgentEvent.ActionStarted("run_python"))
        assertEquals(
            "I'm working on: run python, for 12 seconds. Done so far: list files and search library. One didn't work.",
            ProgressNarrator.describe(running, 12_000, runningSince = 0),
        )
        assertEquals("I'm writing the reply.", ProgressNarrator.describe(start.on(AgentEvent.Text("Hi")), 0))
        val waiting = start.on(AgentEvent.NeedsApproval(PendingApproval(action("delete_file"), "{}")))
        assertEquals("I'm waiting for your approval to delete file. It's in the chat.", ProgressNarrator.describe(waiting, 0))
        assertEquals("That's done.", ProgressNarrator.describe(start.on(AgentEvent.Done), 0))
        assertEquals("That didn't work: No connection.", ProgressNarrator.describe(start.failed("No connection."), 0))
        val many = listOf("a", "b", "c", "d").fold(start) { t, id -> t.ran(id) }
        assertEquals("I'm working out the next step. Done so far: a, b and 2 more.", ProgressNarrator.describe(many, 0))
    }

    @Test fun `durations read naturally`() {
        assertEquals("1 second", ProgressNarrator.duration(200))
        assertEquals("45 seconds", ProgressNarrator.duration(45_000))
        assertEquals("about a minute", ProgressNarrator.duration(80_000))
        assertEquals("about 3 minutes", ProgressNarrator.duration(170_000))
    }

    @Test fun `progress questions are recognised and other words are not`() {
        listOf("what's happening?", "Whats going on", "status", "OK, any update?", "how’s it going", "are you done yet", "hey, how much longer")
            .forEach { assertTrue(it, isProgressQuestion(it)) }
        listOf("", "update the file", "what's the weather", "status of my downloads", "please")
            .forEach { assertFalse(it, isProgressQuestion(it)) }
    }
}
