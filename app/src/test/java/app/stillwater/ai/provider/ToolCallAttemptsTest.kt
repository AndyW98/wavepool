package app.stillwater.ai.provider

import app.stillwater.ai.data.AiRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallAttemptsTest {
    private val search = AiToolSpec(
        "search_library", "Search titles.",
        """{"type":"object","properties":{"query":{"type":"string"},"kind":{"type":"string","enum":["VIDEO","PDF"]}},"required":["query"]}""",
    )
    private val tools = listOf(search)
    private val request = AiRequest("local", listOf(AiMessage(AiRole.USER, "Find piano videos")), tools)

    /** Plays one scripted reply per try and records each request. */
    private class Script(vararg replies: List<AiEvent>) {
        private val replies = replies.toList()
        val requests = mutableListOf<AiRequest>()
        fun generate(request: AiRequest, emit: (AiEvent) -> Unit) {
            requests += request
            replies[minOf(requests.size, replies.size) - 1].forEach(emit)
        }
    }

    private fun run(script: Script, retries: Int = LOCAL_TOOL_RETRIES, tools: List<AiToolSpec> = this.tools, stopped: () -> Boolean = { false }):
        Pair<ToolCallAttempts.Outcome, List<AiEvent>> {
        val events = mutableListOf<AiEvent>()
        val outcome = ToolCallAttempts(retries).run(request, tools, script::generate, events::add, stopped)
        return outcome to events
    }

    private fun calls(vararg calls: AiToolCall) = AiEvent.ToolCalls(calls.toList())
    private val good = AiToolCall("2", "search_library", """{"query":"piano"}""")

    @Test fun `a valid call goes through on the first try and text streams`() {
        val script = Script(listOf(AiEvent.InputUsage(9), AiEvent.Text("Sure. "), AiEvent.Text("Searching."), calls(good)))
        val (outcome, events) = run(script)
        assertEquals(listOf(AiEvent.InputUsage(9), AiEvent.Text("Sure. "), AiEvent.Text("Searching."), calls(good)), events)
        assertEquals(ToolCallAttempts.Outcome(1, listOf(good), emptyList(), recoveredFromText = false, gaveUp = false), outcome)
        assertEquals(1, script.requests.size)
    }

    @Test fun `a plain answer is passed on as it is`() {
        val (outcome, events) = run(Script(listOf(AiEvent.Text("Paris"))))
        assertEquals(listOf(AiEvent.Text("Paris")), events)
        assertEquals(emptyList<AiToolCall>(), outcome.calls)
        assertEquals(1, outcome.attempts)
    }

    @Test fun `an invalid call is corrected and retried with a short message`() {
        val script = Script(
            listOf(calls(AiToolCall("1", "search_library", """{"q":"piano"}"""))),
            listOf(AiEvent.InputUsage(30), calls(good)),
        )
        val (outcome, events) = run(script)
        assertEquals(listOf(AiEvent.InputUsage(30), calls(good)), events)
        assertEquals(2, outcome.attempts)
        assertEquals(listOf(listOf("search_library: missing required argument \"query\"")), outcome.problems)
        assertFalse(outcome.gaveUp)

        val retry = script.requests[1]
        assertEquals(tools, retry.tools)
        assertEquals(request.messages, retry.messages.take(1))
        assertEquals(listOf(AiRole.USER, AiRole.ASSISTANT, AiRole.USER), retry.messages.map { it.role })
        assertEquals("""search_library {"q":"piano"}""", retry.messages[1].text)
        val correction = retry.messages[2].text
        assertTrue(correction, correction.contains("- search_library: missing required argument \"query\""))
        assertTrue(correction, correction.contains("""- search_library {"query": string (required), "kind": "VIDEO"|"PDF"}"""))
        assertTrue(correction, correction.length < 600)
    }

    @Test fun `after the last retry invalid calls are dropped with a note and valid ones go on`() {
        val bad = AiToolCall("1", "web_search", "{}")
        val script = Script(listOf(AiEvent.Text("Looking."), calls(bad, good)))
        val (outcome, events) = run(script)
        assertEquals(LOCAL_TOOL_RETRIES + 1, script.requests.size)
        assertEquals(AiEvent.Text("Looking."), events[0])
        val note = (events[1] as AiEvent.Text).delta
        assertTrue(note, note.startsWith("\n\n(The on-device model's call to web_search wasn't valid, so it didn't run: there is no tool"))
        assertEquals(calls(good), events[2])
        assertEquals(3, events.size)
        assertTrue(outcome.gaveUp)
        assertEquals(listOf(good), outcome.calls)
        assertEquals(3, outcome.problems.size)
    }

    @Test fun `no retries when stopped`() {
        val script = Script(listOf(calls(AiToolCall("1", "web_search", "{}"))))
        val (outcome, events) = run(script, stopped = { true })
        assertEquals(1, script.requests.size)
        assertTrue(outcome.gaveUp)
        assertTrue(events.single() is AiEvent.Text)
    }

    @Test fun `a call written as text is recovered and never shown`() {
        val script = Script(listOf(AiEvent.Text("<tool_call>{\"name\":\"search_library\","), AiEvent.Text("\"arguments\":{\"query\":\"piano\"}}</tool_call>")))
        val (outcome, events) = run(script)
        assertEquals(listOf(calls(AiToolCall("text_call_0", "search_library", """{"query":"piano"}"""))), events)
        assertTrue(outcome.recoveredFromText)
    }

    @Test fun `held text that isn't a call is shown at the end`() {
        val (_, events) = run(Script(listOf(AiEvent.Text("{\"a\":"), AiEvent.Text(" 1}"))))
        assertEquals(listOf(AiEvent.Text("{\"a\": 1}")), events)
        // Without tools nothing is held.
        val (_, plain) = run(Script(listOf(AiEvent.Text("{\"a\":"), AiEvent.Text(" 1}"))), tools = emptyList())
        assertEquals(listOf(AiEvent.Text("{\"a\":"), AiEvent.Text(" 1}")), plain)
    }

    @Test fun `a retry's text is shown only if nothing was or it answered instead`() {
        val bad = calls(AiToolCall("1", "search_library", "{}"))
        // Nothing shown on the first try: the retry's preamble is shown once.
        val (_, first) = run(Script(listOf(bad), listOf(AiEvent.Text("Searching."), calls(good))))
        assertEquals(listOf(AiEvent.Text("Searching."), calls(good)), first)
        // Shown already: a retry repeating it with a call isn't shown again.
        val (_, repeat) = run(Script(listOf(AiEvent.Text("Searching."), bad), listOf(AiEvent.Text("Searching."), calls(good))))
        assertEquals(listOf(AiEvent.Text("Searching."), calls(good)), repeat)
        // A retry that answers in text instead is shown after what was.
        val (_, answer) = run(Script(listOf(AiEvent.Text("Searching."), bad), listOf(AiEvent.Text("I can't search that."))))
        assertEquals(listOf(AiEvent.Text("Searching."), AiEvent.Text("\n\nI can't search that.")), answer)
    }

    @Test fun `retries can be turned off`() {
        val script = Script(listOf(calls(AiToolCall("1", "search_library", "{}"))))
        val (outcome, _) = run(script, retries = 0)
        assertEquals(1, script.requests.size)
        assertTrue(outcome.gaveUp)
    }
}
