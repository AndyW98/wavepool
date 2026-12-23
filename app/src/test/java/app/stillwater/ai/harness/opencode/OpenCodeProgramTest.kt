package app.stillwater.ai.harness.opencode

import app.stillwater.ai.diff.ChangesOutcome
import app.stillwater.ai.diff.Diffs
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.worktree.FakeWorktreeDao
import app.stillwater.ai.worktree.GitPlaceLookup
import app.stillwater.ai.worktree.RepositoryLookup
import app.stillwater.ai.worktree.WorktreeState
import app.stillwater.ai.worktree.Worktrees
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #164: programs and Git on an OpenCode host, against a fake OpenCode that really runs what it is asked to (with this
 * machine's `env`, `sh` and `git`), so the gate script and the separate arguments are the real ones.
 * [OpenCodeGitLiveTest] does the same against a real OpenCode.
 */
class OpenCodeProgramTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val processes = ConcurrentHashMap<String, Process>()
    private val bodies = CopyOnWriteArrayList<String>()
    private val deleted = CopyOnWriteArrayList<String>()
    private lateinit var root: File
    private lateinit var folder: File

    /** The close code the socket gets instead of the program's output; null to run normally. */
    @Volatile private var closeWith: Int? = null
    @Volatile private var agentRules = """[{"action":"*","resource":"*","effect":"allow"}]"""

    @Before fun start() {
        root = temp.newFolder("workspace")
        folder = File(root, "work").apply { mkdirs() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                val id = path.removePrefix("/api/pty/").substringBefore('/')
                return when {
                    path == "/api/pty" && request.method == "POST" -> create(request.body!!.utf8())
                    path == "/api/agent" -> json("""{"data":[{"id":"build","permissions":$agentRules}]}""")
                    path.endsWith("/connect") -> MockResponse.Builder().webSocketUpgrade(attach(processes.getValue(id))).build()
                    request.method == "DELETE" -> { deleted += id; processes[id]?.destroyForcibly(); MockResponse.Builder().code(204).build() }
                    request.method == "GET" && processes.containsKey(id) -> json("""{"data":${info(id)}}""")
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
    }

    @After fun stop() {
        processes.values.forEach { it.destroyForcibly() }
        server.close()
    }

    private fun create(body: String): MockResponse {
        bodies += body
        val o = Json.parseToJsonElement(body).jsonObject
        val command = listOf(o.getValue("command").jsonPrimitive.content) + o["args"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
        val process = ProcessBuilder(command).directory(File(o.getValue("cwd").jsonPrimitive.content)).redirectErrorStream(true).apply {
            environment()["GIT_CONFIG_GLOBAL"] = "/dev/null"
            environment()["GIT_CONFIG_NOSYSTEM"] = "1"
            o["env"]?.jsonObject?.forEach { (k, v) -> environment()[k] = v.jsonPrimitive.content }
        }.start()
        val id = "pty_${processes.size + 1}"
        processes[id] = process
        return json("""{"data":${info(id)}}""")
    }

    private fun info(id: String): String {
        val process = processes.getValue(id)
        val state = if (process.isAlive) """"status":"running"""" else """"status":"exited","exitCode":${process.exitValue()}"""
        return """{"id":"$id","title":"t","command":"env","args":[],"cwd":"/","pid":1,$state}"""
    }

    private fun attach(process: Process) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            closeWith?.let { webSocket.close(it, "session exited"); return }
            thread {
                val reader = process.inputStream.reader()
                val buffer = CharArray(4096)
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    webSocket.send(String(buffer, 0, n))
                }
                process.waitFor()
                webSocket.close(1000, null)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            process.outputStream.apply { write(text.toByteArray()); flush() }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private val api by lazy { OpenCodeApi(server.url("/").toString(), OkHttpClient()) { "pw" } }
    private val host by lazy { OpenCodeHost("h1", HostKind.TERMUX, "Termux", api, root.path) }
    private val git by lazy { OpenCodeGitRunner(host) }

    private fun repository() = runBlocking {
        File(root, "opencode.json").writeText("{}")
        File(folder, "notes.md").writeText("one\n")
        assertNull(git.setUp(folder))
    }

    @Test fun `a program's output and exit code come back and its terminal is removed`() = runBlocking<Unit> {
        val hostile = "a b; \$(touch pwned) `id` 'q' \"d\" *"
        assertEquals(ProgramResult(0, hostile + "\n"), api.runProgram(root.path, "printf", listOf("%s\\n", hostile)))
        assertFalse(File(root, "pwned").exists())
        assertEquals(1, api.runProgram(root.path, "test", listOf("-f", "nothing")).exitCode)
        assertEquals(listOf("pty_1", "pty_2"), deleted.toList())
        assertEquals("the script holds nothing of the request", OpenCodeApi.GATE,
            Json.parseToJsonElement(bodies.first()).jsonObject.getValue("args").jsonArray[2].jsonPrimitive.content)
    }

    @Test fun `long output is cut at the limit`() = runBlocking {
        assertEquals("0".repeat(100), api.runProgram(root.path, "printf", listOf("%0500d", "0"), maxChars = 100).output)
    }

    @Test fun `a missing program, a lost connection and one that hangs are errors, never an empty answer`() = runBlocking<Unit> {
        assertTrue(runCatching { api.runProgram(root.path, "no-such-program", emptyList()) }.exceptionOrNull() is ProgramNotStartedException)
        val slow = runCatching { api.runProgram(root.path, "sleep", listOf("20"), timeoutMillis = 500) }.exceptionOrNull()
        assertTrue(slow?.message.orEmpty(), slow?.message.orEmpty().contains("took too long"))
        closeWith = 4404
        val lost = runCatching { api.runProgram(root.path, "printf", listOf("x")) }.exceptionOrNull()
        assertTrue(lost is OpenCodeException)
        assertEquals("terminals are removed after failures too", 3, deleted.size)
        assertTrue(git.run(folder, listOf("status")).unavailable)
        assertNull("unknown, not absent", git.exists(folder))
    }

    @Test fun `output after the gate keeps its line ends, or gets them back when the terminal changed them`() {
        assertEquals("a\r\nb\n", OpenCodeApi.afterGate("wavepool-readywavepool-start\na\r\nb\n"))
        assertEquals("a\nb\n", OpenCodeApi.afterGate("wavepool-ready\r\nwavepool-start\r\na\r\nb\r\n"))
        assertNull(OpenCodeApi.afterGate("wavepool-ready"))
    }

    @Test fun `git arguments with control characters never reach the host`() = runBlocking {
        assertTrue(git.run(folder, listOf("status", "a\nb")).unavailable)
        assertTrue(bodies.isEmpty())
    }

    @Test fun `set up makes a repository with the workspace's rules committed`() = runBlocking<Unit> {
        assertEquals(RepositoryLookup.None, git.repositoryAt(folder))
        assertTrue(git.setUp(folder).orEmpty().contains("Put opencode.json"))
        assertFalse("nothing was made without the rules", File(folder, ".git").exists())
        repository()
        assertEquals(RepositoryLookup.Here(folder), git.repositoryAt(folder))
        assertEquals("notes.md\nopencode.json\n", git.run(folder, listOf("ls-files")).stdout)
        assertEquals("This folder is already a Git repository.", git.setUp(folder))
        val inner = File(folder, "inner").apply { mkdirs() }
        assertEquals(RepositoryLookup.InParent, git.repositoryAt(inner))
        assertEquals(RepositoryLookup.NoFolder, git.repositoryAt(File(root, "missing")))
    }

    @Test fun `changes on the host name it, and a removed host is not replaced by the phone`() = runBlocking {
        repository()
        File(folder, "notes.md").writeText("two\n")
        val hosts = HostGit { id -> host.takeIf { id == "h1" } }
        var id = "h1"
        val diffs = Diffs(sandboxFolder = { error("the phone's folder must not be used") }, hostPlace = { _, sandbox -> hosts.place(id, sandbox!!) })
        val loaded = diffs.loadChanges(null, "work") as ChangesOutcome.Loaded
        assertEquals(listOf("notes.md"), loaded.status.files.map { it.path })
        assertEquals("Termux", loaded.scope.host?.name)
        id = "gone"
        assertEquals(ChangesOutcome.Unavailable(Worktrees.HOST_GONE), diffs.loadChanges(null, "work"))
    }

    @Test fun `a new task without permission rules is undone, branch included`() = runBlocking {
        repository()
        val dao = FakeWorktreeDao()
        val hosts = HostGit { host }
        val worktrees = Worktrees(dao, hostPlace = { id, sandbox -> hosts.place(id, sandbox) })
        val place = (hosts.place("h1", "work") as GitPlaceLookup.Ready).place
        val outcome = worktrees.createForChat("chat", "work", place)
        assertEquals(OpenCodeGitRunner.NO_RULES, outcome.message)
        assertNull(dao.get("chat"))
        assertFalse(File(folder, ".worktrees/chat").exists())
        assertEquals("", git.run(folder, listOf("branch", "--list", "wavepool/*")).stdout)
    }

    @Test fun `an unreachable host never marks a task removed`() = runBlocking {
        repository()
        val dao = FakeWorktreeDao()
        dao.upsert(app.stillwater.ai.worktree.WorktreeEntity("chat", "work", "wavepool/chat", "main", ".worktrees/chat", 1, 1, hostId = "h1"))
        var present = true
        val worktrees = Worktrees(dao, hostPlace = { id, sandbox -> HostGit { host.takeIf { present } }.place(id, sandbox) })
        closeWith = 4404
        assertFalse(worktrees.remove("chat").ok)
        assertFalse(worktrees.merge("chat").ok)
        assertEquals(WorktreeState.ACTIVE, dao.get("chat")?.state)
        assertNull("no reply runs in the shared folder instead", worktrees.folderOnHost("chat", "h1", folder.path))
        assertNull("the phone doesn't use a host's worktree", worktrees.activeFolder("chat", folder))
        assertEquals("another chat uses the sandbox's folder", folder.path, worktrees.folderOnHost("other", "h1", folder.path))
        present = false
        val gone = worktrees.remove("chat")
        assertTrue(gone.message.orEmpty(), gone.message.orEmpty().contains("still on the host"))
        assertEquals(WorktreeState.REMOVED, dao.get("chat")?.state)
    }
}
