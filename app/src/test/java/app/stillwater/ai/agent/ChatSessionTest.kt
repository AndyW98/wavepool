package app.stillwater.ai.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiDataWiper
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.ContextCut
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatSessionTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var settings: AiSettings
    private val connection = AiConnectionEntity("connection", "Local", AiProviderType.OPENAI_COMPATIBLE,
        "http://localhost/v1", "model", null, isDefault = true, createdAt = 1)
    private val agent get() = AiAgent(AiActionRegistry(emptyList()), AiApprovals(db.ai()))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
        settings = AiSettings(ApplicationProvider.getApplicationContext())
        settings.setEnabled(true)
        runBlocking {
            db.ai().upsertConnection(connection)
            db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1))
        }
    }

    @After fun tearDown() {
        settings.setEnabled(false)
        db.close()
    }

    @Test fun `a request cut to fit the context is reported until a reply needs no cut`() = runBlocking<Unit> {
        var cut: ContextCut? = ContextCut(summarisedMessages = 4, shortenedMessages = 1)
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                cut?.let { emit(AiEvent.Fitted(it)) }
                emit(AiEvent.Text("ok"))
                emit(AiEvent.Done)
            }
        }
        val client = AiClient(settings) { provider }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this)
        session.send("hello")?.join()
        assertEquals(ContextCut(summarisedMessages = 4, shortenedMessages = 1), session.contextCut.value)
        cut = null
        session.send("again")?.join()
        assertNull(session.contextCut.value)
    }

    @Test fun `switch off cancels streaming and blocks future requests`() = runBlocking {
        val began = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        var calls = 0
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                calls++
                try {
                    emit(AiEvent.Text("partial"))
                    began.complete(Unit)
                    awaitCancellation()
                } finally {
                    ended.complete(Unit)
                }
            }
        }
        val client = AiClient(settings) { provider }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this)
        session.send("hello")
        withTimeout(5000) { began.await() }
        settings.setEnabled(false)
        withTimeout(5000) { ended.await() }
        client.cancelActive()
        session.send("again")
        assertNull(client.provider(connection))
        assertEquals(1, calls)
    }

    @Test fun `wipe waits for every active stream before deleting data`() = runBlocking {
        db.ai().createChat(AiChatEntity("second", "Second", connection.id, 2, 2))
        val began = Channel<Unit>(2)
        var ended = 0
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                try {
                    emit(AiEvent.Text("partial"))
                    began.send(Unit)
                    awaitCancellation()
                } finally {
                    ended++
                }
            }
        }
        val client = AiClient(settings) { provider }
        ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this).send("first")
        ChatSession("second", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this).send("second")
        withTimeout(5000) { repeat(2) { began.receive() } }
        val keys = object : AiKeyStore {
            override fun encrypt(plain: String, connectionId: String): ByteArray = error("Unused")
            override fun decrypt(cipher: ByteArray, connectionId: String): String = error("Unused")
            override fun destroy() { assertEquals(2, ended) }
        }
        AiDataWiper(db.ai(), keys, client).wipe()
        assertTrue(db.ai().observeChats().first().isEmpty())
    }

    @Test fun `restoring a partial response marks it stopped and drops pending approvals`() = runBlocking {
        db.ai().insertMessage(AiMessageEntity("draft", "chat", AiRole.ASSISTANT, "Partial", ChatSession.STREAMING, 2))
        val client = AiClient(settings) { error("Restoring must not build a provider") }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this)
        session.restore()
        assertEquals("Partial\n\n(Stopped)", db.ai().observeMessages("chat").first().single().content)
        assertNull(session.pendingApproval.value)
    }
}
