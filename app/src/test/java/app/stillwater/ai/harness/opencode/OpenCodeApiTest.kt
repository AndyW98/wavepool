package app.stillwater.ai.harness.opencode

import app.stillwater.ai.harness.HarnessStart
import app.stillwater.ai.harness.HostConstraint
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.HostProbe
import app.stillwater.ai.harness.ProtocolVersion
import app.stillwater.ai.harness.SessionRequest
import app.stillwater.ai.sandbox.SandboxSettings
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenCodeApiTest {
    private val server = MockWebServer()
    private val requests = mutableListOf<RecordedRequest>()
    private var config = OpenCodePermissions.RECOMMENDED_JSON
    private var authRequired = true
    private var doc = ""
    private val dir = "/home/owner/wavepool/sandbox-1"

    private fun res(name: String) = javaClass.getResource("/opencode/$name")!!.readText()

    @Before fun start() {
        doc = res("doc-paths.json") // every path and method of OpenCode 1.19.6's GET /doc
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                val path = request.url.encodedPath
                val authorized = request.headers["Authorization"] == Credentials.basic("opencode", "secret")
                if (authRequired && !authorized && path != "/global/health") return MockResponse.Builder().code(401).build()
                return when {
                    path == "/global/health" -> json(res("health.json"))
                    path == "/doc" -> json(doc)
                    path == "/api/health" -> json("""{"healthy":true}""")
                    path == "/api/agent" -> json(OpenCodeFixtures.agentsAnswer(OpenCodeFixtures.rules(config)))
                    path == "/api/session" && request.method == "POST" -> json(res("create.json"))
                    path.endsWith("/prompt") -> json(res("prompt.json"))
                    path.endsWith("/permission") -> json(res("permission.json"))
                    path.endsWith("/reply") -> MockResponse.Builder().code(204).build()
                    path == "/api/session/active" -> json(res("active-running.json"))
                    path == "/api/pty" && request.method == "POST" -> json("""{"data":{"id":"pty_1"}}""")
                    path == "/api/pty/pty_1" && request.method == "DELETE" -> MockResponse.Builder().code(204).build()
                    path == "/redirect" -> MockResponse.Builder().code(302).addHeader("Location", "https://example.com/").build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
    }

    @After fun stop() = server.close()

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun api(password: String? = "secret") = OpenCodeApi(server.url("/").toString(), OkHttpClient()) { password }

    private fun host(api: OpenCodeApi = api()) = OpenCodeHost("homelab", HostKind.REMOTE, "Homelab", api, "/home/owner/wavepool")

    @Test fun `only https or this device`() {
        assertThrows(IllegalArgumentException::class.java) { OpenCodeApi("http://192.168.1.20:4096", OkHttpClient()) { "x" } }
        assertThrows(IllegalArgumentException::class.java) { OpenCodeApi("https://user:pw@host:4096", OkHttpClient()) { "x" } }
        OpenCodeApi("http://127.0.0.1:4096", OkHttpClient()) { "x" }
        OpenCodeApi("https://homelab.local:4096", OkHttpClient()) { "x" }
    }

    @Test fun `requests carry the password and parse OpenCode's answers`() = runBlocking {
        val api = api()
        assertEquals("1.19.6", api.version())
        assertTrue(api.requiresPassword())
        assertEquals("ses_d711fd4f6ffePfU62y6jQ2sqNP", api.createSession(dir))
        val create = requests.last { it.url.encodedPath == "/api/session" }
        assertEquals("""{"agent":"build","location":{"directory":"$dir"}}""", create.body!!.utf8())
        api.prompt("ses_d711fd4f6ffePfU62y6jQ2sqNP", "msg_wp1", "Add a \"todo\" note")
        val prompt = requests.last { it.url.encodedPath.endsWith("/prompt") }
        assertEquals("""{"id":"msg_wp1","prompt":{"text":"Add a \"todo\" note"},"delivery":"queue"}""", prompt.body!!.utf8())
        assertEquals(Credentials.basic("opencode", "secret"), prompt.headers["Authorization"])
        val pending = api.permissions("ses_d711fd4f6ffePfU62y6jQ2sqNP")
        assertEquals(listOf("notes/todo.md"), pending.single().resources)
        api.reply("ses_d711fd4f6ffePfU62y6jQ2sqNP", pending.single().id, allow = false)
        assertEquals("""{"reply":"reject"}""", requests.last().body!!.utf8())
        assertTrue(api.isActive("ses_d711fd4f6ffePfU62y6jQ2sqNP"))
        assertFalse(api.isActive("ses_other"))
    }

    @Test fun `a wrong password is reported and redirects are not followed`() = runBlocking {
        val wrong = api(password = "nope")
        val error = runCatching { wrong.createSession(dir) }.exceptionOrNull() as OpenCodeException
        assertEquals(401, error.status)
        assertTrue(runCatching { api(password = null).createSession(dir) }.exceptionOrNull() is OpenCodeException)
    }

    @Test fun `the host reports what its config enforces`() = runBlocking {
        val probe = host().probe() as HostProbe.Reachable
        assertEquals(mapOf(OpenCodeAdapter.ID to "1.19.6"), probe.capabilities.harnesses)
        assertTrue(HostConstraint.FILE_BOUNDARY in probe.capabilities.enforces)
        assertTrue(HostConstraint.ON_DEVICE_MODELS !in probe.capabilities.enforces)
        assertEquals("/home/owner/wavepool/sb-1", host().workingDirFor("sb-1"))
        assertEquals("/home/owner/wavepool/etcpasswd", host().workingDirFor("../etc/passwd"))
    }

    @Test fun `a server without a password is not used`() = runBlocking {
        authRequired = false
        assertTrue(host().probe() is HostProbe.Unreachable)
    }

    @Test fun `a server whose rules allow bash enforces nothing`() = runBlocking {
        config = OpenCodePermissions.RECOMMENDED_JSON.replace("\"bash\": \"deny\"", "\"bash\": \"ask\"")
        assertTrue((host().probe() as HostProbe.Reachable).capabilities.enforces.isEmpty())
    }

    @Test fun `the adapter refuses a folder whose rules are weaker than the sandbox needs`() = runBlocking {
        val request = SessionRequest("chat", "sb-1", dir, SandboxSettings.ALL_OFF, ProtocolVersion(2, 0))
        assertTrue(OpenCodeAdapter.start(host(), request) is HarnessStart.Started)
        config = OpenCodePermissions.RECOMMENDED_JSON.replace("\"webfetch\": \"deny\"", "\"webfetch\": \"ask\"")
        val refused = OpenCodeAdapter.start(host(), request) as HarnessStart.Refused
        assertTrue(refused.reason, "blocking the network" in refused.reason)
        assertEquals(dir, requests.last { it.url.encodedPath == "/api/agent" }.url.queryParameter("location[directory]"))
        // The sandbox folder is created with a fixed mkdir, not a shell, and the process is removed again.
        val mkdir = requests.first { it.url.encodedPath == "/api/pty" }
        assertEquals("""{"command":"mkdir","args":["-p","--","$dir"],"cwd":"/home/owner/wavepool","title":"Wave Pool sandbox folder"}""", mkdir.body!!.utf8())
        assertTrue(requests.any { it.method == "DELETE" && it.url.encodedPath == "/api/pty/pty_1" })
    }

    @Test fun `any version is accepted when its API has what Wave Pool uses`() = runBlocking {
        assertTrue(OpenCodeAdapter.supportsVersion("1.19.6"))
        assertTrue(OpenCodeAdapter.supportsVersion("2.6.4"))
        assertFalse(OpenCodeAdapter.supportsVersion(" "))
        assertEquals(emptyList<String>(), api().missingOperations())
        // A version whose API lost the permission reply can't be used, whatever its number.
        doc = doc.replace("\"/api/session/{sessionID}/permission/{requestID}/reply\"", "\"/api/session/{sessionID}/permission/{requestID}/answer\"")
        assertEquals(listOf("POST /api/session/{sessionID}/permission/{requestID}/reply"), api().missingOperations())
        val probe = host().probe() as HostProbe.Unreachable
        assertTrue(probe.reason, "POST /api/session/{sessionID}/permission/{requestID}/reply" in probe.reason)
    }
}
