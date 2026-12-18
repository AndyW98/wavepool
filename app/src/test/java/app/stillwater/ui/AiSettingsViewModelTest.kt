package app.stillwater.ui

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiDataWiper
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.browser.BrowserCapability
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiDao
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.ai.connect.CloudProvider
import app.stillwater.ui.settings.AiConnectionDraft
import app.stillwater.ui.settings.ConnectOutcome
import app.stillwater.ui.settings.AiSettingsResult
import app.stillwater.ui.settings.AiSettingsViewModel
import app.stillwater.ui.settings.overriddenByNever
import app.stillwater.ai.data.AiTier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.GeneralSecurityException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiSettingsViewModelTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var dao: AiDao
    private lateinit var settings: AiSettings
    private lateinit var vm: AiSettingsViewModel
    private var otherKeysReset = 0
    private val keys = TestKeys()
    private var providerCalls = 0
    private var reply: AiEvent = AiEvent.Text("Hi")
    private var listed = listOf("local", "", "local", "vision")
    private val draft = AiConnectionDraft(name = "Local", baseUrl = "http://localhost:8080/v1", model = "local", newKey = "secret")

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
        dao = db.ai()
        settings = AiSettings(ApplicationProvider.getApplicationContext()).apply { setEnabled(true) }
        val client = AiClient(settings) {
            providerCalls++
            object : AiProvider {
                override suspend fun listModels() = listed
                override fun chat(request: AiRequest) = flowOf(reply, AiEvent.Done)
            }
        }
        vm = AiSettingsViewModel(settings, dao, keys, client, AiDataWiper(dao, keys, client), AiActionRegistry(listOf(object : BrowserAction {
            override val id = "browser_read"
            override val description = "Read web page"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val capability = BrowserCapability.BROWSE
            override val readOnly = true
            override fun hostFor(argumentsJson: String, currentHost: String?) = currentHost
            override suspend fun run(argumentsJson: String) = ""
        })), onKeysReset = { otherKeysReset++ })
    }

    @After fun tearDown() {
        settings.setEnabled(false)
        db.close()
    }

    @Test fun `individual browser actions are excluded from the approval rows`() {
        assertTrue(vm.actions.none { it is BrowserAction })
    }

    @Test fun `save capability tiers and add or remove a site exception`() = runBlocking {
        assertTrue(vm.setTier(BrowserCapability.BROWSE.id, AiTier.ASK) is AiSettingsResult.Success)
        assertTrue(vm.setTier(BrowserCapability.INTERACT.id, AiTier.NEVER) is AiSettingsResult.Success)
        assertEquals(AiTier.ASK, dao.getApproval(BrowserCapability.BROWSE.id)?.tier)
        assertEquals(AiTier.NEVER, dao.getApproval(BrowserCapability.INTERACT.id)?.tier)
        assertTrue(vm.saveSiteRule("work", "https://example.com/path", BrowserCapability.BROWSE, AiTier.NEVER) is AiSettingsResult.Success)
        assertTrue(vm.saveSiteRule("work", "sub.example.com", BrowserCapability.BROWSE, AiTier.ALLOW) is AiSettingsResult.Success)
        assertTrue(vm.saveSiteRule("work", "bad host", BrowserCapability.BROWSE, AiTier.ALLOW) is AiSettingsResult.Error)
        val rules = vm.siteRules("work").first()
        assertEquals(listOf("example.com", "sub.example.com"), rules.map { it.host })
        assertEquals("example.com", overriddenByNever(rules.last(), rules))
        assertTrue(vm.deleteSiteRule(rules.first()) is AiSettingsResult.Success)
        assertNull(overriddenByNever(rules.last(), vm.siteRules("work").first()))
        // #25: the rules belong to that sandbox only.
        assertTrue(vm.siteRules("default").first().isEmpty())
        assertEquals(setOf("work"), dao.allSiteRules().map { it.sandboxId }.toSet())
    }

    @Test fun `save encrypts the key and makes the first connection default`() = runBlocking {
        assertTrue(vm.save(draft) is AiSettingsResult.Success)
        val connection = dao.observeConnections().first().single()
        assertTrue(connection.isDefault)
        assertFalse(connection.encryptedKey!!.contentEquals("secret".toByteArray()))
        assertEquals("secret", keys.decrypt(connection.encryptedKey, connection.id))
        assertTrue(vm.save(draft.copy(name = "Second", makeDefault = true)) is AiSettingsResult.Success)
        assertEquals(listOf("Second"), dao.observeConnections().first().filter { it.isDefault }.map { it.name })
    }

    @Test fun `saving a key over public http needs confirmation but LAN, https and no key do not`() = runBlocking {
        val publicHttp = draft.copy(baseUrl = "http://api.example.com/v1")
        assertTrue(vm.needsInsecureKeyConfirmation(publicHttp))
        assertFalse(vm.needsInsecureKeyConfirmation(publicHttp.copy(newKey = "")))
        assertFalse(vm.needsInsecureKeyConfirmation(publicHttp.copy(baseUrl = "https://api.example.com/v1")))
        assertFalse(vm.needsInsecureKeyConfirmation(draft.copy(baseUrl = "http://192.168.1.20:1234/v1")))
        assertTrue(vm.save(draft.copy(baseUrl = "http://192.168.1.20:1234/v1")) is AiSettingsResult.Success)
        val id = dao.observeConnections().first().single().id
        val stored = publicHttp.copy(id = id, newKey = "")
        assertTrue(vm.needsInsecureKeyConfirmation(stored))
        assertFalse(vm.needsInsecureKeyConfirmation(stored.copy(removeKey = true)))
    }

    @Test fun `model discovery works before choosing a model and filters empty duplicate ids`() = runBlocking {
        assertEquals(AiSettingsResult.Success(listOf("local", "vision")), vm.listModels(draft.copy(model = "")))
        assertEquals(1, providerCalls)
    }

    @Test fun `context windows are optional positive integers`() = runBlocking {
        assertTrue(vm.save(draft.copy(contextWindow = "0")) is AiSettingsResult.Error)
        assertTrue(vm.save(draft.copy(contextWindow = "32768")) is AiSettingsResult.Success)
        assertEquals(32768, dao.observeConnections().first().single().contextWindowTokens)
    }

    @Test fun `testing reports reply time or the provider error`() = runBlocking {
        val success = vm.testConnection(draft) as AiSettingsResult.Success
        assertTrue(success.value.startsWith("Connected · replied in "))
        reply = AiEvent.Failed("The server rejected the API key")
        assertEquals(AiSettingsResult.Error("The server rejected the API key"), vm.testConnection(draft))
    }

    @Test fun `invalid URL is rejected before saving or making a request`() = runBlocking {
        val invalid = draft.copy(baseUrl = "file:///tmp/v1")
        assertTrue(vm.save(invalid) is AiSettingsResult.Error)
        assertTrue(vm.testConnection(invalid) is AiSettingsResult.Error)
        assertTrue(vm.listModels(invalid) is AiSettingsResult.Error)
        assertEquals(0, providerCalls)
        assertTrue(dao.observeConnections().first().isEmpty())
    }

    @Test fun `turning off retains data unless delete is selected`() = runBlocking {
        vm.save(draft)
        settings.setCustomInstructions("Be brief")
        val speech = SpeechSettings(input = SpeechBackend.ANDROID, output = SpeechBackend.SERVER,
            outputConnectionId = "audio", speechModel = "speech-model", androidVoice = "en-gb-x-rjs-local", speechRate = 1.25f)
        vm.setSpeech(speech)
        val reloaded = AiSettings(ApplicationProvider.getApplicationContext())
        assertEquals(speech, reloaded.speech.value)
        vm.turnOff(delete = false)
        assertFalse(settings.enabled.value)
        assertEquals(1, dao.observeConnections().first().size)
        assertEquals(0, keys.destroyed)
        assertTrue(vm.testConnection(draft) is AiSettingsResult.Error)
        assertEquals(0, providerCalls)
        settings.setEnabled(true)
        vm.turnOff(delete = true)
        assertFalse(settings.enabled.value)
        assertEquals(1, keys.destroyed)
        assertEquals("", settings.customInstructions.value)
        assertEquals(SpeechSettings(), settings.speech.value)
        assertTrue(dao.observeConnections().first().isEmpty())
    }

    @Test fun `key reset keeps connection and conversation after master key loss`() = runBlocking {
        vm.save(draft)
        val saved = dao.observeConnections().first().single()
        dao.createChat(AiChatEntity("chat", "A chat", saved.id, 1, 1))
        keys.failure = GeneralSecurityException("Sensitive implementation detail")
        val failure = vm.save(draft.copy(id = saved.id, newKey = "replacement")) as AiSettingsResult.Error
        assertTrue(failure.canResetKeys)
        assertEquals("Saved keys can no longer be read on this device. Re-enter your API keys.", failure.message)
        assertTrue(vm.resetKeys() is AiSettingsResult.Success)
        assertEquals(1, keys.destroyed)
        assertEquals("the ElevenLabs key is forgotten too", 1, otherKeysReset)
        assertNull(dao.getConnection(saved.id)?.encryptedKey)
        assertEquals(saved.id, dao.getChat("chat")?.connectionId)
    }

    @Test fun `key preference persistence failure surfaces a readable error`() = runBlocking {
        keys.failure = IllegalStateException("Sensitive implementation detail")
        val failure = vm.save(draft) as AiSettingsResult.Error
        assertFalse(failure.canResetKeys)
        assertEquals("Couldn't save or read the API key on this device.", failure.message)
        assertTrue(dao.observeConnections().first().isEmpty())
    }

    private class TestKeys : AiKeyStore {
        var destroyed = 0
        var failure: Exception? = null
        override fun encrypt(plain: String, connectionId: String): ByteArray {
            failure?.let { throw it }
            return plain.reversed().toByteArray()
        }
        override fun decrypt(cipher: ByteArray, connectionId: String) = String(cipher).reversed()
        override fun destroy() { destroyed++; failure = null }
    }

    @Test fun `connecting a provider with a key saves it with the strongest listed model`() = runBlocking {
        listed = listOf("claude-sonnet-5-5", "claude-opus-5-5")
        val result = vm.connectWithKey(CloudProvider.CLAUDE, " sk-ant-test ")
        val outcome = (result as AiSettingsResult.Success).value as ConnectOutcome.Saved
        assertEquals("claude-opus-5-5", outcome.model)
        val saved = dao.observeConnections().first().single()
        assertEquals("https://api.anthropic.com/v1", saved.baseUrl)
        assertEquals("claude-opus-5-5", saved.model)
        assertTrue(saved.canSeeImages)
        assertTrue(saved.isDefault)
        assertNotNull(saved.encryptedKey)
        assertFalse(String(saved.encryptedKey!!).contains("sk-ant-test"))
    }

    @Test fun `a key for another provider is caught before anything is saved`() = runBlocking {
        val result = vm.connectWithKey(CloudProvider.OPENAI, "sk-ant-test")
        assertTrue((result as AiSettingsResult.Error).message.contains("Claude"))
        assertTrue(dao.observeConnections().first().isEmpty())
    }

    @Test fun `no matching model hands the person the form instead of saving`() = runBlocking {
        listed = listOf("something-new")
        val outcome = (vm.connectWithKey(CloudProvider.GEMINI, "AIzaTest") as AiSettingsResult.Success).value
        val choose = outcome as ConnectOutcome.ChooseModel
        assertEquals(listOf("something-new"), choose.models)
        assertEquals(CloudProvider.GEMINI.baseUrl, choose.draft.baseUrl)
        assertTrue(dao.observeConnections().first().isEmpty())
    }
}
