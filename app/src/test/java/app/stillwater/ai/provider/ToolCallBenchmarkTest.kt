package app.stillwater.ai.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallBenchmarkTest {
    private val tools = listOf(
        AiToolSpec("search_library", "Search.", """{"type":"object","properties":{"query":{"type":"string"},"kind":{"type":"string"}},"required":["query"]}"""),
        AiToolSpec("queue_download", "Queue.", """{"type":"object","properties":{"urls":{"type":"array","items":{"type":"string"}}},"required":["urls"]}"""),
    )
    private val tasks = listOf(
        BenchmarkTask("search", "Find piano videos.", "search_library", mapOf("query" to "piano")),
        BenchmarkTask("download", "Download https://a.test/x.mp4", "queue_download", mapOf("urls" to "a.test/x.mp4")),
        BenchmarkTask("chat", "Say hi.", null),
        BenchmarkTask("missing", "Open file 4.", "open_library_file"),
    )

    /** Answers each prompt from [replies]; a reply is tried again (as the retry's prompt holds the original). */
    private class FakeEngine(private val replies: (AiRequest, Int) -> List<AiEvent>) : LocalTextEngine {
        val requests = mutableListOf<AiRequest>()
        override fun load() = Unit
        override fun reset() = Unit
        override fun generate(request: AiRequest, emit: (AiEvent) -> Unit) {
            requests += request
            replies(request, request.messages.size).forEach(emit)
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    @Test fun `the fixed task set expects tools the app has and answers without one`() {
        assertEquals(TOOL_BENCHMARK_TASKS.size, TOOL_BENCHMARK_TASKS.map { it.id }.toSet().size)
        assertTrue(TOOL_BENCHMARK_TASKS.any { it.tool == null })
        val names = TOOL_BENCHMARK_TASKS.mapNotNull { it.tool }.toSet()
        assertEquals(setOf(
            "search_library", "queue_download", "open_library_file", "rename_library_file", "create_library_note",
            "tag_library_file", "list_sandbox_files", "write_sandbox_file", "run_python",
        ), names)
    }

    @Test fun `each task is scored on its final calls`() {
        var clock = 0L
        val engine = FakeEngine { request, size ->
            val prompt = request.messages[1].text
            when {
                prompt.startsWith("Find") && size == 2 -> listOf(AiEvent.ToolCalls(listOf(AiToolCall("1", "search_library", """{"q":"piano"}"""))))
                prompt.startsWith("Find") -> listOf(AiEvent.ToolCalls(listOf(AiToolCall("2", "search_library", """{"query":"Piano"}"""))))
                prompt.startsWith("Download") -> listOf(AiEvent.Text("""{"name":"queue_download","arguments":{"urls":["https://b.test"]}}"""))
                else -> listOf(AiEvent.Text("Hi!"))
            }.also { clock += 500 }
        }
        val lines = mutableListOf<String>()
        val run = ToolCallBenchmark(tasks, clock = { clock }).run("Fake", engine, tools, progress = lines::add)
        assertEquals(listOf("1/4 search", "2/4 download", "3/4 chat", "4/4 missing"), lines)
        val (search, download, chat, missing) = run.results
        assertTrue(search.correct); assertFalse(search.firstTryValid); assertEquals(2, search.outcome!!.attempts); assertEquals(1_000, search.millis)
        assertFalse(download.correct); assertTrue(download.firstTryValid); assertTrue(download.outcome!!.recoveredFromText)
        assertTrue(download.note, download.note.startsWith("arguments urls don't match"))
        assertTrue(chat.correct); assertTrue(chat.firstTryValid)
        assertFalse(missing.correct); assertEquals("open_library_file wasn't offered", missing.note)
        assertEquals(2, run.correct); assertEquals(2, run.firstTryValid); assertEquals(1, run.retried); assertEquals(1, run.recovered)
        // The model gets the chat's built-in instruction and the task.
        assertEquals(ToolCallBenchmark.SYSTEM_PROMPT, engine.requests.first().messages.first().text)

        val report = ToolCallBenchmark.report(listOf(run))
        assertTrue(report, report.contains("| Fake | 2/4 (50 %) | 2/4 (50 %) | 1 | 1 | 0 | 0.5 s |"))
        assertTrue(report, report.contains("| search | ok | 2 | search_library: missing required argument \"query\" |"))
        assertTrue(report, report.contains("| missing | open_library_file wasn't offered | 0 |  |"))
    }

    @Test fun `scoring checks the tool, then each argument's text`() {
        val bench = ToolCallBenchmark(tasks)
        val search = tasks[0]
        assertEquals("", bench.score(search, listOf(AiToolCall("1", "search_library", """{"query":"PIANO music"}"""))))
        assertEquals("no call to search_library", bench.score(search, emptyList()))
        assertEquals("called queue_download, not search_library", bench.score(search, listOf(AiToolCall("1", "queue_download", "{}"))))
        assertEquals("called search_library instead of answering", bench.score(tasks[2], listOf(AiToolCall("1", "search_library", "{}"))))
        assertEquals("", bench.score(tasks[1], listOf(AiToolCall("1", "queue_download", """{"urls":["x","https://a.test/x.mp4"]}"""))))
    }

    @Test fun `a failing engine is reported for that task and the run goes on`() {
        val engine = FakeEngine { request, _ -> if (request.messages[1].text.startsWith("Find")) throw java.io.IOException("context full") else emptyList() }
        val run = ToolCallBenchmark(tasks.take(3)).run("Fake", engine, tools)
        assertEquals("error: context full", run.results[0].note)
        assertEquals(3, run.results.size)
        assertTrue(run.results[2].correct)
    }
}
