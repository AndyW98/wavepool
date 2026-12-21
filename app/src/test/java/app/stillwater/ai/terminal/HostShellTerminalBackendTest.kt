package app.stillwater.ai.terminal

import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.opencode.OpenCodeApi
import app.stillwater.ai.harness.opencode.OpenCodeHost
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * #153: the terminal on an OpenCode host, against a fake OpenCode that speaks the PTY protocol checked against a real
 * OpenCode 1.19.6: `POST /api/pty`, a WebSocket on `/api/pty/{id}/connect` (text frames both ways, a binary `0x00` +
 * `{"cursor":N}` frame after replay), `PUT` to resize, `GET` for the exit code and `DELETE` to end it.
 */
class HostShellTerminalBackendTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private val received = CopyOnWriteArrayList<String>()
    @Volatile private var exited = false
    @Volatile private var removed = false
    @Volatile private var ptySupported = true
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val root = "/root/wavepool"
    private val dir = "$root/work"

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (request.headers["Authorization"] != Credentials.basic("opencode", "secret")) {
                    return MockResponse.Builder().code(401).build()
                }
                val path = request.url.encodedPath
                return when {
                    path == "/api/agent" -> json("""{"data":[{"name":"wavepool"}]}""")
                    path == "/api/pty" && request.method == "POST" && !ptySupported -> MockResponse.Builder().code(404).build()
                    path == "/api/pty" && request.method == "POST" -> {
                        val body = request.body?.utf8().orEmpty()
                        if ("mkdir" in body) json("""{"data":${pty("pty_mk")}}""") else json("""{"data":${pty("pty_1")}}""")
                    }
                    path == "/api/pty/pty_1/connect" -> MockResponse.Builder().webSocketUpgrade(shell()).build()
                    path == "/api/pty/pty_1" && request.method == "PUT" -> json("""{"data":${pty("pty_1")}}""")
                    path == "/api/pty/pty_1" && request.method == "GET" ->
                        if (removed) MockResponse.Builder().code(404).build() else json("""{"data":${pty("pty_1", exited)}}""")
                    path.startsWith("/api/pty/") && request.method == "DELETE" -> {
                        if (path == "/api/pty/pty_1") removed = true
                        MockResponse.Builder().code(204).build()
                    }
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
    }

    @After fun stop() {
        sockets.forEach { runCatching { it.close(1001, null) } }
        scope.cancel()
        server.close()
    }

    private fun pty(id: String, exited: Boolean = false) =
        """{"id":"$id","title":"t","command":"/bin/bash","args":["-l"],"cwd":"$dir","status":"${if (exited) "exited" else "running"}","pid":7${if (exited) ",\"exitCode\":3" else ""}}"""

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    /** A fake bash: a coloured prompt, echoes input, answers `pwd` and exits on `exit`. */
    private fun shell() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            sockets += webSocket
            webSocket.send("\u001b[?2004h\u001b]0;root@phone: $dir\u0007\u001b[01;32mroot@phone\u001b[00m:$dir# ")
            webSocket.send(byteArrayOf(0).toByteString().let { okio.ByteString.of(*(it.toByteArray() + """{"cursor":42}""".toByteArray())) })
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            received += text
            when (text) {
                "pwd\n" -> webSocket.send("pwd\r\n\u001b[?2004l\r$dir\r\n\u001b[?2004hroot@phone:$dir# ")
                "exit\n" -> {
                    exited = true
                    webSocket.send("exit\r\nlogout\r\n")
                    webSocket.close(1000, null)
                }
                else -> webSocket.send(text.replace("\n", "\r\n"))
            }
        }
    }

    private fun backend(password: String = "secret") = HostShellTerminalBackend(
        hostOf = { id ->
            if (id != "host-t") null
            else OpenCodeHost("host-t", HostKind.TERMUX, "Termux", OpenCodeApi(server.url("/").toString(), OkHttpClient()) { password }, root)
        },
        scope = scope,
        connectTimeoutMillis = 5_000,
        reconnect = PtyReconnect(attempts = 2, delayMillis = 50),
    )

    private val target = TerminalTarget(hostId = "host-t", hostName = "Termux", sandboxId = "work", hostKind = HostKind.TERMUX)

    private fun TerminalHandle.awaitText(text: String) = runBlocking {
        withTimeout(5_000) { output.first { out -> out.lines.any { text in it } } }
    }

    @Test fun `opens a shell in the sandbox's folder on the host and runs pwd`() = runBlocking {
        val opened = backend().open(target, TerminalLimits()) as TerminalOpen.Opened
        val handle = opened.handle
        assertTrue(handle.interactive)
        assertEquals("/bin/bash -l", handle.shell)
        assertTrue(handle.state.value is TerminalState.Running)
        val create = requests.first { it.url.encodedPath == "/api/pty" && "mkdir" !in it.body?.utf8().orEmpty() }
        assertEquals(dir, create.url.queryParameter("location[directory]"))
        assertTrue(create.body!!.utf8(), "\"cwd\":\"$dir\"" in create.body!!.utf8())
        // The folder is made first (a one-off mkdir, removed again).
        assertTrue(requests.any { it.url.encodedPath == "/api/pty/pty_mk" && it.method == "DELETE" })

        handle.awaitText("root@phone:$dir#")
        // Colours, titles and bracketed-paste switches are gone.
        assertTrue(handle.output.value.lines.none { '\u001b' in it || '\u0007' in it })

        handle.write("pwd\n")
        withTimeout(5_000) { handle.output.first { dir in it.lines } }
        val lines = handle.output.value.lines
        assertTrue(lines.toString(), lines.contains("root@phone:$dir# pwd")) // the shell's own echo, on the prompt line
        assertTrue(lines.toString(), lines.contains(dir))

        val size = handle.resize(100, 30)
        assertTrue(size.applied)
        withTimeout(5_000) { while (requests.none { it.method == "PUT" }) kotlinx.coroutines.delay(20) }
        assertTrue(requests.first { it.method == "PUT" }.body!!.utf8().contains("\"rows\":30,\"cols\":100"))

        handle.interrupt()
        withTimeout(5_000) { while ("\u0003" !in received) kotlinx.coroutines.delay(20) }

        handle.close()
        assertEquals(TerminalState.Closed, handle.state.value)
        withTimeout(5_000) { while (!removed) kotlinx.coroutines.delay(20) }
    }

    @Test fun `the shell exiting ends the session with its exit code`() = runBlocking {
        val handle = (backend().open(target, TerminalLimits()) as TerminalOpen.Opened).handle
        handle.write("exit\n")
        val ended = withTimeout(5_000) { handle.state.first { it is TerminalState.Exited } }
        assertEquals(TerminalState.Exited(3), ended)
        assertEquals(3, handle.exitCode)
    }

    @Test fun `a dropped connection reconnects from the last position`() = runBlocking {
        val handle = (backend().open(target, TerminalLimits()) as TerminalOpen.Opened).handle
        handle.awaitText("root@phone")
        sockets.single().close(1001, "going away") // the connection dropped; the shell still runs
        withTimeout(5_000) { while (sockets.size < 2) kotlinx.coroutines.delay(20) }
        withTimeout(5_000) { handle.state.first { it is TerminalState.Running } }
        val again = requests.last { it.url.encodedPath == "/api/pty/pty_1/connect" }
        assertEquals("42", again.url.queryParameter("cursor"))
        handle.close()
    }

    @Test fun `a wrong password, a removed host or no PTY support is refused`() = runBlocking {
        val wrong = backend("nope").open(target, TerminalLimits())
        assertTrue("$wrong", wrong is TerminalOpen.Refused)

        val removedHost = backend().open(target.copy(hostId = "host-gone"), TerminalLimits())
        assertEquals(TerminalOpen.Unsupported(TerminalAccess.REMOVED_HOST), removedHost)

        ptySupported = false
        val old = backend().open(target, TerminalLimits()) as TerminalOpen.Refused
        assertTrue(old.reason, "doesn’t offer terminals" in old.reason)
    }

    @Test fun `the replay cursor is read from OpenCode's binary frame`() {
        assertEquals(42L, app.stillwater.ai.harness.opencode.OpenCodePty.cursorOf(byteArrayOf(0) + """{"cursor":42}""".toByteArray()))
        assertNull(app.stillwater.ai.harness.opencode.OpenCodePty.cursorOf("""{"cursor":42}""".toByteArray()))
        assertNull(app.stillwater.ai.harness.opencode.OpenCodePty.cursorOf(ByteArray(0)))
    }
}
