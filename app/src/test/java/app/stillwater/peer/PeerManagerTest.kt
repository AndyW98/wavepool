package app.stillwater.peer

import app.stillwater.data.db.PeerDao
import app.stillwater.data.db.PeerEntity
import app.stillwater.peer.discovery.DiscoveredDevice
import app.stillwater.peer.discovery.PeerDiscovery
import app.stillwater.peer.protocol.PeerInfoDto
import app.stillwater.peer.protocol.PeerProtocol
import app.stillwater.source.LibrarySource
import app.stillwater.core.model.Provenance
import app.stillwater.data.local.FolderFilter
import app.stillwater.data.local.FolderOverview
import app.stillwater.source.OpenTarget
import app.stillwater.source.FileCard
import app.stillwater.source.FileDetail
import kotlinx.coroutines.flow.flowOf
import app.stillwater.source.SourceId
import app.stillwater.source.SourceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PeerManagerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()

    private class FakeDao : PeerDao {
        val rows = MutableStateFlow<List<PeerEntity>>(emptyList())
        override fun observeAll(): Flow<List<PeerEntity>> = rows
        override suspend fun all(): List<PeerEntity> = rows.value
        override suspend fun upsert(peer: PeerEntity) { rows.value = rows.value.filter { it.installId != peer.installId } + peer }
        override suspend fun updateName(installId: String, name: String) {
            rows.value = rows.value.map { if (it.installId == installId) it.copy(name = name) else it }
        }
        override suspend fun delete(installId: String) { rows.value = rows.value.filter { it.installId != installId } }
    }

    /** Deliberately leaky: reports every device, so the manager's own filtering is what's tested. */
    private class FakeDiscovery : PeerDiscovery {
        override val devices = MutableStateFlow<Map<String, DiscoveredDevice>>(emptyMap())
        override fun start() {}
        override fun stop() {}
        override fun setScanningForNew(enabled: Boolean) {}
        override fun advertise(name: String, port: Int) {}
        override fun stopAdvertising() {}
    }

    private class NoopSource(override val id: SourceId) : LibrarySource {
        override val provenance = Provenance.PEER
        override val readOnly = true
        override fun folders(): Flow<FolderOverview> = flowOf(FolderOverview(0, 0, emptyList()))
        override fun files(filter: FolderFilter, query: String): Flow<List<FileCard>> = flowOf(emptyList())
        override fun file(id: String): Flow<FileDetail?> = flowOf(null)
        override suspend fun open(id: String): OpenTarget? = null
    }

    private val dao = FakeDao()
    private val discovery = FakeDiscovery()
    private val local = NoopSource(SourceId.ThisDevice)
    private val registry = SourceRegistry(local) { "Me" }
    private lateinit var manager: PeerManager

    @Before fun setUp() {
        server.start()
        manager = PeerManager(dao, Allowlist(), discovery, OkHttpClient(), registry, { id, _ -> NoopSource(SourceId.Peer(id)) }, scope)
        manager.start()
    }

    @After fun tearDown() { scope.cancel(); server.close() }

    private fun device(id: String, name: String) =
        DiscoveredDevice(id, name, server.hostName, server.port, serviceName = name)

    private fun infoResponse(id: String, protocol: Int = PeerProtocol.VERSION) = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .body(PeerProtocol.json.encodeToString(PeerInfoDto.serializer(), PeerInfoDto(protocol, id, "x")))
        .build()

    private fun <T> await(flow: Flow<T>, predicate: (T) -> Boolean): T =
        runBlocking { withTimeout(5_000) { flow.first(predicate) } }

    @Test fun `only allowlisted devices become sources, and go online after a health check`() {
        repeat(10) { server.enqueue(infoResponse("tablet")) }
        dao.rows.value = listOf(PeerEntity("tablet", "Old name", 0))
        discovery.devices.value = mapOf(
            "tablet" to device("tablet", "Living-room Tablet"),
            "stranger" to device("stranger", "Neighbour's Phone"),
        )

        val entries = await(registry.entries) { list -> list.any { it.online == true } }
        assertEquals(listOf(SourceId.ThisDevice, SourceId.Peer("tablet")), entries.map { it.id })
        assertEquals("Living-room Tablet", entries[1].name)
        // The non-allowlisted device is only offered as a candidate (Settings), never as a source.
        assertEquals(listOf("stranger"), await(manager.candidates) { it.isNotEmpty() }.map { it.installId })
        // Advertised name is persisted.
        await(dao.rows) { it.single().name == "Living-room Tablet" }
    }

    @Test fun `allowlisted but undiscovered peer shows offline, and removal drops it`() = runBlocking {
        dao.rows.value = listOf(PeerEntity("laptop", "Laptop", 0))
        val e = await(registry.entries) { it.size == 2 }
        assertEquals(false, e[1].online)

        manager.remove("laptop")
        val after = await(registry.entries) { it.size == 1 }
        assertTrue(after.single().id == SourceId.ThisDevice)
    }

    @Test fun `health check rejects an address now answering with a different install id`() {
        repeat(10) { server.enqueue(infoResponse("someone-else")) }
        dao.rows.value = listOf(PeerEntity("tablet", "Tablet", 0))
        discovery.devices.value = mapOf("tablet" to device("tablet", "Tablet"))
        // Give the health check time to run; it must not flip the peer online.
        runBlocking { withTimeout(5_000) { while (server.requestCount == 0) kotlinx.coroutines.delay(20) } }
        Thread.sleep(300)
        assertEquals(false, registry.entries.value[1].online)
    }

    @Test fun `a peer on an older protocol version is ignored`() {
        repeat(10) { server.enqueue(infoResponse("tablet", protocol = PeerProtocol.VERSION - 1)) }
        dao.rows.value = listOf(PeerEntity("tablet", "Tablet", 0))
        discovery.devices.value = mapOf("tablet" to device("tablet", "Tablet"))
        runBlocking { withTimeout(5_000) { while (server.requestCount == 0) kotlinx.coroutines.delay(20) } }
        Thread.sleep(300)
        assertEquals(false, registry.entries.value[1].online)
    }
}
