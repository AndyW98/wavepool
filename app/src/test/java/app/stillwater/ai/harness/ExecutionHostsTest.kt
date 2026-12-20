package app.stillwater.ai.harness

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.harness.opencode.OpenCodeAdapter
import app.stillwater.ai.harness.opencode.OpenCodeFixtures
import app.stillwater.ai.harness.opencode.OpenCodePermissions
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.data.db.StillwaterDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #78/#77: adding, using and removing hosts; checked against a scripted OpenCode server on this machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExecutionHostsTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: StillwaterDatabase
    private lateinit var sandboxes: Sandboxes
    private lateinit var hosts: ExecutionHosts
    private val registry = HarnessRegistry()
    private val server = MockWebServer()
    private var version = "1.19.6"
    private var config = OpenCodePermissions.RECOMMENDED_JSON
    private var authRequired = true
    private var doc = javaClass.getResource("/opencode/doc-paths.json")!!.readText()

    /** Reversible, so a test can see what was stored and that it is bound to the host. */
    private val keys = object : AiKeyStore {
        override fun encrypt(plain: String, connectionId: String) = "$connectionId|$plain".toByteArray()
        override fun decrypt(cipher: ByteArray, connectionId: String): String {
            val (bound, plain) = String(cipher).split('|', limit = 2)
            check(bound == connectionId) { "Key moved between hosts" }
            return plain
        }
        override fun destroy() = Unit
    }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
        sandboxes = Sandboxes(
            db.sandboxes(), File(temp.root, "sandboxes"), context.getSharedPreferences("hosts-test", Context.MODE_PRIVATE),
        )
        hosts = ExecutionHosts(db.harness(), db.ai(), sandboxes, keys, registry, OkHttpClient())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                val authorized = request.headers["Authorization"] == Credentials.basic("opencode", "secret")
                if (authRequired && !authorized) return MockResponse.Builder().code(401).build()
                return when (path) {
                    "/global/health" -> json("""{"healthy":true,"version":"$version"}""")
                    "/doc" -> json(doc)
                    "/api/agent" -> json(OpenCodeFixtures.agentsAnswer(OpenCodeFixtures.rules(config)))
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
    }

    @After fun tearDown() {
        server.close()
        db.close()
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun termux(password: String = "secret") = ExecutionHosts.Setup(
        HostKind.TERMUX, "Termux", server.url("/").toString(), "/data/wavepool", password,
    )

    @Test fun `a setup is checked before anything is sent`() {
        val remote = ExecutionHosts.Setup(HostKind.REMOTE, "Homelab", "https://homelab.local:4096", "/srv/wp", "pw")
        assertEquals("Confirm the host’s certificate fingerprint (SHA-256).", hosts.problem(remote))
        assertNull(hosts.problem(remote.copy(fingerprint = "ab".repeat(32))))
        assertEquals("Use https:// for a host on another machine.", hosts.problem(remote.copy(url = "http://homelab.local:4096", fingerprint = "ab".repeat(32))))
        assertTrue(hosts.problem(remote.copy(workspaceRoot = "srv/wp")).orEmpty().contains("absolute"))
        assertTrue(hosts.problem(remote.copy(workspaceRoot = "/srv/../etc")).orEmpty().contains("absolute"))
        assertTrue(hosts.problem(remote.copy(password = "")).orEmpty().contains("password"))
        assertTrue(hosts.problem(termux().copy(url = "http://192.168.1.2:4096")).orEmpty().contains("127.0.0.1"))
        assertNull(hosts.problem(termux()))
    }

    @Test fun `a host is saved only after it answers as a supported OpenCode that enforces the rules`() = runBlocking {
        val full = doc
        doc = doc.replace("\"/api/session/{sessionID}/event\"", "\"/api/session/{sessionID}/events\"")
        assertTrue((hosts.add(termux()) as ExecutionHosts.AddResult.Failed).message.contains("doesn’t have what Wave Pool uses"))
        doc = full
        version = "2.0.0" // a version Wave Pool hasn't seen is fine when its API has everything
        assertEquals("2.0.0", (hosts.add(termux()) as ExecutionHosts.AddResult.Added).version)
        db.harness().deleteAllHosts()
        version = "1.19.6"
        config = """{"permission":{"*":"ask","bash":"allow"}}"""
        assertTrue((hosts.add(termux()) as ExecutionHosts.AddResult.Failed).message.contains("doesn’t enforce"))
        config = OpenCodePermissions.RECOMMENDED_JSON
        authRequired = false
        assertTrue((hosts.add(termux()) as ExecutionHosts.AddResult.Failed).message.contains("without a password"))
        authRequired = true
        assertTrue(hosts.add(termux(password = "wrong")) is ExecutionHosts.AddResult.Failed)
        assertTrue(db.harness().hosts().isEmpty())

        val added = hosts.add(termux()) as ExecutionHosts.AddResult.Added
        assertEquals("1.19.6", added.version)
        val saved = db.harness().hosts().single()
        assertEquals(HostKind.TERMUX.name, saved.kind)
        assertNull(saved.fingerprint)
        assertEquals("host:${added.id}|secret", String(checkNotNull(saved.passwordCipher)))
    }

    @Test fun `a saved host resolves for a chat and is gone once removed`() = runBlocking {
        val id = (hosts.add(termux()) as ExecutionHosts.AddResult.Added).id
        val target = ExecutionTarget(id, OpenCodeAdapter.ID)
        val network = SandboxSettings.ALL_ON
        val resolved = hosts.resolve(target, network)
        assertTrue(resolved.toString(), resolved is HarnessResolution.Available)
        assertEquals("/data/wavepool/default", (resolved as HarnessResolution.Available).host.workingDirFor(Sandboxes.DEFAULT_ID))

        sandboxes.ensureDefault()
        sandboxes.setExecutionTarget(Sandboxes.DEFAULT_ID, target)
        db.ai().createChat(AiChatEntity("chat", "Chat", null, 1, 1))
        db.ai().setChatExecutionTarget("chat", id, OpenCodeAdapter.ID)
        db.harness().saveSession(HarnessSessionEntity("chat", id, OpenCodeAdapter.ID, "ses_1", "{}", false, 1))

        hosts.remove(id)
        assertTrue(db.harness().hosts().isEmpty())
        assertNull(db.harness().session("chat"))
        assertEquals(ExecutionTarget.BUILT_IN, sandboxes.executionTargetForChat(null))
        assertNull(db.ai().getChat("chat")?.executionHostId)
        assertEquals(UnavailableReason.UNKNOWN_HOST, (hosts.resolve(target, network) as HarnessResolution.Unavailable).reason)
    }

    @Test fun `deleting all AI data removes hosts and sessions`() = runBlocking {
        hosts.add(termux())
        db.harness().saveSession(HarnessSessionEntity("chat", "h", OpenCodeAdapter.ID, "ses_1", "{}", false, 1))
        db.ai().wipeAll()
        assertTrue(hosts.observe().first().isEmpty())
        assertNull(db.harness().session("chat"))
    }

    @Test fun `the built-in target is stored as the default`() = runBlocking {
        sandboxes.ensureDefault()
        sandboxes.setExecutionTarget(Sandboxes.DEFAULT_ID, ExecutionTarget.BUILT_IN)
        assertNull(sandboxes.get(Sandboxes.DEFAULT_ID)?.executionHostId)
        assertNotNull(ExecutionHosts.choices(emptyList()).single { it.first == ExecutionTarget.BUILT_IN })
        assertEquals("Removed host", ExecutionHosts.labelOf(ExecutionTarget("gone", OpenCodeAdapter.ID), emptyList()))
    }

    @Test fun `a chat on a host warns when its sandbox can't run code`() = runBlocking {
        val sandbox = sandboxes.ensureDefault()
        val remote = ExecutionTarget("h", OpenCodeAdapter.ID)
        assertTrue(app.stillwater.ui.ai.needsRunCode(remote, sandbox))
        assertTrue(!app.stillwater.ui.ai.needsRunCode(ExecutionTarget.BUILT_IN, sandbox))
        sandboxes.setCodeExecution(Sandboxes.DEFAULT_ID, app.stillwater.ai.sandbox.SandboxSwitch.ON)
        assertTrue(!app.stillwater.ui.ai.needsRunCode(remote, sandboxes.get(Sandboxes.DEFAULT_ID)))
    }
}
