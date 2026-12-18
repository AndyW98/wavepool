package app.stillwater.ai.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.data.AiApprovalEntity
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.AiToolCall
import app.stillwater.ai.provider.OpenAiCompatibleProvider
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.SandboxActivity
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.workspace.AiWorkspace
import app.stillwater.ai.workspace.PythonResult
import app.stillwater.ai.workspace.SandboxHttpRequest
import app.stillwater.ai.workspace.SandboxHttpResult
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** `AiAgent` records every tool call, with how it ended, in the sandbox's activity log (#20). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiAgentActivityTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: StillwaterDatabase
    private val recorded = mutableListOf<SandboxActivity>()

    private fun action(id: String, readOnly: Boolean = true, run: (String) -> String = { "Found 2 files" }) = object : AiAction {
        override val id = id
        override val description = id
        override val parametersJsonSchema = """{"type":"object"}"""
        override val readOnly = readOnly
        override suspend fun run(argumentsJson: String) = run(argumentsJson)
    }

    private class Scripted(private val calls: List<AiToolCall>) : AiProvider {
        private var round = 0
        override suspend fun listModels() = listOf("model")
        override fun chat(request: AiRequest) =
            flowOf(calls.getOrNull(round++)?.let { AiEvent.ToolCalls(listOf(it)) } ?: AiEvent.Text("Answer"), AiEvent.Done)
    }

    private suspend fun run(
        actions: List<AiAction>,
        calls: List<AiToolCall>,
        settings: SandboxSettings = SandboxSettings.ALL_ON,
        folder: File? = null,
        decide: suspend (PendingApproval) -> Decision = { error("No prompt expected") },
    ) {
        AiAgent(AiActionRegistry(actions), AiApprovals(db.ai())).run(
            Scripted(calls), "model", emptyList(), true, { settings }, sandboxFolder = { folder },
            activity = { recorded += it }, decide = decide,
        ).toList()
    }

    private val toolCalls get() = recorded.filterIsInstance<SandboxActivity.ToolCall>()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
    }
    @After fun tearDown() = db.close()

    @Test fun `an allowed call is recorded as done with its arguments and result`() = runBlocking<Unit> {
        run(listOf(action("search_library")), listOf(AiToolCall("1", "search_library", """{"query":"tax"}""")))
        assertEquals(
            listOf(SandboxActivity.ToolCall("search_library", """{"query":"tax"}""", ActivityOutcome.DONE, "Found 2 files")),
            recorded,
        )
    }

    @Test fun `a call the sandbox refuses is recorded as refused, without running`() = runBlocking<Unit> {
        var runs = 0
        run(
            listOf(action("search_library") { runs++; "x" }),
            listOf(AiToolCall("1", "search_library", "{}")),
            SandboxSettings.ALL_ON.copy(libraryAccess = SandboxLibraryAccess.NONE),
        )
        assertEquals(0, runs)
        val entry = toolCalls.single()
        assertEquals(ActivityOutcome.REFUSED, entry.outcome)
        assertTrue(entry.result.startsWith(SandboxPolicy.REFUSAL_PREFIX))
    }

    @Test fun `a call the owner denies, or has set to Never, is recorded as denied`() = runBlocking<Unit> {
        db.ai().setApproval(AiApprovalEntity("search_library", AiTier.ASK))
        run(listOf(action("search_library")), listOf(AiToolCall("1", "search_library", "{}"))) { Decision.DENY }
        db.ai().setApproval(AiApprovalEntity("search_library", AiTier.NEVER))
        run(listOf(action("search_library")), listOf(AiToolCall("1", "search_library", "{}")))
        assertEquals(listOf(ActivityOutcome.DENIED, ActivityOutcome.DENIED), toolCalls.map { it.outcome })
    }

    @Test fun `invalid arguments, unknown tools, failing tools and thrown errors are recorded as failed`() = runBlocking<Unit> {
        val tools = listOf(
            action("search_library") { throw IllegalArgumentException("bad") },
            action("open_library_file") { "Couldn't open that file." },
        )
        run(
            tools,
            listOf(
                AiToolCall("1", "search_library", "not json"),
                AiToolCall("2", "made_up_tool", "{}"),
                AiToolCall("3", "search_library", "{}"),
                AiToolCall("4", "open_library_file", "{}"),
            ),
        )
        assertEquals(listOf("search_library", "made_up_tool", "search_library", "open_library_file"), toolCalls.map { it.toolId })
        assertTrue(toolCalls.all { it.outcome == ActivityOutcome.FAILED })

        recorded.clear()
        val crash = runCatching {
            run(listOf(action("search_library") { throw IllegalStateException("boom") }), listOf(AiToolCall("1", "search_library", "{}")))
        }
        assertTrue(crash.isFailure)
        assertEquals(listOf(ActivityOutcome.FAILED), toolCalls.map { it.outcome })
        assertEquals("IllegalStateException", toolCalls.single().result)
    }

    @Test fun `a plugin's steps are rows of their own and the plugin takes its last step's outcome`() = runBlocking<Unit> {
        val plugin = object : AiActionSequence {
            override val id = "plugin_report"
            override val description = "Report"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val readOnly = true
            override fun steps() = listOf("search_library" to """{"query":"a"}""", "run_python" to """{"code":"print(1)"}""")
            override suspend fun run(argumentsJson: String) = error("Runs step by step")
        }
        db.ai().setApproval(AiApprovalEntity("plugin_report", AiTier.ALLOW))
        db.ai().setApproval(AiApprovalEntity("run_python", AiTier.ALLOW))
        run(
            listOf(plugin, action("search_library"), action("run_python", readOnly = false) { "Couldn't start the on-device Python sandbox." }),
            listOf(AiToolCall("1", "plugin_report", "{}")),
        )
        assertEquals(listOf("search_library", "run_python", "plugin_report"), toolCalls.map { it.toolId })
        assertEquals(
            listOf(ActivityOutcome.DONE, ActivityOutcome.FAILED, ActivityOutcome.FAILED),
            toolCalls.map { it.outcome },
        )
    }

    @Test fun `python reports its runs and network requests through the agent`() = runBlocking<Unit> {
        val folder = temp.newFolder("sandbox")
        val workspace = AiWorkspace({ _, net ->
            net.request(SandboxHttpRequest("https://example.test/data?key=secret"))
            net.request(SandboxHttpRequest("https://example.test/other", method = "post"))
            PythonResult(output = "done", changed = mapOf("out.txt" to "hi".toByteArray()))
        }, { request -> if (request.method == "GET") SandboxHttpResult(200) else SandboxHttpResult(error = "Couldn't reach the HTTP server.") })
        db.ai().setApproval(AiApprovalEntity("run_python", AiTier.ALLOW))
        run(
            workspace.actions, listOf(AiToolCall("1", "run_python", """{"code":"print(1)"}""")),
            SandboxSettings.ALL_ON, folder,
        )
        val network = recorded.filterIsInstance<SandboxActivity.NetworkRequest>()
        assertEquals(listOf("GET", "POST"), network.map { it.method })
        assertEquals(listOf(ActivityOutcome.DONE, ActivityOutcome.FAILED), network.map { it.outcome })
        assertEquals("HTTP 200", network.first().result)
        val python = recorded.filterIsInstance<SandboxActivity.PythonRun>().single()
        assertEquals(ActivityOutcome.DONE, python.outcome)
        assertEquals(1, python.filesChanged)
        assertTrue(python.durationMs >= 0)
        assertEquals(ActivityOutcome.DONE, toolCalls.single().outcome)
        assertTrue(recorded.last() is SandboxActivity.ToolCall)
    }

    @Test fun `network off audits a refused Python request while the trusted model answers`() = runBlocking<Unit> {
        val folder = temp.newFolder("offline")
        val workspace = AiWorkspace({ _, network ->
            val denied = network.request(SandboxHttpRequest("https://untrusted-tool.test/"))
            assertEquals("Sandbox network access is off.", denied.error)
            PythonResult(output = "local work")
        }, { error("The request must be refused before HTTP or DNS") })
        db.ai().setApproval(AiApprovalEntity("run_python", AiTier.ALLOW))
        MockWebServer().use { server ->
            server.start()
            fun reply(json: String) = MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
                .body("data: $json\n\ndata: [DONE]\n\n").build()
            server.enqueue(reply(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"python","function":{"name":"run_python","arguments":"{\"code\":\"pass\"}"}}]}}]}""",
            ))
            server.enqueue(reply("""{"choices":[{"delta":{"content":"Done offline"}}]}"""))
            val provider = OpenAiCompatibleProvider(OkHttpClient(), server.url("/v1").toString()) { "model-key" }

            val events = AiAgent(AiActionRegistry(workspace.actions), AiApprovals(db.ai())).run(
                provider, "model", emptyList(), true, { SandboxSettings(codeExecution = SandboxSwitch.ON) },
                sandboxFolder = { folder }, activity = { recorded += it },
            ) { error("An offline request must not ask") }.toList()

            assertTrue(AgentEvent.Text("Done offline") in events)
            assertEquals(ActivityOutcome.REFUSED, recorded.filterIsInstance<SandboxActivity.NetworkRequest>().single().outcome)
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("/v1/chat/completions", request.target)
                assertEquals("Bearer model-key", request.headers["Authorization"])
            }
        }
    }

    @Test fun `network requests refused by the sandbox or denied by the owner are recorded`() = runBlocking<Unit> {
        val folder = temp.newFolder("asking")
        var sent = 0
        val workspace = AiWorkspace({ _, net ->
            net.request(SandboxHttpRequest("https://example.test/"))
            PythonResult(error = "Traceback (most recent call last):\n  File x\nValueError: nope\n")
        }, { sent++; SandboxHttpResult(200) })
        db.ai().setApproval(AiApprovalEntity("run_python", AiTier.ALLOW))
        run(
            workspace.actions, listOf(AiToolCall("1", "run_python", """{"code":"x"}""")),
            SandboxSettings.ALL_ON.copy(network = SandboxSwitch.ASK), folder,
        ) { Decision.DENY }
        assertEquals(0, sent)
        assertEquals(ActivityOutcome.DENIED, recorded.filterIsInstance<SandboxActivity.NetworkRequest>().single().outcome)
        val python = recorded.filterIsInstance<SandboxActivity.PythonRun>().single()
        assertEquals(ActivityOutcome.FAILED, python.outcome)
        assertEquals("Python stopped: ValueError: nope", python.result)
    }
}
