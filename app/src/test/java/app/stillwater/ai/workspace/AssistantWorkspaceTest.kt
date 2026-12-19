package app.stillwater.ai.workspace

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.plugins.AssistantPlugins
import app.stillwater.ai.sandbox.SandboxCall
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistantWorkspaceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    @get:Rule val temp = TemporaryFolder()
    private val noHttp: suspend (SandboxHttpRequest) -> SandboxHttpResult = { error("No network request expected") }

    /** Runs [block] as a tool call in a chat whose sandbox has [folder] and every setting on. */
    private suspend fun <T> inSandbox(folder: File, block: suspend () -> T): T =
        withContext(SandboxCall({ folder }, { SandboxSettings.ALL_ON }) { _, _ -> error("No prompt expected") }) { block() }

    private fun AiWorkspace.tool(id: String) = actions.single { it.id == id }

    @Test fun `the file tools work on nested real files in the sandbox folder`() = runBlocking<Unit> {
        val folder = temp.newFolder("sandbox")
        File(folder, "existing.txt").writeText("from disk")
        val workspace = AiWorkspace({ _, _ -> error("Python must not run") }, noHttp)
        inSandbox(folder) {
            assertEquals("Saved notes/2026/plan.md.", workspace.tool("write_sandbox_file").run("""{"path":"notes/2026/plan.md","text":"# Plan"}"""))
            assertEquals("# Plan", File(folder, "notes/2026/plan.md").readText())
            assertEquals("# Plan", workspace.tool("read_sandbox_file").run("""{"path":"notes/2026/plan.md"}"""))
            assertEquals("Pl\n\n[Bytes 2–4 of 6. Read on with offset 4.]",
                workspace.tool("read_sandbox_file").run("""{"path":"notes/2026/plan.md","offset":2,"length":2}"""))
            assertEquals("Created archive/.", workspace.tool("make_sandbox_folder").run("""{"path":"archive"}"""))
            assertEquals("Moved existing.txt to archive/old.txt.",
                workspace.tool("move_sandbox_file").run("""{"from":"existing.txt","to":"archive/old.txt"}"""))
            assertEquals(
                "archive/\narchive/old.txt (9 B)\nnotes/\nnotes/2026/\nnotes/2026/plan.md (6 B)\n15 B of 256.0 MiB used.",
                workspace.tool("list_sandbox_files").run("{}"),
            )
            assertEquals("notes/2026/plan.md (6 B)\n15 B of 256.0 MiB used.",
                workspace.tool("list_sandbox_files").run("""{"path":"notes/2026"}"""))
            assertTrue(workspace.tool("delete_sandbox_file").run("""{"path":"notes"}""").contains("isn't empty"))
            assertEquals("Deleted notes/.", workspace.tool("delete_sandbox_file").run("""{"path":"notes","recursive":true}"""))
            assertEquals("Deleted archive/old.txt.", workspace.tool("delete_sandbox_file").run("""{"path":"archive/old.txt"}"""))
            assertEquals(setOf("archive"), folder.list()!!.toSet())
        }
    }

    @Test fun `every file tool refuses paths that leave the sandbox`() = runBlocking<Unit> {
        val parent = temp.newFolder("parent")
        val folder = File(parent, "sandbox").apply { mkdirs() }
        File(parent, "secret.txt").writeText("secret")
        val workspace = AiWorkspace({ _, _ -> error("Python must not run") }, noHttp)
        val attempts = listOf(
            "list_sandbox_files" to """{"path":".."}""",
            "read_sandbox_file" to """{"path":"../secret.txt"}""",
            "read_sandbox_file" to """{"path":"/etc/hosts"}""",
            "write_sandbox_file" to """{"path":"a/../../secret.txt","text":"x"}""",
            "write_sandbox_file" to """{"path":".hidden","text":"x"}""",
            "delete_sandbox_file" to """{"path":"../secret.txt"}""",
            "make_sandbox_folder" to """{"path":"../made"}""",
            "move_sandbox_file" to """{"from":"../secret.txt","to":"stolen.txt"}""",
            "run_python" to """{"path":"../secret.txt"}""",
        )
        inSandbox(folder) {
            for ((tool, args) in attempts) {
                val answer = workspace.tool(tool).run(args)
                assertTrue("$tool $args: $answer", answer.startsWith("Paths can't") || answer.startsWith("Use a path relative") ||
                    answer.startsWith("Names starting with"))
            }
        }
        assertEquals("secret", File(parent, "secret.txt").readText())
        assertEquals(setOf("sandbox", "secret.txt"), parent.list()!!.toSet())
        assertTrue(folder.list()!!.isEmpty())
    }

    @Test fun `an environment folder request is refused if its sandbox changes while waiting for the lock`() = runBlocking<Unit> {
        val approved = temp.newFolder("approved")
        val other = temp.newFolder("other")
        val locks = SandboxLocks()
        val workspace = AiWorkspace({ _, _ -> error("Python must not run") }, noHttp, locks)
        val initialLookup = CompletableDeferred<Unit>()
        var current: File? = approved
        val request = locks.withLock(approved) {
            val pending = async {
                withContext(SandboxCall(
                    folder = { current.also { initialLookup.complete(Unit) } },
                    settings = { SandboxSettings.ALL_OFF },
                ) { _, _ -> error("No network permission expected") }) {
                    workspace.tool("request_sandbox_folder").run("""{"path":"output","reason":"Organize files"}""")
                }
            }
            withTimeout(5_000) { initialLookup.await() }
            current = other
            pending
        }
        assertTrue(request.await().startsWith(SandboxPolicy.REFUSAL_PREFIX))
        assertFalse(approved.resolve("output").exists())
        assertFalse(other.resolve("output").exists())
    }

    @Test fun `an environment folder request through a symlink reports a policy refusal`() = runBlocking<Unit> {
        val approved = temp.newFolder("approved")
        val other = temp.newFolder("other")
        Files.createSymbolicLink(approved.resolve("link").toPath(), other.toPath())
        val workspace = AiWorkspace({ _, _ -> error("Python must not run") }, noHttp)
        inSandbox(approved) {
            val result = workspace.tool("request_sandbox_folder").run("""{"path":"link/output","reason":"Organize files"}""")
            assertTrue(result.startsWith(SandboxPolicy.REFUSAL_PREFIX))
        }
        assertFalse(other.resolve("output").exists())
    }

    @Test fun `old flat files and plugin steps with name keep working`() = runBlocking<Unit> {
        val folder = temp.newFolder("legacy")
        File(folder, "report.py").writeText("print(42)")
        var captured: PythonInput? = null
        val workspace = AiWorkspace({ input, _ -> captured = input; PythonResult(output = "42") }, noHttp)
        inSandbox(folder) {
            assertEquals("print(42)", workspace.tool("read_sandbox_file").run("""{"name":"report.py"}"""))
            assertEquals("Saved notes.md.", workspace.tool("write_sandbox_file").run("""{"name":"notes.md","text":"# Notes"}"""))
            assertEquals("42", workspace.tool("run_python").run("""{"name":"report.py"}"""))
            assertEquals("Script not found.", workspace.tool("run_python").run("""{"path":"missing.py"}"""))
        }
        assertEquals("print(42)", captured!!.code)
        assertEquals(setOf("notes.md", "report.py"), captured!!.files.keys)
    }

    @Test fun `Python gets the folder's files as bytes and its changes are saved back`() = runBlocking<Unit> {
        val folder = temp.newFolder("python")
        File(folder, "data").mkdirs()
        File(folder, "data/in.bin").writeBytes(byteArrayOf(0, 1, 2, 3))
        File(folder, "old.txt").writeText("old")
        File(folder, "empty").mkdirs()
        File(folder, "huge.bin").writeBytes(ByteArray(SandboxLimits.PYTHON_MAX_FILE_BYTES + 1))
        File(folder, ".internal").writeText("never sent")
        var captured: PythonInput? = null
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0)
        var result = PythonResult(
            output = "made a chart",
            changed = mapOf("out/chart.png" to png, "data/in.bin" to byteArrayOf(9)),
            deleted = listOf("old.txt", "huge.bin"),
            folders = listOf("data", "out"),
        )
        val workspace = AiWorkspace({ input, _ -> captured = input; result }, noHttp)
        inSandbox(folder) {
            val answer = workspace.tool("run_python").run("""{"code":"pass"}""")
            assertEquals("made a chart\n\nNot copied into Python (over the run's size limits): huge.bin.", answer)
        }
        val input = captured!!
        assertEquals(setOf("data/in.bin", "old.txt"), input.files.keys)
        assertTrue(byteArrayOf(0, 1, 2, 3).contentEquals(input.files.getValue("data/in.bin")))
        assertEquals(listOf("data", "empty"), input.folders)
        assertTrue(png.contentEquals(File(folder, "out/chart.png").readBytes()))
        assertTrue(byteArrayOf(9).contentEquals(File(folder, "data/in.bin").readBytes()))
        assertFalse(File(folder, "old.txt").exists())
        assertTrue("a file Python never got isn't deleted", File(folder, "huge.bin").exists())
        assertFalse("an empty folder Python removed is removed", File(folder, "empty").exists())
        assertTrue(File(folder, ".internal").exists())

        // A result with a path that isn't allowed saves nothing, and an error saves nothing.
        result = PythonResult(output = "bad", changed = mapOf("ok.txt" to byteArrayOf(1), "../escape.txt" to byteArrayOf(1)))
        inSandbox(folder) {
            assertEquals("bad\n\nNothing was saved: Python returned a path that isn't allowed in the sandbox.\n\n" +
                "Not copied into Python (over the run's size limits): huge.bin.", workspace.tool("run_python").run("""{"code":"pass"}"""))
        }
        assertFalse(File(folder, "ok.txt").exists())
        assertFalse(File(folder.parentFile, "escape.txt").exists())
        result = PythonResult(output = "partial", changed = mapOf("ok.txt" to byteArrayOf(1)), error = "Traceback: boom")
        inSandbox(folder) { assertEquals("partial\nTraceback: boom", workspace.tool("run_python").run("""{"code":"pass"}""")) }
        assertFalse(File(folder, "ok.txt").exists())
    }

    @Test fun `each sandbox's workspace is its own folder and Python sees only that one`() = runBlocking<Unit> {
        val work = temp.newFolder("work")
        val play = temp.newFolder("play")
        File(work, "plan.txt").writeText("work plan")
        File(play, "game.txt").writeText("high score")
        val inputs = mutableListOf<PythonInput>()
        val workspace = AiWorkspace({ input, _ ->
            inputs += input
            PythonResult(output = "ok", changed = mapOf("out.txt" to "done".encodeToByteArray()))
        }, noHttp)

        inSandbox(work) {
            assertEquals("File not found.", workspace.tool("read_sandbox_file").run("""{"path":"game.txt"}"""))
            assertEquals("ok", workspace.tool("run_python").run("""{"code":"pass"}"""))
        }
        inSandbox(play) { assertEquals("ok", workspace.tool("run_python").run("""{"code":"pass"}""")) }
        assertEquals(setOf("plan.txt"), inputs[0].files.keys)
        assertEquals(setOf("game.txt"), inputs[1].files.keys)
        assertEquals(setOf("plan.txt", "out.txt"), work.list()!!.toSet())
        assertEquals(setOf("game.txt", "out.txt"), play.list()!!.toSet())

        // The folder is read for every call: a chat that switches sandbox between calls moves with it.
        var current = work
        val switching = SandboxCall({ current }, { SandboxSettings.ALL_ON }) { _, _ -> error("No prompt") }
        withContext(switching) {
            assertEquals("work plan", workspace.tool("read_sandbox_file").run("""{"path":"plan.txt"}"""))
            current = play
            assertEquals("File not found.", workspace.tool("read_sandbox_file").run("""{"path":"plan.txt"}"""))
        }
    }

    @Test fun `a running script holds only its own sandbox's lock`() = runBlocking<Unit> {
        val busy = temp.newFolder("busy")
        val free = temp.newFolder("free")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val workspace = AiWorkspace({ _, _ -> started.complete(Unit); release.await(); PythonResult(output = "done") }, noHttp)
        val running = async(Dispatchers.Default) { inSandbox(busy) { workspace.tool("run_python").run("""{"code":"pass"}""") } }
        started.await()
        // Another sandbox isn't held up by the run.
        val other = withTimeout(5_000) { inSandbox(free) { workspace.tool("write_sandbox_file").run("""{"path":"a.txt","text":"a"}""") } }
        assertEquals("Saved a.txt.", other)
        // The same sandbox waits for the run to finish, so it never sees half-saved results.
        val waiting = async(Dispatchers.Default) { inSandbox(busy) { workspace.tool("write_sandbox_file").run("""{"path":"b.txt","text":"b"}""") } }
        assertNull(withTimeoutOrNull(300) { waiting.await() })
        release.complete(Unit)
        assertEquals("done", running.await())
        assertEquals("Saved b.txt.", waiting.await())
    }

    @Test fun `the tools share the sandbox lock with the file manager, by canonical folder`() = runBlocking<Unit> {
        val folder = temp.newFolder("shared")
        val locks = SandboxLocks()
        val workspace = AiWorkspace({ _, _ -> error("Python must not run") }, noHttp, locks)
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // The owner deleting in the file manager, through another spelling of the same folder.
        val owner = async(Dispatchers.Default) {
            locks.withLock(File(folder, "../shared")) { held.complete(Unit); release.await() }
        }
        held.await()
        assertTrue(locks.isLocked(folder))
        val tool = async(Dispatchers.Default) { inSandbox(folder) { workspace.tool("write_sandbox_file").run("""{"path":"a.txt","text":"a"}""") } }
        assertNull(withTimeoutOrNull(300) { tool.await() })
        assertFalse(File(folder, "a.txt").exists())
        release.complete(Unit)
        owner.await()
        assertEquals("Saved a.txt.", withTimeout(5_000) { tool.await() })
    }

    @Test fun `chunks for the page never split a character`() {
        assertEquals(listOf("ab", "cd", "e"), "abcde".utf16Chunks(2))
        val emoji = "a😀b"
        val chunks = emoji.utf16Chunks(2)
        assertEquals(listOf("a", "😀", "b"), chunks)
        assertEquals(emoji, chunks.joinToString(""))
        assertTrue("".utf16Chunks(4).isEmpty())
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
        val workspace = AiWorkspace({ _, network ->
            offered = network.offered
            reply = network.request(request)
            PythonResult(output = "ran")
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
        val workspace = AiWorkspace({ _, net ->
            replies += net.request(SandboxHttpRequest("https://example.test/"))
            network = SandboxSwitch.OFF
            replies += net.request(SandboxHttpRequest("https://example.test/"))
            PythonResult()
        }, { sent++; SandboxHttpResult(200) })
        withContext(SandboxCall({ folder }, { SandboxSettings.ALL_ON.copy(network = network) }) { _, _ -> true }) {
            workspace.actions.single { it.id == "run_python" }.run("""{"code":"pass"}""")
        }
        assertEquals(1, sent)
        assertEquals(200, replies[0].status)
        assertTrue(replies[1].error!!.startsWith(SandboxPolicy.REFUSAL_PREFIX))

        // Ask each time, and the sandbox turned Off while the card was open: refused.
        network = SandboxSwitch.ASK
        replies.clear()
        val asking = AiWorkspace({ _, net -> replies += net.request(SandboxHttpRequest("https://example.test/")); PythonResult() }, {
            sent++; SandboxHttpResult(200)
        })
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
