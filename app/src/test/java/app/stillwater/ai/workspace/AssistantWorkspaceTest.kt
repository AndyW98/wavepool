package app.stillwater.ai.workspace

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.plugins.AssistantPlugins
import app.stillwater.ai.sandbox.SandboxCall
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistantWorkspaceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    @get:Rule val temp = TemporaryFolder()
    private val noHttp: suspend (SandboxHttpRequest) -> SandboxHttpResult = { error("No network request expected") }

    /** Runs [block] as a tool call in a chat whose sandbox has [folder] and every setting on. */
    private suspend fun <T> inSandbox(folder: File, block: suspend () -> T): T =
        withContext(SandboxCall({ folder }, { SandboxSettings.ALL_ON }) { _, _ -> error("No prompt expected") }) { block() }

    @Test fun `workspace accepts flat text names and enforces its size limits`() {
        assertTrue(validWorkspace(mapOf("report.py" to "print(1)")))
        assertFalse(validWorkspace(mapOf("../report.py" to "print(1)")))
        assertFalse(validWorkspace(mapOf("nested/report.py" to "print(1)")))
        assertFalse(validWorkspace(mapOf("large.txt" to "😀".repeat(5_000))))
        assertFalse(validWorkspace((1..17).associate { "$it.txt" to "" }))
    }

    @Test fun `saved scripts receive workspace files and preserve only validated output`() = runBlocking<Unit> {
        var captured: PythonInput? = null
        var result = PythonResult(output = "42", files = mapOf("output.txt" to "42"))
        val folder = temp.newFolder("default")
        val workspace = AiWorkspace({ input, _ -> captured = input; result }, noHttp)
        val actions = workspace.actions.associateBy { it.id }
        inSandbox(folder) {
        assertEquals("Saved demo.py.", actions.getValue("write_sandbox_file").run("""{"name":"demo.py","text":"print(42)"}"""))
        assertEquals("42", actions.getValue("run_python").run("""{"name":"demo.py"}"""))
        assertEquals(PythonInput("print(42)", mapOf("demo.py" to "print(42)")), captured)
        result = PythonResult(files = mapOf("../outside.txt" to "bad"))
        assertTrue(actions.getValue("run_python").run("""{"code":"print(1)"}""").contains("could not save"))
        assertEquals("42", actions.getValue("read_sandbox_file").run("""{"name":"output.txt"}"""))
        assertFalse(File(folder.parentFile, "outside.txt").exists())
        }
    }

    @Test fun `the workspace is the sandbox folder on disk`() = runBlocking<Unit> {
        val folder = temp.newFolder("sandbox")
        File(folder, "existing.txt").writeText("from disk")
        File(folder, ".hidden").writeText("ignored")
        File(folder, "nested").mkdirs()
        File(folder, "nested/inner.txt").writeText("ignored")
        var result = PythonResult()
        var captured: PythonInput? = null
        val workspace = AiWorkspace({ input, _ -> captured = input; result }, noHttp)
        val actions = workspace.actions.associateBy { it.id }
        inSandbox(folder) {
        assertEquals("existing.txt", actions.getValue("list_sandbox_files").run("{}"))
        assertEquals("from disk", actions.getValue("read_sandbox_file").run("""{"name":"existing.txt"}"""))
        assertEquals("Saved notes.md.", actions.getValue("write_sandbox_file").run("""{"name":"notes.md","text":"# Notes"}"""))
        assertEquals("# Notes", File(folder, "notes.md").readText())

        // Python's returned files replace the ones it was given: kept, changed, added and removed.
        result = PythonResult(output = "done", files = mapOf("notes.md" to "# Changed", "new.csv" to "a,b"))
        assertEquals("done", actions.getValue("run_python").run("""{"code":"pass"}"""))
        assertEquals(mapOf("existing.txt" to "from disk", "notes.md" to "# Notes"), captured!!.files)
        assertEquals("# Changed", File(folder, "notes.md").readText())
        assertEquals("a,b", File(folder, "new.csv").readText())
        assertFalse(File(folder, "existing.txt").exists())
        assertTrue("files the workspace doesn't manage are left alone", File(folder, ".hidden").exists())
        assertTrue(File(folder, "nested/inner.txt").exists())
        assertEquals(setOf(".hidden", "nested", "new.csv", "notes.md"), folder.list()!!.toSet())
        }
    }

    @Test fun `the 16 file limit still applies to the sandbox folder`() = runBlocking<Unit> {
        val folder = temp.newFolder("full")
        for (i in 1..16) File(folder, "f$i.txt").writeText("$i")
        val workspace = AiWorkspace({ _, _ -> PythonResult() }, noHttp)
        val write = workspace.actions.single { it.id == "write_sandbox_file" }
        inSandbox(folder) {
        assertTrue(write.run("""{"name":"extra.txt","text":"x"}""").contains("could not save"))
        assertFalse(File(folder, "extra.txt").exists())
        assertEquals("Saved f1.txt.", write.run("""{"name":"f1.txt","text":"changed"}"""))
        assertEquals("changed", File(folder, "f1.txt").readText())
        }
    }

    @Test fun `each sandbox's workspace is its own folder and Python sees only that one`() = runBlocking<Unit> {
        val work = temp.newFolder("work")
        val play = temp.newFolder("play")
        File(work, "plan.txt").writeText("work plan")
        File(play, "game.txt").writeText("high score")
        val inputs = mutableListOf<PythonInput>()
        val workspace = AiWorkspace({ input, _ -> inputs += input; PythonResult(output = "ok", files = input.files + ("out.txt" to "done")) }, noHttp)
        val actions = workspace.actions.associateBy { it.id }

        inSandbox(work) {
            assertEquals("plan.txt", actions.getValue("list_sandbox_files").run("{}"))
            assertEquals("File not found.", actions.getValue("read_sandbox_file").run("""{"name":"game.txt"}"""))
            assertEquals("ok", actions.getValue("run_python").run("""{"code":"pass"}"""))
        }
        inSandbox(play) {
            assertEquals("game.txt", actions.getValue("list_sandbox_files").run("{}"))
            assertEquals("ok", actions.getValue("run_python").run("""{"code":"pass"}"""))
        }
        assertEquals(mapOf("plan.txt" to "work plan"), inputs[0].files)
        assertEquals(mapOf("game.txt" to "high score"), inputs[1].files)
        assertEquals(setOf("plan.txt", "out.txt"), work.list()!!.toSet())
        assertEquals(setOf("game.txt", "out.txt"), play.list()!!.toSet())

        // The folder is read for every call: a chat that switches sandbox between calls moves with it.
        var current = work
        val switching = SandboxCall({ current }, { SandboxSettings.ALL_ON }) { _, _ -> error("No prompt") }
        withContext(switching) {
            assertEquals("out.txt\nplan.txt", actions.getValue("list_sandbox_files").run("{}"))
            current = play
            assertEquals("game.txt\nout.txt", actions.getValue("list_sandbox_files").run("{}"))
        }
    }

    @Test fun `workspace tools refuse to run without a chat sandbox`() = runBlocking<Unit> {
        val workspace = AiWorkspace({ _, _ -> error("Python must not run") }, noHttp)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { workspace.actions.first { it.id == "list_sandbox_files" }.run("{}") }
        }
        withContext(SandboxCall({ null }, { SandboxSettings.ALL_ON }) { _, _ -> false }) {
            assertEquals("This chat has no sandbox.", workspace.actions.first { it.id == "run_python" }.run("""{"code":"pass"}"""))
        }
    }

    @Test fun `Python's network follows the sandbox's Network setting`() = runBlocking<Unit> {
        val folder = temp.newFolder("net")
        val sent = mutableListOf<SandboxHttpRequest>()
        val http: suspend (SandboxHttpRequest) -> SandboxHttpResult = { sent += it; SandboxHttpResult(200, body = "pong") }
        var offered: Boolean? = null
        var reply: SandboxHttpResult? = null
        val request = SandboxHttpRequest("https://example.test/ping", "post")
        val workspace = AiWorkspace({ input, network ->
            offered = network.offered
            reply = network.request(request)
            PythonResult(output = "ran", files = input.files)
        }, http)
        val run = workspace.actions.single { it.id == "run_python" }
        var network = SandboxSwitch.OFF
        val asked = mutableListOf<Pair<String, String>>()
        var answer = false
        val call = SandboxCall({ folder }, { SandboxSettings.ALL_ON.copy(network = network) }) { reason, req ->
            asked += reason to req
            answer
        }

        withContext(call) {
            // Off: stillwater_http isn't offered and a request is refused without asking or sending.
            assertEquals("ran", run.run("""{"code":"pass"}"""))
            assertEquals(false, offered)
            assertEquals("Sandbox network access is off.", reply!!.error)

            // Ask each time: the owner is asked for every request; Deny refuses it, Allow sends it.
            network = SandboxSwitch.ASK
            run.run("""{"code":"pass"}""")
            assertEquals(true, offered)
            assertEquals(SandboxCall.NETWORK_DENIED, reply!!.error)
            answer = true
            run.run("""{"code":"pass"}""")
            assertEquals("pong", reply!!.body)
            assertEquals(2, asked.size)
            assertEquals("this sandbox asks before using the network", asked[0].first)
            assertEquals("""{"method":"POST","url":"https://example.test/ping"}""", asked[0].second)

            // On: sent without asking.
            network = SandboxSwitch.ON
            run.run("""{"code":"pass"}""")
            assertEquals("pong", reply!!.body)
            assertEquals(2, asked.size)
        }
        assertEquals(2, sent.size)
    }

    @Test fun `a sandbox turned to Off mid-run refuses the next request, even after the owner allowed it`() = runBlocking<Unit> {
        val folder = temp.newFolder("revoked")
        var network = SandboxSwitch.ON
        var sent = 0
        val replies = mutableListOf<SandboxHttpResult>()
        val workspace = AiWorkspace({ input, net ->
            replies += net.request(SandboxHttpRequest("https://example.test/"))
            network = SandboxSwitch.OFF
            replies += net.request(SandboxHttpRequest("https://example.test/"))
            PythonResult(files = input.files)
        }) { sent++; SandboxHttpResult(200) }
        withContext(SandboxCall({ folder }, { SandboxSettings.ALL_ON.copy(network = network) }) { _, _ -> true }) {
            workspace.actions.single { it.id == "run_python" }.run("""{"code":"pass"}""")
        }
        assertEquals(1, sent)
        assertEquals(200, replies[0].status)
        assertTrue(replies[1].error!!.startsWith(SandboxPolicy.REFUSAL_PREFIX))

        // Ask each time, and the sandbox turned Off while the card was open: refused.
        network = SandboxSwitch.ASK
        replies.clear()
        val asking = AiWorkspace({ input, net -> replies += net.request(SandboxHttpRequest("https://example.test/")); PythonResult(files = input.files) }) {
            sent++; SandboxHttpResult(200)
        }
        withContext(SandboxCall({ folder }, { SandboxSettings.ALL_ON.copy(network = network) }) { _, _ -> network = SandboxSwitch.OFF; true }) {
            asking.actions.single { it.id == "run_python" }.run("""{"code":"pass"}""")
        }
        assertEquals(1, sent)
        assertTrue(replies.single().error!!.startsWith(SandboxPolicy.REFUSAL_PREFIX))
    }

    @Test fun `plugins register disabled and are listed while enabled, whatever the sandbox`() = runBlocking {
        val store = AssistantPlugins(context)
        val proposal = """{"name":"Report","description":"Produce a report","python":"print(42)","steps":[{"action":"search_library","arguments":{"query":"demo"}}]}"""
        assertTrue(store.proposalAction.run(proposal).startsWith("Created Report"))
        val saved = store.plugins.value.single()
        assertEquals(listOf("search_library", "run_python"), saved.permissions)
        assertTrue(store.enabledActions().isEmpty())
        assertTrue(store.enable(saved.id, true))
        assertEquals(saved.id, AssistantPlugins(context).enabledActions().single().id)
        assertTrue(store.delete(saved.id))
        assertTrue(store.enabledActions().isEmpty())
    }

    @Test fun `plugins cannot register recursive or unknown actions`() {
        val store = AssistantPlugins(context)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                store.proposalAction.run("""{"name":"Unknown","description":"Invalid","steps":[{"action":"create_plugin","arguments":{}}]}""")
            }
        }
        assertTrue(store.plugins.value.isEmpty())
    }

    @Test fun `new plugins cannot use web_search and the schema no longer offers it`() {
        val store = AssistantPlugins(context)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                store.proposalAction.run("""{"name":"Search","description":"Old","steps":[{"action":"web_search","arguments":{"query":"x"}}]}""")
            }
        }
        assertFalse("web_search" in store.proposalAction.parametersJsonSchema)
    }
}
