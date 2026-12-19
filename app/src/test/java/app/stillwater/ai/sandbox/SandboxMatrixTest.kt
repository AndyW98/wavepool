package app.stillwater.ai.sandbox

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.actions.OpenLibraryFileAction
import app.stillwater.ai.actions.toolSpec
import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.AiAgent
import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.assistantActionRegistry
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ai.browser.BrowserCapability
import app.stillwater.ai.browser.BrowserSandbox
import app.stillwater.ai.browser.BrowserSession
import app.stillwater.ai.browser.PageModel
import app.stillwater.ai.browser.WebProfiles
import app.stillwater.ai.data.AiApprovalEntity
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.plugins.AssistantPlugins
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.AiToolCall
import app.stillwater.ai.provider.AiToolSpec
import app.stillwater.ai.provider.LOCAL_CONTEXT_TOKENS
import app.stillwater.ai.provider.LOCAL_TOOL_BUDGET_TOKENS
import app.stillwater.ai.provider.LocalChatModel
import app.stillwater.ai.provider.LocalModelProvider
import app.stillwater.ai.provider.LocalTextEngine
import app.stillwater.ai.provider.LocalToolSchemas
import app.stillwater.ai.workspace.AiWorkspace
import app.stillwater.ai.workspace.PythonResult
import app.stillwater.ai.workspace.SandboxLibraryCopy
import app.stillwater.ai.workspace.SandboxLocks
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * Every real assistant tool (built-ins, browser tools, workspace and Python, create_plugin, and one plugin per
 * step type plus mixed ones) against all 54 sandbox settings (network 3 × library 3 × code 3 × browser 2).
 *
 * The expected answer comes from [expect], an oracle written out here from the documented table, not from
 * [SandboxPolicy]. Each combination is checked on the pure policy and through the real [AiAgent]: which tools
 * the provider is offered, and what a forced call of every tool (offered or not) gets back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxMatrixTest {
    @get:Rule val temp = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private lateinit var fixture: TestLibrary
    private lateinit var db: StillwaterDatabase
    private lateinit var plugins: AssistantPlugins
    private lateinit var registry: AiActionRegistry

    /** Plugin id → its step ids, for the oracle. */
    private val pluginSteps = mutableMapOf<String, List<String>>()

    private enum class Expect { ALLOW, ASK, DENY }

    @Before fun setUp() = runBlocking<Unit> {
        fixture = TestLibrary(temp.newFolder())
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).build()
        plugins = AssistantPlugins(context)
        plugins.clear()
        // One plugin per step type create_plugin accepts, one with only Python, and two mixed ones.
        val single = STEP_TYPES.associateWith { listOf(it) }
        val definitions = single.mapKeys { "Only ${it.key}" } + mapOf(
            "Library and code" to listOf("search_library", "run_python"),
            "Every step" to STEP_TYPES,
        )
        for ((name, steps) in definitions) {
            val json = steps.joinToString(",") { """{"action":"$it","arguments":{}}""" }
            plugins.proposalAction.run("""{"name":"$name","description":"d","steps":[$json]}""")
        }
        plugins.proposalAction.run("""{"name":"Python only","description":"d","python":"print(1)"}""")
        for (plugin in plugins.plugins.value) {
            assertTrue(plugins.enable(plugin.id, true))
            pluginSteps[plugin.id] = plugin.permissions
        }
        assertEquals(STEP_TYPES.size + 3, pluginSteps.size)

        val session = BrowserSession(object : WebProfiles {
            override fun supported() = true
            override fun create(name: String) = Unit
            override fun delete(name: String) = Unit
            override fun names() = emptyList<String>()
        }) { error("No page: nothing may run in this test") }
        registry = assistantActionRegistry(
            fixture.library,
            OpenLibraryFileAction { _, _ -> error("Nothing may run in this test") },
            plugins,
            BrowserActions(session, { _, _ -> AiTier.ALLOW }),
            AiWorkspace({ _, _ -> error("Nothing may run in this test") }, { error("No network") }),
            SandboxLibraryCopy(fixture.library, fixture.storage, SandboxLocks()),
        )
        // Every tool asks (never Never, so the tier hides nothing). With the owner always answering Deny,
        // a prompt without a sandbox reason means the sandbox allowed the call and nothing ever runs.
        for (action in registry.actions) if (action !is BrowserAction) db.ai().setApproval(AiApprovalEntity(action.id, AiTier.ASK))
        val approvals = AiApprovals(db.ai())
        BrowserCapability.entries.forEach { approvals.setCapabilityTier(it, AiTier.ASK) }
    }

    @After fun tearDown() {
        plugins.clear()
        db.close()
        fixture.close()
    }

    /** The documented table, independent of [SandboxPolicy]. */
    private fun expect(id: String, s: SandboxSettings): Expect = when {
        id in pluginSteps -> if (pluginSteps.getValue(id).any { expect(it, s) == Expect.DENY }) Expect.DENY else Expect.ALLOW
        // #26: the browser needs Network too; Ask each time asks (once per new host in a session).
        id.startsWith("browser_") -> when {
            !s.browser || s.network == SandboxSwitch.OFF -> Expect.DENY
            s.network == SandboxSwitch.ASK -> Expect.ASK
            else -> Expect.ALLOW
        }
        id == "search_library" || id == "open_library_file" ->
            if (s.libraryAccess == SandboxLibraryAccess.NONE) Expect.DENY else Expect.ALLOW
        id == "queue_download" -> when {
            s.libraryAccess != SandboxLibraryAccess.READ_WRITE || s.network == SandboxSwitch.OFF -> Expect.DENY
            s.network == SandboxSwitch.ASK -> Expect.ASK
            else -> Expect.ALLOW
        }
        id in LIBRARY_WRITE_TOOLS -> if (s.libraryAccess == SandboxLibraryAccess.READ_WRITE) Expect.ALLOW else Expect.DENY
        id in CODE_TOOLS -> code(s)
        // #19: library write (or read) and Run code, both; a denial on either side wins over an ask.
        id == "copy_sandbox_file_to_library" ->
            if (s.libraryAccess != SandboxLibraryAccess.READ_WRITE) Expect.DENY else code(s)
        id == "copy_library_file_to_sandbox" ->
            if (s.libraryAccess == SandboxLibraryAccess.NONE) Expect.DENY else code(s)
        id in setOf("create_plugin", "request_sandbox_folder", "request_sandbox_file_read") -> Expect.ALLOW
        else -> error("The matrix has no expectation for $id: add it")
    }

    private fun code(s: SandboxSettings) = when (s.codeExecution) {
        SandboxSwitch.OFF -> Expect.DENY
        SandboxSwitch.ASK -> Expect.ASK
        SandboxSwitch.ON -> Expect.ALLOW
    }

    /** Why the pure policy asks: Run code's question or Network's. */
    private fun askReason(action: AiAction) =
        if (action is BrowserAction || action.id == "queue_download") "this sandbox asks before using the network"
        else "this sandbox asks before running code"

    /** What the approval card says: for the browser, that it asks before each new site. */
    private fun promptReason(action: AiAction) =
        if (action is BrowserAction) AiAgent.BROWSER_NETWORK_ASK else askReason(action)

    private fun environmentReason(action: AiAction): String? =
        when (action.id) {
            "request_sandbox_folder" -> "One-time grant to create one empty folder. The folder stays until you remove it."
            "request_sandbox_file_read" -> "Read one bounded slice of this file now. File contents will be shared with the selected model."
            else -> null
        }

    private fun SandboxVerdict.expect() = when (this) {
        SandboxVerdict.Allowed -> Expect.ALLOW
        is SandboxVerdict.NeedsAsk -> Expect.ASK
        is SandboxVerdict.Denied -> Expect.DENY
    }

    private fun policy(action: AiAction, settings: SandboxSettings) = SandboxPolicy.check(settings, action) { registry[it] }

    @Test fun `an environment grant is single use and cannot mutate another sandbox or create missing parents`() = runBlocking<Unit> {
        val actionId = "request_sandbox_folder"
        val folder = temp.newFolder()
        val other = temp.newFolder()
        val activities = mutableListOf<SandboxActivity>()
        val agent = AiAgent(registry, AiApprovals(db.ai()))
        db.ai().setApproval(AiApprovalEntity(actionId, AiTier.ALLOW))
        var activeFolder = folder
        suspend fun request(decision: Decision, path: String = "output", switchFolder: Boolean = false) {
            val provider = object : AiProvider {
                var round = 0
                override suspend fun listModels() = listOf("model")
                override fun chat(request: AiRequest) = flowOf(
                    if (round++ == 0) AiEvent.ToolCalls(listOf(
                        AiToolCall("one", actionId, """{"path":"$path","reason":"Organize files"}"""),
                    )) else AiEvent.Text("Answer"),
                    AiEvent.Done,
                )
            }
            agent.run(
                provider, "model", emptyList(), true, { SandboxSettings.ALL_OFF },
                sandboxFolder = { activeFolder }, activity = { activities += it },
            ) { prompt ->
                assertTrue(!prompt.canAlwaysAllow)
                if (switchFolder) activeFolder = other
                decision
            }.toList()
        }

        request(Decision.ALWAYS_ALLOW)
        request(Decision.DENY)
        request(Decision.ALLOW_ONCE, switchFolder = true)
        assertTrue(folder.listFiles().orEmpty().isEmpty())
        assertTrue(other.listFiles().orEmpty().isEmpty())
        activeFolder = folder
        request(Decision.ALLOW_ONCE, path = "missing/child")
        assertTrue(folder.listFiles().orEmpty().isEmpty())
        request(Decision.ALLOW_ONCE)
        assertTrue(folder.resolve("output").isDirectory)
        assertEquals(
            listOf(ActivityOutcome.DENIED, ActivityOutcome.DENIED, ActivityOutcome.DENIED, ActivityOutcome.FAILED, ActivityOutcome.DONE),
            activities.filterIsInstance<SandboxActivity.ToolCall>().map { it.outcome },
        )
    }

    @Test fun `the registry has every kind of tool the matrix is about`() {
        val ids = registry.actions.map { it.id }.toSet()
        assertTrue(
            ids.containsAll(listOf("search_library", "open_library_file", "queue_download", "create_plugin") + CODE_TOOLS + LIBRARY_WRITE_TOOLS + COPY_TOOLS),
        )
        assertEquals(8, registry.actions.count { it is BrowserAction })
        assertEquals(pluginSteps.keys, registry.actions.filterIsInstance<AiActionSequence>().map { it.id }.toSet())
        assertEquals(54, COMBINATIONS.size)
        assertEquals(54, COMBINATIONS.toSet().size)
    }

    @Test fun `the pure policy matches the table for every tool and every combination`() {
        for (settings in COMBINATIONS) for (action in registry.actions) {
            val verdict = policy(action, settings)
            assertEquals("${action.id} in $settings", expect(action.id, settings), verdict.expect())
            when (verdict) {
                is SandboxVerdict.Denied ->
                    if (action is AiActionSequence) assertTrue(verdict.reason, verdict.reason.startsWith("${action.id} step "))
                is SandboxVerdict.NeedsAsk -> assertEquals(askReason(action), verdict.reason)
                SandboxVerdict.Allowed -> Unit
            }
        }
    }

    @Test fun `network decides only code's network requests, in every combination`() = runBlocking<Unit> {
        for (settings in COMBINATIONS) {
            val asked = mutableListOf<String>()
            for (answer in listOf(true, false)) {
                val call = SandboxCall({ null }, { settings }) { reason, _ -> asked += reason; answer }
                val refusal = call.networkRefusal("""{"method":"GET","url":"https://example.test/"}""")
                when (settings.network) {
                    SandboxSwitch.OFF -> {
                        assertEquals("Not allowed in this chat's sandbox: network access is off in this sandbox", refusal)
                        assertEquals(false, call.networkOffered())
                    }
                    SandboxSwitch.ASK -> {
                        assertEquals(if (answer) null else SandboxCall.NETWORK_DENIED, refusal)
                        assertEquals(true, call.networkOffered())
                    }
                    SandboxSwitch.ON -> {
                        assertEquals(null, refusal)
                        assertEquals(true, call.networkOffered())
                    }
                }
            }
            assertEquals(
                if (settings.network == SandboxSwitch.ASK) List(2) { "this sandbox asks before using the network" } else emptyList(),
                asked,
            )
        }
    }

    @Test fun `through the agent every tool is offered, asked or refused as the table says`() = runBlocking<Unit> {
        val agent = AiAgent(registry, AiApprovals(db.ai()), currentHost = { "example.test" })
        val ids = registry.actions.map { it.id }
        val folder = temp.newFolder()
        for (settings in COMBINATIONS) {
            val provider = ForcingProvider(ids)
            val prompts = mutableListOf<Pair<String, String?>>()
            val events = agent.run(
                provider, "model", emptyList(), true, { settings }, canSeeImages = true,
                sandboxFolder = { folder }, sandboxId = { "default" },
                browserSandbox = { BrowserSandbox("default", "Default", BrowserSandbox.profileName("default", 0)) },
            ) { approval ->
                prompts += approval.action.id to approval.sandboxReason
                Decision.DENY
            }.toList()
            val where = "in $settings"

            assertEquals(where, ids.filter { expect(it, settings) != Expect.DENY }, provider.requests.first().tools.map { it.name })
            assertTrue(where, events.none { it is AgentEvent.ActionStarted })
            assertEquals(where, AgentEvent.Done, events.last())

            val results = provider.requests[1].messages.filter { it.role == AiRole.TOOL }.associate { it.toolCallId to it.text }
            val expectedPrompts = mutableListOf<Pair<String, String?>>()
            for (action in registry.actions) {
                val browser = action is BrowserAction
                fun shown(text: String) = if (browser) PageModel.untrusted(text) else text
                val result = results.getValue("call_${action.id}")
                when (expect(action.id, settings)) {
                    Expect.DENY -> {
                        val verdict = policy(action, settings) as SandboxVerdict.Denied
                        assertEquals("${action.id} $where", shown(SandboxPolicy.refusal(verdict)), result)
                    }
                    Expect.ASK -> {
                        assertEquals("${action.id} $where", shown(DENIED), result)
                        expectedPrompts += action.id to promptReason(action)
                    }
                    Expect.ALLOW -> {
                        assertEquals("${action.id} $where", shown(DENIED), result)
                        expectedPrompts += action.id to environmentReason(action)
                    }
                }
            }
            assertEquals(where, expectedPrompts, prompts)
        }
    }

    @Test fun `the on-device model is offered and may call every tool the sandbox allows`() = runBlocking<Unit> {
        val offered = Collections.synchronizedList(mutableListOf<List<String>>())
        val engine = object : LocalTextEngine {
            override fun load() = Unit
            override fun reset() = Unit
            override fun stop() = Unit
            override fun close() = Unit
            override fun generate(request: AiRequest, emit: (AiEvent) -> Unit) {
                if (request.messages.lastOrNull()?.role == AiRole.TOOL) return emit(AiEvent.Text("Answer"))
                if (request.messages.lastOrNull()?.role != AiRole.USER) {
                    offered += request.tools.map { it.name }
                    // A misbehaving model calls every tool; calls to tools that weren't offered are invalid (#22)...
                    emit(AiEvent.ToolCalls(registry.actions.map { AiToolCall("call_${it.id}", it.id, validArguments(it.toolSpec())) }))
                } else {
                    // ...so it is corrected and calls only the offered ones, which the agent's sandbox check then decides.
                    emit(AiEvent.ToolCalls(request.tools.map { AiToolCall("call_${it.name}", it.name, validArguments(it)) }))
                }
            }
        }
        val file = temp.newFile("model.gguf").apply { writeText("GGUF") }
        val scope = CoroutineScope(Job())
        try {
            val local = LocalModelProvider({ "Local" }, { file }, LocalChatModel({ engine }, {}, scope))
            val recording = RecordingProvider(local)
            val agent = AiAgent(registry, AiApprovals(db.ai()), currentHost = { "example.test" })
            // The on-device model can't see images, so tools that return a screenshot are left out; nothing else is.
            val textOnly = registry.actions.filterNot { it is BrowserAction && it.imageOutput }
            val folder = temp.newFolder()
            assertEquals(listOf("browser_screenshot"), registry.actions.map { it.id } - textOnly.map { it.id }.toSet())
            for (settings in COMBINATIONS) {
                offered.clear()
                val prompts = mutableListOf<Pair<String, String?>>()
                agent.run(
                    recording, "model", emptyList(), true, { settings },
                    sandboxFolder = { folder }, sandboxId = { "default" },
                    browserSandbox = { BrowserSandbox("default", "Default", BrowserSandbox.profileName("default", 0)) },
                ) { approval ->
                    prompts += approval.action.id to approval.sandboxReason
                    Decision.DENY
                }.toList()
                val where = "in $settings"
                val allowed = textOnly.filter { expect(it.id, settings) != Expect.DENY }
                assertEquals(where, allowed.map { it.id }, offered.single())
                assertEquals(where, allowed.map { it.id }, recording.requests.first().tools.map { it.name })
                val results = recording.requests[1].messages.filter { it.role == AiRole.TOOL }.associate { it.toolCallId to it.text }
                assertEquals(where, allowed.map { "call_${it.id}" }.toSet(), results.keys)
                val expectedPrompts = mutableListOf<Pair<String, String?>>()
                for (action in allowed) {
                    val shown = if (action is BrowserAction) PageModel.untrusted(DENIED) else DENIED
                    assertEquals("${action.id} $where", shown, results.getValue("call_${action.id}"))
                    expectedPrompts += action.id to if (expect(action.id, settings) == Expect.ASK) promptReason(action) else environmentReason(action)
                }
                assertEquals(where, expectedPrompts, prompts)
                recording.requests.clear()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun `the on-device tool list fits its context budget`() {
        val textOnly = registry.actions.filterNot { it is BrowserAction && it.imageOutput }
        val builtIn = textOnly.filterNot { it is AiActionSequence }.map { it.toolSpec() }
        val withPlugins = textOnly.map { it.toolSpec() }
        val sizes = listOf(builtIn, withPlugins).map { tools ->
            listOf(tools.size, LocalToolSchemas.estimateTokens(tools), LocalToolSchemas.estimateTokens(tools.map(LocalToolSchemas::compact)))
        }
        println("On-device tool schemas (tools, full tokens, compact tokens, estimated as chars/4): built-in ${sizes[0]}, with test plugins ${sizes[1]}")
        // Every built-in tool in full is over the switch point, so the provider sends them compact: well under half
        // the context, leaving the rest for the conversation and the reply.
        for ((tools, full, compact) in sizes) {
            assertTrue(sizes.toString(), full > LOCAL_TOOL_BUDGET_TOKENS)
            assertTrue(sizes.toString(), compact < full * 3 / 4)
            if (tools == builtIn.size) assertTrue(sizes.toString(), compact <= LOCAL_CONTEXT_TOKENS / 2)
        }
        assertEquals(builtIn.map(LocalToolSchemas::compact), LocalToolSchemas.fit(builtIn))
        // Library read alone (the old fixed list) still goes in full.
        val libraryRead = builtIn.filter { it.name == "search_library" || it.name == "open_library_file" }
        assertEquals(libraryRead, LocalToolSchemas.fit(libraryRead))
    }

    @Test fun `the agent refuses a tool its provider filters out even if the provider lets the call through`() = runBlocking<Unit> {
        // The agent's own allowsTool check, in case a provider forgets to filter its calls.
        val leaky = object : AiProvider {
            val requests = mutableListOf<AiRequest>()
            override suspend fun listModels() = listOf("model")
            override fun allowsTool(name: String) = name in FILTERED
            override fun chat(request: AiRequest) = flowOf(
                if (requests.isEmpty()) AiEvent.ToolCalls(registry.actions.map { AiToolCall("call_${it.id}", it.id, "{}") })
                else AiEvent.Text("Answer"),
                AiEvent.Done,
            ).also { requests += request }
        }
        val events = AiAgent(registry, AiApprovals(db.ai())).run(leaky, "model", emptyList(), true, { SandboxSettings.ALL_ON }) { _ ->
            Decision.DENY
        }.toList()
        assertTrue(events.none { it is AgentEvent.ActionStarted })
        assertEquals(FILTERED, leaky.requests.first().tools.map { it.name }.toSet())
        val results = leaky.requests[1].messages.filter { it.role == AiRole.TOOL }.associate { it.toolCallId to it.text }
        for (action in registry.actions) {
            val result = results.getValue("call_${action.id}")
            when {
                action.id in FILTERED -> assertEquals(DENIED, result)
                action is BrowserAction -> assertEquals(action.id, PageModel.untrusted(INVALID), result)
                else -> assertEquals(action.id, INVALID, result)
            }
        }
    }

    /** Offers what the agent sends; the first round calls every tool, the next one answers. */
    private class ForcingProvider(private val ids: List<String>) : AiProvider {
        val requests = mutableListOf<AiRequest>()
        override suspend fun listModels() = listOf("model")
        override fun chat(request: AiRequest) = flowOf(
            if (requests.isEmpty()) AiEvent.ToolCalls(ids.map { AiToolCall("call_$it", it, arguments(it)) }) else AiEvent.Text("Answer"),
            AiEvent.Done,
        ).also { requests += request }
    }

    /** Records the requests the agent sends to [delegate]. */
    private class RecordingProvider(private val delegate: AiProvider) : AiProvider by delegate {
        val requests = mutableListOf<AiRequest>()
        override fun chat(request: AiRequest) = delegate.chat(request).also { requests += request }
    }

    private companion object {
        const val DENIED = "The action was denied"
        const val INVALID = "The model sent an invalid action"

        /** A provider-side filter, for the agent's own allowsTool check. */
        val FILTERED = setOf("search_library", "open_library_file")

        /** The least arguments [tool]'s schema accepts: each required argument with a value of its type. */
        fun validArguments(tool: AiToolSpec): String {
            if (tool.name in setOf("request_sandbox_folder", "request_sandbox_file_read")) return arguments(tool.name)
            val schema = Json.parseToJsonElement(tool.parametersJsonSchema).jsonObject
            val properties = schema["properties"] as? JsonObject ?: return "{}"
            val required = (schema["required"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
            return buildJsonObject {
                for (name in required) put(name, sample(properties.getValue(name).jsonObject))
            }.toString()
        }

        private fun sample(property: JsonObject): JsonElement {
            (property["enum"] as? JsonArray)?.let { return it.first() }
            return when ((property["type"] as? JsonPrimitive)?.content) {
                "integer", "number" -> JsonPrimitive(1)
                "boolean" -> JsonPrimitive(false)
                "array" -> JsonArray(listOf(sample(property["items"] as? JsonObject ?: JsonObject(emptyMap()))))
                "object" -> JsonObject(emptyMap())
                else -> JsonPrimitive("https://example.test/")
            }
        }

        fun arguments(id: String) = when (id) {
            "browser_open" -> """{"url":"https://example.test/"}"""
            "request_sandbox_folder" -> """{"path":"output","reason":"Organize the generated files"}"""
            "request_sandbox_file_read" -> """{"path":"notes.txt","reason":"Read the task notes","duration":"once"}"""
            else -> "{}"
        }
        val CODE_TOOLS = listOf(
            "list_sandbox_files", "read_sandbox_file", "write_sandbox_file", "delete_sandbox_file", "make_sandbox_folder",
            "move_sandbox_file", "run_python",
        )
        val LIBRARY_WRITE_TOOLS = listOf(
            "create_library_note", "rename_library_file", "move_library_file", "tag_library_file", "trash_library_file",
        )
        val COPY_TOOLS = listOf("copy_sandbox_file_to_library", "copy_library_file_to_sandbox")
        val STEP_TYPES = listOf("search_library", "open_library_file") + CODE_TOOLS

        val COMBINATIONS: List<SandboxSettings> =
            SandboxSwitch.entries.flatMap { network ->
                SandboxLibraryAccess.entries.flatMap { library ->
                    SandboxSwitch.entries.flatMap { code ->
                        listOf(false, true).map { browser -> SandboxSettings(network, library, code, browser) }
                    }
                }
            }
    }
}
