package app.stillwater.ai.agent

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.hosts.ExecutionHosts
import app.stillwater.ai.hosts.ThreadEnvironment
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** #80: a chat replies only when its host and harness can run here; otherwise nothing is sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThreadEnvironmentChatTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var db: StillwaterDatabase
    private lateinit var settings: AiSettings
    private lateinit var sandboxes: Sandboxes
    private lateinit var hosts: ExecutionHosts
    private val connection = AiConnectionEntity("connection", "Local", AiProviderType.OPENAI_COMPATIBLE,
        "http://localhost/v1", "model", null, isDefault = true, createdAt = 1)

    private class Counting : AiProvider {
        val requests = mutableListOf<AiRequest>()
        override suspend fun listModels() = listOf("model")
        override fun chat(request: AiRequest) = flowOf(AiEvent.Text("Answer"), AiEvent.Done).also { requests += request }
    }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).build()
        settings = AiSettings(context)
        settings.setEnabled(true)
        sandboxes = Sandboxes(db.sandboxes(), File(temp.root, "sandboxes"),
            context.getSharedPreferences("environment-chat-test", Context.MODE_PRIVATE), defaultSettings = { SandboxSettings.ALL_ON })
        hosts = ExecutionHosts(db.hosts())
        runBlocking { db.ai().upsertConnection(connection) }
    }

    @After fun tearDown() {
        settings.setEnabled(false)
        db.close()
    }

    private fun session(provider: AiProvider, scope: kotlinx.coroutines.CoroutineScope) = ChatSession(
        "chat", db.ai(), AiAgent(AiActionRegistry(emptyList()), AiApprovals(db.ai())), sandboxes::settingsForChat,
        AiClient(settings) { provider }, scope,
        environmentFor = { chat -> hosts.environmentFor(chat, sandboxes.forChat(chat.sandboxId)) },
    )

    @Test fun `a chat on this phone with the Wave Pool assistant replies`() = runBlocking<Unit> {
        db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1))
        val provider = Counting()
        val session = session(provider, this)
        withTimeout(10_000) { checkNotNull(session.send("Hi")).join() }
        assertEquals(1, provider.requests.size)
        assertNull(session.error.value)
    }

    @Test fun `a chat whose harness can't run here sends nothing and says why`() = runBlocking<Unit> {
        db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1, harness = "opencode"))
        val provider = Counting()
        val session = session(provider, this)
        withTimeout(10_000) { checkNotNull(session.send("Hi")).join() }
        assertEquals(0, provider.requests.size)
        assertEquals(ThreadEnvironment.UNKNOWN_HARNESS, session.error.value)
        assertEquals(emptyList<Any>(), db.ai().observeMessages("chat").first())
    }

    @Test fun `a chat whose host is gone sends nothing`() = runBlocking<Unit> {
        db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1, hostId = "deleted-host"))
        val provider = Counting()
        val session = session(provider, this)
        withTimeout(10_000) { checkNotNull(session.send("Hi")).join() }
        assertEquals(0, provider.requests.size)
        assertEquals(ThreadEnvironment.MISSING_HOST, session.error.value)
    }
}
