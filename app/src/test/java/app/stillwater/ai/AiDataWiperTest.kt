package app.stillwater.ai

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiDao
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiDataWiperTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var dao: AiDao

    private class FakeKeyStore : AiKeyStore {
        var destroyed = 0
        var generation = 0
        override fun encrypt(plain: String, connectionId: String) = "g$generation:$plain".toByteArray()
        override fun decrypt(cipher: ByteArray, connectionId: String) = String(cipher).substringAfter(':')
        override fun destroy() { destroyed++; generation++ }
    }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.ai()
    }

    @After fun tearDown() = db.close()

    @Test fun wipeCancelsEmptiesTablesAndDestroysKeys() = runBlocking {
        val keys = FakeKeyStore()
        dao.upsertConnection(
            AiConnectionEntity(
                id = "c1", name = "n", providerType = AiProviderType.OPENAI_COMPATIBLE, baseUrl = "http://h/v1",
                model = "m", encryptedKey = keys.encrypt("sk", "c1"), isDefault = true, createdAt = 1,
            ),
        )
        db.sandboxes().insert(app.stillwater.ai.sandbox.SandboxEntity("s1", "Work", "s1", createdAt = 1, updatedAt = 1))
        dao.createChat(AiChatEntity(id = "chat1", connectionId = "c1", title = "t", createdAt = 1, updatedAt = 1))
        dao.createChat(AiChatEntity(id = "chat2", connectionId = null, title = "w", createdAt = 1, updatedAt = 1, sandboxId = "s1"))
        dao.setSiteRule(app.stillwater.ai.data.AiSiteRuleEntity("example.com", "browser.browse", app.stillwater.ai.data.AiTier.NEVER))
        var cancelled = 0

        AiDataWiper(dao, keys) { cancelled++ }.wipe()

        assertEquals(1, cancelled)
        assertEquals(1, keys.destroyed)
        assertTrue(dao.observeConnections().first().isEmpty())
        assertTrue(dao.observeChats().first().isEmpty())
        assertTrue(dao.allSiteRules().isEmpty())
        assertTrue(db.sandboxes().all().isEmpty())
        // a new key store generation still encrypts afterwards
        assertEquals("sk2", keys.decrypt(keys.encrypt("sk2", "c2"), "c2"))
    }
}
