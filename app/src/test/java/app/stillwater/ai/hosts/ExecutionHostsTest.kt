package app.stillwater.ai.hosts

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExecutionHostsTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var db: StillwaterDatabase
    private lateinit var sandboxes: Sandboxes
    private lateinit var hosts: ExecutionHosts
    private var ids = 0

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
        sandboxes = Sandboxes(db.sandboxes(), File(temp.root, "sandboxes"), context.getSharedPreferences("hosts-test", Context.MODE_PRIVATE),
            newId = { "s${++ids}" })
        hosts = ExecutionHosts(db.hosts(), clock = { 100L }, newId = { "h${++ids}" })
    }

    @After fun tearDown() = db.close()

    private suspend fun chat(id: String, sandboxId: String?) =
        db.ai().createChat(AiChatEntity(id, id, null, 1, 1, sandboxId = sandboxId))

    private suspend fun environment(chatId: String): ThreadEnvironment {
        val chat = checkNotNull(db.ai().getChat(chatId))
        return hosts.environmentFor(chat, sandboxes.forChat(chat.sandboxId))
    }

    @Test fun `this phone is created once, is listed, and can't be removed`() = runBlocking<Unit> {
        val first = hosts.ensureBuiltIn()
        assertEquals(first, hosts.ensureBuiltIn())
        assertEquals(ExecutionHosts.THIS_DEVICE_NAME, first.name)
        assertEquals(HostKind.THIS_DEVICE, first.hostKind)
        assertEquals(listOf(first), hosts.observe().first())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { hosts.delete(ExecutionHosts.THIS_DEVICE_ID) } }
    }

    @Test fun `a new chat inherits its sandbox's defaults and can override them`() = runBlocking<Unit> {
        val work = sandboxes.create("Work")
        val other = hosts.add("Second phone", HostKind.THIS_DEVICE.name)
        hosts.setSandboxDefaults(work.id, other.id, AgentHarness.WAVE_POOL)
        chat("c", work.id)
        chat("d", null)

        assertEquals(other, environment("c").host)
        assertEquals(EnvironmentSource.SANDBOX, environment("c").hostSource)
        assertEquals(EnvironmentSource.APP, environment("d").hostSource)

        hosts.setChatOverrides("c", ExecutionHosts.THIS_DEVICE_ID, null)
        assertEquals(ExecutionHosts.THIS_DEVICE_ID, environment("c").host?.id)
        assertEquals(EnvironmentSource.THREAD, environment("c").hostSource)
        assertEquals(EnvironmentSource.SANDBOX, environment("c").harnessSource)

        // Clearing the override inherits again.
        hosts.setChatOverrides("c", null, null)
        assertEquals(other, environment("c").host)
    }

    @Test fun `naming a host that doesn't exist is refused`() = runBlocking<Unit> {
        chat("c", null)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { hosts.setChatOverrides("c", "nope", null) } }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { hosts.setSandboxDefaults(Sandboxes.DEFAULT_ID, "nope", null) }
        }
        assertNull(db.ai().getChat("c")?.hostId)
    }

    @Test fun `deleting a host sends its sandboxes and chats back to inheriting`() = runBlocking<Unit> {
        val work = sandboxes.create("Work")
        val other = hosts.add("Second phone", HostKind.THIS_DEVICE.name)
        hosts.setSandboxDefaults(work.id, other.id, null)
        chat("c", work.id)
        hosts.setChatOverrides("c", other.id, AgentHarness.WAVE_POOL)

        hosts.delete(other.id)

        assertNull(sandboxes.get(work.id)?.defaultHostId)
        val chat = checkNotNull(db.ai().getChat("c"))
        assertNull(chat.hostId)
        assertEquals("the harness override stays", AgentHarness.WAVE_POOL.id, chat.harness)
        assertEquals(ExecutionHosts.THIS_DEVICE_ID, environment("c").host?.id)
        assertNull(environment("c").refusal)
    }

    @Test fun `a branch keeps its thread's choices, and deleting all AI data brings this phone back`() = runBlocking<Unit> {
        chat("c", null)
        hosts.setChatOverrides("c", ExecutionHosts.THIS_DEVICE_ID, AgentHarness.WAVE_POOL)
        val original = checkNotNull(db.ai().getChat("c"))
        db.ai().createChat(original.copy(id = "branch"))
        assertEquals(EnvironmentSource.THREAD, environment("branch").hostSource)

        db.ai().wipeAll()
        assertEquals(emptyList<ExecutionHostEntity>(), db.hosts().all())
        assertEquals(listOf(ExecutionHosts.THIS_DEVICE_ID), hosts.all().map { it.id })
    }
}
