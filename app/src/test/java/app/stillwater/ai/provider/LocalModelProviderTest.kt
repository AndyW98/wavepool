package app.stillwater.ai.provider

import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.JobPriority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class LocalModelProviderTest {
    @get:Rule val tmp = TemporaryFolder()

    private open class FakeEngine(private val reply: FakeEngine.(AiRequest, (AiEvent) -> Unit) -> Unit = { _, _ -> }) : LocalTextEngine {
        var loads = 0
        var closed = false
        @Volatile var stopped = false
        override fun load() { loads++ }
        override fun reset() { stopped = false }
        override fun generate(request: AiRequest, emit: (AiEvent) -> Unit) = reply(request, emit)
        override fun stop() { stopped = true }
        override fun close() { closed = true }
    }

    private fun modelFile(name: String = "model.gguf") = tmp.newFile(name).apply { writeText("GGUF") }

    private fun holder(
        scope: CoroutineScope, engines: MutableList<FakeEngine>, make: () -> FakeEngine, memory: (File) -> Unit = {},
        io: CoroutineDispatcher = Dispatchers.IO,
    ) = LocalChatModel(create = { make().also { engines += it } }, checkMemory = memory, scope = scope, graceMs = 1_000, io = io)

    private fun kotlinx.coroutines.test.TestScope.holder(engines: MutableList<FakeEngine>, make: () -> FakeEngine, memory: (File) -> Unit = {}) =
        holder(backgroundScope, engines, make, memory, StandardTestDispatcher(testScheduler))

    @Test fun `the memory guard frees what it can before refusing`() {
        val refuse = AiProviderException("Not enough memory")
        var freed = false
        var asked = 0
        fun guard() = ensureMemoryAfterFreeing(free = { asked++; freed = true; true }) {
            if (!freed) throw refuse
        }
        guard()
        guard() // enough memory: nothing to free
        assertEquals(1, asked)
        val refused = runCatching { ensureMemoryAfterFreeing(free = { false }) { throw refuse } }
        assertEquals(refuse, refused.exceptionOrNull())
    }

    @Test fun `the engine gets every tool the request offers and only those calls come back`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val tools = listOf(
            AiToolSpec("search_library", "Search titles.", """{"type":"object","properties":{"query":{"type":"string"}}}"""),
            AiToolSpec("write_sandbox_file", "Write a file.", """{"type":"object","properties":{"path":{"type":"string"}}}"""),
            AiToolSpec("browser_open", "Open a page.", """{"type":"object","properties":{"url":{"type":"string"}}}"""),
            AiToolSpec("plugin_tidy", "A plugin.", """{"type":"object","properties":{}}"""),
        )
        val requests = mutableListOf<AiRequest>()
        val model = holder(engines, {
            FakeEngine { request, emit ->
                // Small enough for the budget: the full schemas go through unchanged.
                assertEquals(tools, request.tools)
                requests += request
                emit(AiEvent.InputUsage(12))
                if (requests.size == 1) {
                    emit(AiEvent.Text("Found it."))
                    emit(AiEvent.ToolCalls(listOf(AiToolCall("1", "write_sandbox_file", "{}"), AiToolCall("2", "web_search", "{}"))))
                } else {
                    emit(AiEvent.ToolCalls(listOf(AiToolCall("3", "write_sandbox_file", "{\"path\":\"a.txt\"}"))))
                }
            }
        })
        val provider = LocalModelProvider({ "Local" }, { file }, model)
        val events = provider.chat(AiRequest("local", emptyList(), tools)).toList()
        // A call to a tool the request didn't offer is never passed on: the model is told and tries again (#22).
        assertEquals(listOf(
            AiEvent.InputUsage(12), AiEvent.Text("Found it."), AiEvent.InputUsage(12),
            AiEvent.ToolCalls(listOf(AiToolCall("3", "write_sandbox_file", "{\"path\":\"a.txt\"}"))), AiEvent.Done,
        ), events)
        assertEquals(2, requests.size)
        assertTrue(requests[1].messages.last().text.contains("there is no tool named \"web_search\""))
        // No fixed list any more: the sandbox (in AiAgent) decides.
        for (tool in tools) assertTrue(provider.allowsTool(tool.name))
    }

    @Test fun `a tool list too large for the context is sent in compact form`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val long = "Does something useful with a file in this chat's sandbox folder. " + "More detail. ".repeat(40)
        val schema = """{"type":"object","properties":{"path":{"type":"string","description":"${"x".repeat(200)}"}},"required":["path"]}"""
        val tools = List(12) { AiToolSpec("tool_$it", long, schema) }
        assertTrue(LocalToolSchemas.estimateTokens(tools) > LOCAL_TOOL_BUDGET_TOKENS)
        var sent = emptyList<AiToolSpec>()
        val model = holder(engines, { FakeEngine { request, _ -> sent = request.tools } })
        LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList(), tools)).toList()
        assertEquals(tools.map { it.name }, sent.map { it.name })
        assertEquals(tools.map(LocalToolSchemas::compact), sent)
        assertTrue(LocalToolSchemas.estimateTokens(sent) <= LOCAL_TOOL_BUDGET_TOKENS)
    }

    @Test fun `the model stays loaded between replies and is freed after the chat closes`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(engines, { FakeEngine { _, emit -> emit(AiEvent.Text("Hi")) } })
        val provider = LocalModelProvider({ "Local" }, { file }, model)
        repeat(2) { provider.chat(AiRequest("local", emptyList())).toList() }
        assertEquals(1, engines.size)
        assertEquals(1, engines.single().loads)

        model.releaseSoon()
        advanceTimeBy(500); runCurrent()
        model.keep() // reopened within the grace period (e.g. the phone turned)
        advanceTimeBy(5_000); runCurrent()
        assertFalse(engines.single().closed)

        model.releaseSoon()
        advanceTimeBy(1_001); runCurrent()
        assertTrue(engines.single().closed)
        assertFalse(model.isLoaded)

        provider.chat(AiRequest("local", emptyList())).toList()
        assertEquals(2, engines.size)
    }

    @Test fun `background model jobs step aside while the chat model writes`() = runTest {
        val scheduler = OnDeviceScheduler()
        var yieldingDuringReply = false
        val file = modelFile()
        val model = LocalChatModel(
            create = {
                FakeEngine { _, emit ->
                    yieldingDuringReply = runBlocking { scheduler.mustYield(JobPriority.BACKGROUND).first() }
                    emit(AiEvent.Text("Hi"))
                }
            },
            checkMemory = {}, scope = backgroundScope, io = StandardTestDispatcher(testScheduler), scheduler = scheduler,
        )
        LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList())).toList()
        assertTrue(yieldingDuringReply)
        assertFalse(scheduler.mustYield(JobPriority.BACKGROUND).first())
    }

    @Test fun `turning AI off frees the model`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(engines, { FakeEngine() })
        LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList())).toList()
        model.releaseNow()
        runCurrent()
        assertTrue(engines.single().closed)
    }

    @Test fun `releasing and waiting returns once the memory is back`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(engines, { FakeEngine() })
        LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList())).toList()
        model.releaseAndWait()
        assertTrue(engines.single().closed)
        assertFalse(model.isLoaded)
    }

    @Test fun `a different model file replaces the loaded one`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val first = modelFile("a.gguf")
        val second = modelFile("b.gguf")
        var current = first
        val model = holder(engines, { FakeEngine() })
        val provider = LocalModelProvider({ "Local" }, { current }, model)
        provider.chat(AiRequest("local", emptyList())).toList()
        current = second
        provider.chat(AiRequest("local", emptyList())).toList()
        assertEquals(2, engines.size)
        assertTrue(engines[0].closed)
        assertFalse(engines[1].closed)
    }

    @Test fun `too little memory gives a clear failure without loading`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(engines, { FakeEngine() }, memory = {
            throw AiProviderException("This phone doesn't have enough free memory for the on-device model.")
        })
        val events = LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList())).toList()
        assertEquals(listOf(AiEvent.Failed("This phone doesn't have enough free memory for the on-device model.")), events)
        assertTrue(engines.isEmpty())
    }

    @Test fun `engine errors become a terminal failure`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(engines, { FakeEngine { _, _ -> throw IOException("Could not reply") } })
        assertEquals(
            listOf(AiEvent.Failed("Could not reply")),
            LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList())).toList(),
        )
    }

    @Test fun `a failed load closes the engine and isn't kept`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(engines, {
            object : FakeEngine() { override fun load() = throw IOException("Couldn't load this GGUF as a chat model") }
        })
        val events = LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList())).toList()
        assertEquals(listOf(AiEvent.Failed("Couldn't load this GGUF as a chat model")), events)
        assertTrue(engines.single().closed)
        assertFalse(model.isLoaded)
    }

    @Test fun `cancelling a reply stops the engine and the next reply starts clean`() = runBlocking {
        val started = CountDownLatch(1)
        var sawStop = false
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(this, engines, {
            FakeEngine { _, emit ->
                emit(AiEvent.Text("…"))
                started.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!stopped && System.nanoTime() < deadline) Thread.sleep(5)
                sawStop = stopped
            }
        })
        val provider = LocalModelProvider({ "Local" }, { file }, model)
        val first = CompletableDeferred<AiEvent>()
        val job = launch { provider.chat(AiRequest("local", emptyList())).collect { first.complete(it) } }
        withTimeout(5_000) { first.await() }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancel()
        job.join()
        assertTrue(sawStop)
        val engine = engines.single()
        assertFalse(engine.closed)
        engine.stopped = true // left over; the next reply resets it
        val next = LocalModelProvider({ "Local" }, { file }, model).chat(AiRequest("local", emptyList())).first()
        assertEquals(AiEvent.Text("…"), next)
        model.releaseNow()
    }

    @Test fun `images are refused`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val model = holder(engines, { FakeEngine() })
        val events = LocalModelProvider({ "Local" }, { file }, model)
            .chat(AiRequest("local", listOf(AiMessage(app.stillwater.ai.data.AiRole.USER, "x", images = listOf(byteArrayOf(1)))))).toList()
        assertEquals(1, events.size)
        assertTrue(events.single() is AiEvent.Failed)
        assertTrue(engines.isEmpty())
    }

    @Test fun `a long chat is summarised by the model, reported, and the summary is reused`() = runTest {
        val engines = mutableListOf<FakeEngine>()
        val file = modelFile()
        val requests = mutableListOf<AiRequest>()
        val model = holder(engines, {
            FakeEngine { request, emit ->
                requests += request
                if (request.messages.first().text == EngineSummariser.SUMMARY_INSTRUCTIONS) emit(AiEvent.Text("They talked about cats."))
                else emit(AiEvent.Text("Reply"))
            }
        })
        val cache = LocalSummaryCache()
        val provider = LocalModelProvider({ "Local" }, { file }, model, summaries = cache)
        val history = listOf(AiMessage(app.stillwater.ai.data.AiRole.SYSTEM, "Be brief.")) + List(40) { i ->
            AiMessage(if (i % 2 == 0) app.stillwater.ai.data.AiRole.USER else app.stillwater.ai.data.AiRole.ASSISTANT, "Message $i " + "word ".repeat(80))
        }
        val events = provider.chat(AiRequest("local", history)).toList()

        val fitted = events.filterIsInstance<AiEvent.Fitted>().single().cut
        assertTrue(fitted.summarisedMessages > 0)
        assertEquals(AiEvent.Done, events.last())
        assertEquals(2, requests.size)
        val (summaryRequest, reply) = requests
        assertTrue(summaryRequest.tools.isEmpty())
        assertTrue(summaryRequest.messages[1].text.contains("Owner: Message 0"))
        assertTrue(reply.messages.first().text.startsWith("Be brief.\n\n${LocalContextBudget.SUMMARY_HEADER}\nThey talked about cats."))
        assertEquals(history.last(), reply.messages.last())
        assertTrue(reply.messages.sumOf { LocalContextBudget().tokens(it) } <= localMessageBudget(emptyList()))

        // The next reply in the same chat finds the summary in the cache.
        requests.clear()
        provider.chat(AiRequest("local", history + AiMessage(app.stillwater.ai.data.AiRole.ASSISTANT, "Reply") +
            AiMessage(app.stillwater.ai.data.AiRole.USER, "Thanks"))).toList()
        assertEquals(1, requests.size)
        model.releaseNow()
    }

    @Test fun `the message budget leaves room for the reply and the tools`() {
        val tools = listOf(AiToolSpec("search_library", "Search titles.", """{"type":"object"}"""))
        assertEquals(LOCAL_CONTEXT_TOKENS - LOCAL_REPLY_TOKENS - LOCAL_TEMPLATE_MARGIN_TOKENS, localMessageBudget(emptyList()))
        assertTrue(localMessageBudget(tools) < localMessageBudget(emptyList()))
    }
}
