package app.stillwater.ai.provider

import app.stillwater.ai.data.AiRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Base64
import java.util.concurrent.TimeUnit

class OpenAiCompatibleProviderTest {
    private val server = MockWebServer()
    private var key: String? = null
    private lateinit var provider: OpenAiCompatibleProvider

    @Before fun setUp() {
        server.start()
        provider = OpenAiCompatibleProvider(OkHttpClient(), server.url("/v1").toString()) { key }
    }

    @After fun tearDown() = server.close()

    private fun res(name: String) = javaClass.getResourceAsStream("/ai/$name")!!.readBytes().decodeToString()

    private fun sse(name: String) {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(res(name)).build())
    }

    private fun ask(text: String = "hi", images: List<ByteArray> = emptyList(), tools: List<AiToolSpec> = emptyList()) =
        runBlocking {
            provider.chat(AiRequest("m", listOf(AiMessage(AiRole.USER, text, images)), tools)).toList()
        }

    @Test fun `a usage only chunk reports measured input tokens`() {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
            .body("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":127}}\n\ndata: [DONE]\n\n").build())
        assertEquals(listOf(AiEvent.InputUsage(127L), AiEvent.Done), ask())
    }

    @Test fun `model list is parsed`() = runBlocking {
        server.enqueue(MockResponse.Builder().body("""{"object":"list","data":[{"id":"a"},{"id":"b","owned_by":"x"}]}""").build())
        assertEquals(listOf("a", "b"), provider.listModels())
        assertEquals("/v1/models", server.takeRequest().url.encodedPath)
    }

    @Test fun `model catalog keeps display names and falls back to IDs`() = runBlocking {
        server.enqueue(MockResponse.Builder().body(
            """{"data":[{"id":"a","name":"Named model"},{"id":"b"},{"name":"No ID"}]}""",
        ).build())
        assertEquals(listOf(AiModel("a", "Named model"), AiModel("b")), provider.modelCatalog())
    }

    @Test fun `a text stream yields the deltas then Done`() {
        sse("text-stream.sse")
        val events = ask()
        assertEquals("Hello there", events.filterIsInstance<AiEvent.Text>().joinToString("") { it.delta })
        assertEquals(AiEvent.Done, events.last())
        assertEquals(1, events.count { it == AiEvent.Done })
    }

    @Test fun `a stream without DONE still ends with Done`() {
        sse("no-done-stream.sse")
        val events = ask()
        assertEquals("Hi!", events.filterIsInstance<AiEvent.Text>().joinToString("") { it.delta })
        assertEquals(AiEvent.Done, events.last())
    }

    @Test fun `tool call arguments split across chunks assemble into one call`() {
        sse("tool-stream.sse")
        val events = ask()
        val calls = events.filterIsInstance<AiEvent.ToolCalls>().single().calls
        assertEquals(listOf(AiToolCall("call_1", "search_library", """{"query":"cats"}""")), calls)
        assertEquals(AiEvent.Done, events.last())
    }

    @Test fun `deltas without index are matched by id or the running call`() {
        sse("tool-no-index-stream.sse")
        val calls = ask().filterIsInstance<AiEvent.ToolCalls>().single().calls
        assertEquals(listOf(AiToolCall("call_9", "open_file", """{"id":"f1"}""")), calls)
    }

    @Test fun `images are sent as data urls and tools as functions`() {
        sse("text-stream.sse")
        val jpeg = byteArrayOf(1, 2, 3)
        ask(
            images = listOf(jpeg),
            tools = listOf(AiToolSpec("t", "does t", """{"type":"object","properties":{}}""")),
        )
        val sent = server.takeRequest().body!!.utf8()
        assertTrue(sent, sent.contains("\"url\":\"data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg) + "\""))
        assertTrue(sent, sent.contains("\"type\":\"image_url\""))
        assertTrue(sent, sent.contains("\"stream\":true"))
        assertTrue(sent, sent.contains("\"type\":\"function\"") && sent.contains("\"name\":\"t\""))
    }

    @Test fun `a slow collector still receives every delta in order and one Done`() {
        val n = 500
        val body = (0 until n).joinToString("") { """data: {"choices":[{"delta":{"content":"$it,"}}]}""" + "\n\n" } + "data: [DONE]\n\n"
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build())
        val events = runBlocking {
            provider.chat(AiRequest("m", listOf(AiMessage(AiRole.USER, "hi")))).onEach { delay(2) }.toList()
        }
        assertEquals((0 until n).joinToString("") { "$it," }, events.filterIsInstance<AiEvent.Text>().joinToString("") { it.delta })
        assertEquals(AiEvent.Done, events.last())
        assertEquals(1, events.count { it == AiEvent.Done })
    }

    @Test fun `the Authorization header is sent only when a key is set`() {
        sse("text-stream.sse")
        ask()
        assertNull(server.takeRequest().headers["Authorization"])
        key = "k"
        sse("text-stream.sse")
        ask()
        assertEquals("Bearer k", server.takeRequest().headers["Authorization"])
    }

    @Test fun `401 gives the key message`() {
        server.enqueue(MockResponse.Builder().code(401).body("""{"error":"no"}""").build())
        assertEquals(listOf<AiEvent>(AiEvent.Failed("The server rejected the API key")), ask())
    }

    @Test fun `404 and other codes map to their messages`() {
        server.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(listOf<AiEvent>(AiEvent.Failed("The server doesn't have this model")), ask())
        server.enqueue(MockResponse.Builder().code(418).build())
        assertEquals(listOf<AiEvent>(AiEvent.Failed("The server returned an error (418)")), ask())
    }

    @Test fun `a busy provider is reported plainly, with its own message, and marked worth retrying`() {
        server.enqueue(MockResponse.Builder().code(503)
            .body("""[{"error":{"code":503,"message":"The model is overloaded. Please try again later.","status":"UNAVAILABLE"}}]""").build())
        val failed = ask().single() as AiEvent.Failed
        assertTrue(failed.retryable)
        assertTrue(failed.message, failed.message.startsWith("The provider is busy or having a problem right now (503)"))
        assertTrue(failed.message, failed.message.endsWith("The provider said: The model is overloaded. Please try again later."))
        server.enqueue(MockResponse.Builder().code(401).build())
        assertFalse((ask().single() as AiEvent.Failed).retryable)
    }

    @Test fun `a failed model list shows the provider's own message, without the key`() {
        key = "private-key"
        server.enqueue(MockResponse.Builder().code(400)
            .body("""{"type":"error","error":{"type":"invalid_request_error","message":"model list refused for private-key"}}""").build())
        val error = runCatching { runBlocking { provider.listModels() } }.exceptionOrNull()!!
        assertEquals("The server returned an error (400). The provider said: model list refused for •••", error.message)
    }

    @Test fun `a Claude key scoped to the whole organization gets plain instructions, on both calls`() {
        val body = """{"type":"error","error":{"type":"invalid_request_error","message":"This API key is not scoped to a workspace, so this request must include the anthropic-workspace-id header with the ID of the workspace to use. Add the header, or use an API key that is scoped to a workspace."}}"""
        server.enqueue(MockResponse.Builder().code(400).body(body).build())
        val listing = runCatching { runBlocking { provider.listModels() } }.exceptionOrNull()!!
        assertTrue(listing.message, listing.message!!.contains("set Scope to one workspace"))
        server.enqueue(MockResponse.Builder().code(400).body(body).build())
        val failed = ask().single() as AiEvent.Failed
        assertTrue(failed.message, failed.message.contains("set Scope to one workspace"))
        assertFalse(failed.retryable)
    }

    @Test fun `a provider message never shows the API key`() {
        key = "private-key"
        server.enqueue(MockResponse.Builder().code(429).body("""{"error":{"message":"Quota exceeded for key private-key"}}""").build())
        val failed = ask().single() as AiEvent.Failed
        assertFalse(failed.message, failed.message.contains("private-key"))
        assertTrue(failed.retryable)
    }

    @Test fun `stream errors use fixed wording even if the server echoes a key`() {
        key = "private-key"
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
            .body("""data: {"error":{"message":"Echoed private-key"}}""" + "\n\n").build())
        assertEquals(listOf(AiEvent.Failed("The server returned an error while replying")), ask())
    }

    @Test fun `HTML on a successful status is explained as a format error`() {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>Model</html>").build())
        assertEquals(listOf(AiEvent.Failed("The server did not return a chat stream")), ask())
    }

    @Test fun `a dropped stream explains that the reply was interrupted`() {
        val partial = """data: {"choices":[{"delta":{"content":"Partial"}}]}""" + "\n\n"
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(partial)
            .setHeader("Content-Length", (partial.length + 20).toString()).onResponseEnd(SocketEffect.CloseSocket()).build())
        assertEquals(listOf(AiEvent.Text("Partial"), AiEvent.Failed("The connection closed during the reply", retryable = true)), ask())
    }

    @Test fun `redirects do not send model requests to a different endpoint`() {
        server.enqueue(MockResponse.Builder().code(307).addHeader("Location", server.url("/other")).build())
        sse("text-stream.sse")
        assertEquals(listOf(AiEvent.Failed("The server returned an error (307)")), ask())
        assertEquals(1, server.requestCount)
    }

    @Test fun `repeated names and indexless continuations assemble the first tool call`() {
        val deltas = listOf(
            """{"index":0,"id":"a","function":{"name":"search_library","arguments":"{\"query\":\""}}""",
            """{"index":1,"id":"b","function":{"name":"next","arguments":"{}"}}""",
            """{"function":{"name":"search_library","arguments":"cats\"}"}}""",
        )
        val body = deltas.joinToString("") { "data: {\"choices\":[{\"delta\":{\"tool_calls\":[$it]}}]}\n\n" }
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build())
        assertEquals(
            listOf(AiToolCall("a", "search_library", """{"query":"cats"}"""), AiToolCall("b", "next", "{}")),
            ask().filterIsInstance<AiEvent.ToolCalls>().single().calls,
        )
    }

    @Test fun `cancelling a request cancels the underlying chat and model list calls`() = runBlocking {
        for (listing in listOf(false, true)) {
            val cancelled = CompletableDeferred<Unit>()
            val http = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.complete(Unit) }
            }).build()
            val blockingProvider = OpenAiCompatibleProvider(http, server.url("/v1").toString()) { null }
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
            val job = launch {
                if (listing) blockingProvider.listModels()
                else blockingProvider.chat(AiRequest("m", emptyList())).toList()
            }
            assertTrue(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) != null })
            job.cancel()
            withTimeout(5_000) { cancelled.await(); job.join() }
        }
    }

    @Test fun `a closed port gives the unreachable message`() {
        val dead = MockWebServer().apply { start() }
        val url = dead.url("/v1").toString()
        dead.close()
        val p = OpenAiCompatibleProvider(OkHttpClient(), url) { null }
        val events = runBlocking { p.chat(AiRequest("m", listOf(AiMessage(AiRole.USER, "hi")))).toList() }
        assertEquals(listOf<AiEvent>(AiEvent.Failed("Couldn't reach the server", retryable = true)), events)
        try {
            runBlocking { p.listModels() }
            fail("expected a failure")
        } catch (e: AiProviderException) {
            assertEquals("Couldn't reach the server", e.message)
        }
    }
}
