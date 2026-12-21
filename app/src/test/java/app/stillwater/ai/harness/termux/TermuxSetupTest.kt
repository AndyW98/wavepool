package app.stillwater.ai.harness.termux

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.harness.ExecutionHosts
import app.stillwater.ai.harness.HarnessRegistry
import app.stillwater.ai.harness.HarnessResolution
import app.stillwater.ai.harness.HostKind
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #77: Set up Termux, and starting a Termux host again, with a fake Termux and a scripted OpenCode server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TermuxSetupTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: StillwaterDatabase
    private lateinit var hosts: ExecutionHosts
    private lateinit var setup: TermuxSetup
    private val server = MockWebServer()

    /** Whether the fake OpenCode answers, and with which password (as START_SERVER read it from stdin). */
    @Volatile private var serverPassword: String? = null

    private val bridge = object : TermuxBridge {
        var installed = true
        var permitted = true
        var failing: TermuxScript? = null
        @Volatile var failingStart = false
        val ran = mutableListOf<Pair<TermuxScript, String?>>()
        val opened = mutableListOf<TermuxScript>()

        override fun installed() = installed
        override fun permitted() = permitted
        override suspend fun run(script: TermuxScript, stdin: String?): TermuxResult {
            synchronized(ran) { ran += script to stdin }
            if (script == failing) return TermuxResult(100, "", "E: Unable to locate package nodejs\n")
            if (script == TermuxScript.START_SERVER && !failingStart) serverPassword = stdin!!.removeSuffix("\n")
            return TermuxResult(0, "", "")
        }
        override fun openTerminal(script: TermuxScript) {
            opened += script
        }
    }

    private val keys = object : AiKeyStore {
        override fun encrypt(plain: String, connectionId: String) = "$connectionId|$plain".toByteArray()
        override fun decrypt(cipher: ByteArray, connectionId: String) = String(cipher).substringAfter('|')
        override fun destroy() = Unit
    }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
        val sandboxes = Sandboxes(db.sandboxes(), File(temp.root, "sandboxes"), context.getSharedPreferences("termux-test", Context.MODE_PRIVATE))
        val doc = javaClass.getResource("/opencode/doc-paths.json")!!.readText()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val password = serverPassword ?: return MockResponse.Builder().code(503).build() // not started
                if (request.headers["Authorization"] != Credentials.basic("opencode", password)) return MockResponse.Builder().code(401).build()
                return when (request.url.encodedPath) {
                    "/global/health" -> json("""{"healthy":true,"version":"9.9.9"}""")
                    "/doc" -> json(doc)
                    "/api/agent" -> json(OpenCodeFixtures.agentsAnswer(OpenCodeFixtures.rules(OpenCodePermissions.RECOMMENDED_JSON)))
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
        val url = server.url("/").toString().trimEnd('/')
        hosts = ExecutionHosts(
            db.harness(), db.ai(), sandboxes, keys, HarnessRegistry(), OkHttpClient(),
            startTermux = { id -> setup.restart(id, onlyIfDown = true) },
        )
        var n = 0
        setup = TermuxSetup(bridge, hosts, OkHttpClient(), newPassword = { "pw-${++n}" }, waitMillis = 2_000, pollMillis = 50, url = url)
    }

    @After fun tearDown() {
        server.close()
        db.close()
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    @Test fun `readiness follows Termux and its permission`() {
        assertEquals(TermuxSetup.Readiness.READY, setup.readiness())
        bridge.permitted = false
        assertEquals(TermuxSetup.Readiness.NEEDS_PERMISSION, setup.readiness())
        bridge.installed = false
        assertEquals(TermuxSetup.Readiness.NOT_INSTALLED, setup.readiness())
    }

    @Test fun `install runs the fixed steps in order and stops at the first failure`() = runBlocking {
        val shown = mutableListOf<TermuxScript>()
        assertNull(setup.install { shown += it })
        assertEquals(setup.installSteps, shown)
        assertEquals(setup.installSteps, bridge.ran.map { it.first })
        // The recommended config goes in on stdin, the only input any step takes.
        assertEquals(OpenCodePermissions.RECOMMENDED_JSON, bridge.ran.single { it.first == TermuxScript.MAKE_WORKSPACE }.second)

        bridge.ran.clear()
        bridge.failing = TermuxScript.INSTALL_OPENCODE
        val failed = setup.install()!!
        assertTrue(failed, failed.startsWith("Installing OpenCode didn’t work: E: Unable to locate package nodejs"))
        assertEquals(listOf(TermuxScript.INSTALL_LINUX, TermuxScript.INSTALL_OPENCODE), bridge.ran.map { it.first })
    }

    @Test fun `finishing starts OpenCode with a new password and adds the host`() = runBlocking {
        setup.signIn()
        assertEquals(listOf(TermuxScript.SIGN_IN), bridge.opened)
        val added = setup.finish() as ExecutionHosts.AddResult.Added
        assertEquals("9.9.9", added.version) // any version whose API has what Wave Pool uses
        assertEquals("pw-1\n", bridge.ran.single().second)
        val host = runBlocking { db.harness().hosts() }.single()
        assertEquals(HostKind.TERMUX.name, host.kind)
        assertEquals(TermuxLinux.WORKSPACE, host.workspaceRoot)
        assertEquals("pw-1", hosts.passwordOf(host.id))
    }

    @Test fun `a chat on a stopped Termux host starts it again with its password`() = runBlocking {
        val id = (setup.finish() as ExecutionHosts.AddResult.Added).id
        val target = ExecutionTarget(id, OpenCodeAdapter.ID)
        bridge.ran.clear()
        assertTrue(hosts.resolve(target, SandboxSettings.ALL_ON) is HarnessResolution.Available)
        assertTrue("nothing restarts while it answers", bridge.ran.isEmpty())

        serverPassword = null // Android stopped Termux
        assertTrue(hosts.resolve(target, SandboxSettings.ALL_ON) is HarnessResolution.Available)
        assertEquals(listOf(TermuxScript.START_SERVER to "pw-1\n"), bridge.ran)

        // Without the permission it says why, and nothing runs.
        serverPassword = null
        bridge.ran.clear()
        bridge.permitted = false
        val refused = hosts.resolve(target, SandboxSettings.ALL_ON) as HarnessResolution.Unavailable
        assertTrue(refused.message, "Wave Pool can’t run commands in Termux" in refused.message)
        assertTrue(bridge.ran.isEmpty())
    }

    @Test fun `updating installs the latest OpenCode and restarts it`() = runBlocking {
        val id = (setup.finish() as ExecutionHosts.AddResult.Added).id
        bridge.ran.clear()
        assertNull(setup.update(id))
        assertEquals(listOf(TermuxScript.INSTALL_OPENCODE, TermuxScript.START_SERVER), bridge.ran.map { it.first })
    }

    @Test fun `the scripts are fixed, valid bash and pin no version`() {
        val dir = File(System.getProperty("user.dir"), "build/termux-scripts").apply { mkdirs() }
        TermuxScript.entries.forEach { script ->
            File(dir, "${script.name}.sh").writeText(script.body + "\n")
            val check = ProcessBuilder("bash", "-n", "-c", script.body).redirectErrorStream(true).start()
            val output = check.inputStream.bufferedReader().readText()
            assertEquals("${script.name}: $output", 0, check.waitFor())
            assertFalse(script.name, Regex("""@\d|debian:\w""").containsMatchIn(script.body))
            assertFalse(script.name, "PW=" in script.body && "read -r PW" !in script.body)
        }
        assertTrue("opencode-ai@latest" in TermuxScript.INSTALL_OPENCODE.body)
        assertTrue("--name ${TermuxLinux.CONTAINER} ${TermuxLinux.IMAGE}" in TermuxScript.INSTALL_LINUX.body)
        assertTrue("--detach" in TermuxScript.START_SERVER.body)
    }

    // #154: Add host → Termux on this phone.

    private fun onboarding() = TermuxOnboarding(setup, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO))

    private fun TermuxOnboarding.awaitIdle() = runBlocking {
        kotlinx.coroutines.withTimeout(10_000) { progress.first { it.started && !it.running } }
    }

    @Test fun `Add host preselects Termux when it's installed and not a host yet`() {
        assertEquals(HostKind.TERMUX, TermuxOnboarding.defaultKind(termuxInstalled = true, hasTermuxHost = false))
        assertEquals(HostKind.REMOTE, TermuxOnboarding.defaultKind(termuxInstalled = false, hasTermuxHost = false))
        assertEquals(HostKind.REMOTE, TermuxOnboarding.defaultKind(termuxInstalled = true, hasTermuxHost = true))
        val flow = onboarding()
        assertEquals(TermuxSetup.Readiness.READY, flow.readiness())
        bridge.permitted = false
        assertEquals("the bootstrap comes first", TermuxSetup.Readiness.NEEDS_PERMISSION, flow.readiness())
    }

    @Test fun `onboarding runs every step by itself and adds the host on the fixed address`() {
        val flow = onboarding()
        flow.start()
        val done = flow.awaitIdle()
        assertTrue("$done", done.done)
        assertNull(done.error)
        assertTrue(done.steps.values.all { it == StepState.DONE })
        assertEquals(
            listOf(TermuxScript.INSTALL_LINUX, TermuxScript.INSTALL_OPENCODE, TermuxScript.MAKE_WORKSPACE, TermuxScript.START_SERVER),
            bridge.ran.map { it.first },
        )
        val host = runBlocking { db.harness().hosts() }.single()
        assertEquals(HostKind.TERMUX.name, host.kind)
        assertEquals(done.hostId, host.id)
        assertEquals("9.9.9", done.version)
        // Starting again once done does nothing.
        flow.start()
        assertEquals(4, bridge.ran.size)
    }

    @Test fun `a failed step stops there and Retry carries on from it`() {
        val flow = onboarding()
        bridge.failing = TermuxScript.INSTALL_OPENCODE
        flow.start()
        val failed = flow.awaitIdle()
        assertTrue(failed.failed)
        assertEquals(StepState.DONE, failed.steps[TermuxStep.INSTALL_LINUX])
        assertEquals(StepState.FAILED, failed.steps[TermuxStep.INSTALL_OPENCODE])
        assertEquals(StepState.PENDING, failed.steps[TermuxStep.START])
        assertTrue(failed.error!!, failed.error!!.contains("Unable to locate package nodejs"))

        bridge.failing = null
        bridge.ran.clear()
        flow.retry()
        val done = runBlocking { kotlinx.coroutines.withTimeout(10_000) { flow.progress.first { it.done } } }
        assertNull(done.error)
        assertEquals(TermuxScript.INSTALL_OPENCODE, bridge.ran.first().first) // Linux isn't installed again
    }

    @Test fun `a failed connection check reports why and Retry starts OpenCode again`() {
        val flow = onboarding()
        bridge.failingStart = true // START_SERVER "works" but nothing answers
        flow.start()
        val failed = flow.awaitIdle()
        assertTrue(failed.failed)
        assertEquals(StepState.FAILED, failed.steps[TermuxStep.START])
        assertTrue(failed.error!!, failed.error!!.contains("didn’t start in Termux"))
        assertTrue(runBlocking { db.harness().hosts() }.isEmpty())

        bridge.failingStart = false
        flow.retry()
        val done = runBlocking { kotlinx.coroutines.withTimeout(10_000) { flow.progress.first { it.done } } }
        assertTrue(done.steps.values.all { it == StepState.DONE })
        assertEquals(1, runBlocking { db.harness().hosts() }.size)
    }
}
