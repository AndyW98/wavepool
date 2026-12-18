package app.stillwater.ai.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.GeneralSecurityException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ElevenLabsTtsTest {
    /** Reversible "encryption" that checks the associated data, like Tink does. */
    private class FakeKeys : AiKeyStore {
        var destroyed = false
        val encryptedFor = mutableListOf<String>()
        override fun encrypt(plain: String, connectionId: String): ByteArray {
            encryptedFor += connectionId
            return "$connectionId|${plain.reversed()}".toByteArray()
        }
        override fun decrypt(cipher: ByteArray, connectionId: String): String {
            if (destroyed) throw GeneralSecurityException("gone")
            val (id, body) = String(cipher).split('|', limit = 2)
            if (id != connectionId) throw GeneralSecurityException("wrong id")
            return body.reversed()
        }
        override fun destroy() { destroyed = true }
    }

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("elevenlabs_test", Context.MODE_PRIVATE)
    private val keys = FakeKeys()

    @Before fun clean() { prefs.edit().clear().commit() }

    private fun key() = ElevenLabsKey(prefs, keys)

    private fun provider(server: MockWebServer, key: ElevenLabsKey = key(), enabled: Boolean = true, played: MutableList<String> = mutableListOf()) =
        ElevenLabsTtsProvider(OkHttpClient(), key, enabled = { enabled }, play = { played += it.decodeToString() }, baseUrl = server.url("/"))

    @Test fun `the key is stored only as ciphertext bound to its own id`() {
        val key = key()
        assertFalse(key.saved.value)
        key.save("  sk_secret123  ")
        assertTrue(key.saved.value)
        assertEquals(listOf(ElevenLabsKey.KEY_ID), keys.encryptedFor)
        assertFalse(prefs.all.values.any { "sk_secret123" in it.toString() })
        assertEquals("sk_secret123", key.read())
        assertTrue(ElevenLabsKey(prefs, keys).saved.value)
        key.clear()
        assertFalse(key.saved.value)
        assertEquals(ElevenLabsKey.NO_KEY, assertThrows(AiProviderException::class.java) { key.read() }.message)
    }

    @Test fun `a blank or multi-line key is refused`() {
        assertThrows(AiProviderException::class.java) { key().save("   ") }
        assertThrows(AiProviderException::class.java) { key().save("sk one") }
        assertFalse(key().saved.value)
    }

    @Test fun `a key that can't be decrypted after a reset is forgotten`() {
        val key = key().apply { save("sk_x") }
        keys.destroy()
        val error = assertThrows(AiProviderException::class.java) { key.read() }
        assertTrue(error.message!!.contains("Enter it again"))
        assertFalse(key.saved.value)
    }

    @Test fun `speech posts each sentence with the key, voice, model and speed and plays them in order`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("one").build())
            server.enqueue(MockResponse.Builder().body("two").build())
            val played = mutableListOf<String>()
            val key = key().apply { save("sk_abc") }
            var started = 0
            provider(server, key, played = played).speak(
                flowOf("Hello there.", "How are you?"),
                SpeechSettings(output = SpeechBackend.ELEVENLABS, elevenLabsVoice = "voice1", speechRate = 2f),
                null,
            ) { started++ }
            assertEquals(listOf("one", "two"), played)
            assertEquals(1, started)
            val first = server.takeRequest()
            assertEquals("POST", first.method)
            assertEquals("/v1/text-to-speech/voice1", first.url.encodedPath)
            assertEquals(ElevenLabsTtsProvider.OUTPUT_FORMAT, first.url.queryParameter("output_format"))
            assertEquals("sk_abc", first.headers["xi-api-key"])
            val body = first.body!!.utf8()
            assertTrue(body, "\"text\":\"Hello there.\"" in body)
            assertTrue(body, "\"model_id\":\"$DEFAULT_ELEVENLABS_MODEL\"" in body)
            // 2× is beyond what ElevenLabs accepts, so it asks for its fastest speed.
            assertTrue(body, "\"speed\":1.2" in body)
            assertTrue("How are you?" in server.takeRequest().body!!.utf8())
        }
    }

    @Test fun `normal speed sends no voice settings`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("a").build())
            val p = provider(server, key().apply { save("k") })
            p.synthesize("v", "m", 1f, "Hi")
            assertFalse("voice_settings" in server.takeRequest().body!!.utf8())
        }
    }

    @Test fun `nothing is sent without a voice, a key, or with AI off`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val withVoice = SpeechSettings(output = SpeechBackend.ELEVENLABS, elevenLabsVoice = "v")
            assertThrows(AiProviderException::class.java) {
                runBlocking { provider(server, key().apply { save("k") }).speak(flowOf("Hi."), SpeechSettings(output = SpeechBackend.ELEVENLABS), null) {} }
            }
            key().clear()
            assertEquals(ElevenLabsKey.NO_KEY, assertThrows(AiProviderException::class.java) {
                runBlocking { provider(server).speak(flowOf("Hi."), withVoice, null) {} }
            }.message)
            assertThrows(AiProviderException::class.java) {
                runBlocking { provider(server, key().apply { save("k") }, enabled = false).speak(flowOf("Hi."), withVoice, null) {} }
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `voices are listed by name across pages`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(
                """{"voices":[{"voice_id":"b","name":"Zed"},{"voice_id":"a","name":"Amy"}],"has_more":true,"next_page_token":"p2"}""",
            ).build())
            server.enqueue(MockResponse.Builder().body("""{"voices":[{"voice_id":"c","name":"Mia"}],"has_more":false,"next_page_token":null}""").build())
            val voices = provider(server, key().apply { save("k") }).voices(SpeechSettings(), null)
            assertEquals(listOf("Amy", "Mia", "Zed"), voices.map { it.label })
            assertTrue(voices.none { it.offline })
            assertEquals("/v2/voices", server.takeRequest().url.encodedPath)
            assertEquals("p2", server.takeRequest().url.queryParameter("next_page_token"))
        }
    }

    @Test fun `usage reports characters used and allowed`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(
                """{"tier":"starter","character_count":1234,"character_limit":30000,"next_character_count_reset_unix":1767225600}""",
            ).build())
            assertEquals(ElevenLabsUsage(1234, 30000, 1767225600), provider(server, key().apply { save("k") }).usage())
            assertEquals("/v1/user/subscription", server.takeRequest().url.encodedPath)
        }
    }

    @Test fun `errors become short messages that never include the reply or key`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(401).body("""{"detail":{"status":"quota_exceeded","message":"secret detail"}}""").build())
            val error = assertThrows(AiProviderException::class.java) {
                runBlocking { provider(server, key().apply { save("sk_hidden") }).synthesize("v", "m", 1f, "Hi") }
            }
            assertEquals("Your ElevenLabs credits have run out for this billing period.", error.message)
        }
        assertTrue(elevenLabsError(401, """{"detail":{"status":"invalid_api_key"}}""").contains("API key"))
        assertTrue(elevenLabsError(429, "").contains("rate limiting"))
        assertTrue(elevenLabsError(422, "not json").contains("voice or model"))
        assertEquals("ElevenLabs returned an error (500).", elevenLabsError(500, "boom"))
    }

    @Test fun `speed is kept within ElevenLabs' range`() {
        assertEquals(0.7f, elevenLabsSpeed(0.5f))
        assertEquals(1f, elevenLabsSpeed(1f))
        assertEquals(1.2f, elevenLabsSpeed(2f))
        assertEquals(1f, elevenLabsSpeed(Float.NaN))
    }

    @Test fun `an on-device-only chat refuses ElevenLabs before anything is sent`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val speech = AiSpeech(context, OkHttpClient(), keys, extraTts = listOf(provider(server, key().apply { save("k") })))
            val settings = SpeechSettings(output = SpeechBackend.ELEVENLABS, elevenLabsVoice = "v")
            assertThrows(AiProviderException::class.java) {
                runBlocking { speech.speak("Hello.", settings, null, onDeviceOnly = true) }
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `ElevenLabs only speaks`() {
        assertFalse(SpeechBackend.ELEVENLABS.listens)
        assertTrue(SpeechBackend.ELEVENLABS.speaks)
    }
}
