package app.stillwater.ai.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiMessage
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.sandbox.OnDeviceOnly
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #24: a chat in an on-device-only sandbox never sends a request to a cloud provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnDeviceOnlyChatTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var settings: AiSettings
    private val cloud = AiConnectionEntity("cloud", "Cloud", AiProviderType.OPENAI_COMPATIBLE,
        "https://example.invalid/v1", "big-model", null, isDefault = true, createdAt = 1)
    private val phone = AiConnectionEntity("phone", "On this device", AiProviderType.ON_DEVICE,
        "", "chat-on-device", null, isDefault = false, createdAt = 2)
    private val agent get() = AiAgent(AiActionRegistry(emptyList()), AiApprovals(db.ai()))
    private var sandbox = SandboxSettings.ALL_ON.copy(onDeviceOnly = true)

    /** Counts every request; a provider of either kind. */
    private class Recording(override val onDevice: Boolean) : AiProvider {
        val requests = mutableListOf<AiRequest>()
        override suspend fun listModels() = emptyList<String>()
        override fun chat(request: AiRequest): Flow<AiEvent> = flow {
            requests += request
            emit(AiEvent.Text(if (onDevice) "local" else "cloud"))
            emit(AiEvent.Done)
        }
    }

    private val cloudProvider = Recording(onDevice = false)
    private val localProvider = Recording(onDevice = true)
    private val client get() = AiClient(settings) { connection ->
        if (connection.providerType == AiProviderType.ON_DEVICE) localProvider else cloudProvider
    }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
        settings = AiSettings(ApplicationProvider.getApplicationContext())
        settings.setEnabled(true)
        runBlocking {
            db.ai().upsertConnection(cloud)
            db.ai().createChat(AiChatEntity("chat", "Chat", cloud.id, 1, 1))
        }
    }

    @After fun tearDown() {
        settings.setEnabled(false)
        db.close()
    }

    private fun session(scope: kotlinx.coroutines.CoroutineScope) =
        ChatSession("chat", db.ai(), agent, { sandbox }, client, scope)

    @Test fun `without an on-device model the chat refuses and the cloud is never called`() = runBlocking<Unit> {
        val session = session(this)
        session.send("hello")?.join()
        assertEquals(OnDeviceOnly.NO_LOCAL_MODEL, session.error.value)
        assertTrue(cloudProvider.requests.isEmpty())
        assertNull(session.connection())
    }

    @Test fun `a chat set to a cloud connection replies with the on-device model instead`() = runBlocking<Unit> {
        db.ai().upsertConnection(phone)
        val session = session(this)
        assertEquals(phone, session.connection())
        session.send("hello")?.join()
        assertNull(session.error.value)
        assertTrue(cloudProvider.requests.isEmpty())
        assertEquals(1, localProvider.requests.size)
        assertEquals("local", session.messages.first().last { it.role == AiRole.ASSISTANT }.content)
    }

    @Test fun `without the setting the chat's cloud connection is used as before`() = runBlocking<Unit> {
        db.ai().upsertConnection(phone)
        sandbox = SandboxSettings.ALL_ON
        val session = session(this)
        assertEquals(cloud, session.connection())
        session.send("hello")?.join()
        assertEquals(1, cloudProvider.requests.size)
        assertTrue(localProvider.requests.isEmpty())
    }

    @Test fun `the agent refuses a cloud provider right before the request`() = runBlocking<Unit> {
        val events = agent.run(
            cloudProvider, "big-model", listOf(AiMessage(AiRole.USER, "hello")), toolsEnabled = true, sandbox = { sandbox },
        ) { error("No prompt expected") }.toList()
        assertEquals(listOf(AgentEvent.Failed(OnDeviceOnly.CLOUD_REFUSED)), events)
        assertTrue(cloudProvider.requests.isEmpty())
    }

    @Test fun `turning the setting on between rounds stops the next cloud request`() = runBlocking<Unit> {
        sandbox = SandboxSettings.ALL_ON
        val provider = object : AiProvider {
            var requests = 0
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest): Flow<AiEvent> = flow {
                requests++
                // The model asks for a tool it doesn't have; the owner turns the setting on meanwhile.
                sandbox = sandbox.copy(onDeviceOnly = true)
                emit(AiEvent.ToolCalls(listOf(app.stillwater.ai.provider.AiToolCall("c", "search_library", "{}"))))
                emit(AiEvent.Done)
            }
        }
        val events = agent.run(provider, "big-model", listOf(AiMessage(AiRole.USER, "hello")), true, { sandbox }) {
            error("No prompt expected")
        }.toList()
        assertEquals(1, provider.requests)
        assertEquals(AgentEvent.Failed(OnDeviceOnly.CLOUD_REFUSED), events.last())
    }
}
