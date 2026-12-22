package app.stillwater.ai.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TtsProviderTest {
    private val keys = object : AiKeyStore {
        override fun encrypt(plain: String, connectionId: String): ByteArray = error("Unused")
        override fun decrypt(cipher: ByteArray, connectionId: String): String = error("Unused")
        override fun destroy() = Unit
    }
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun connection(url: String = "http://localhost/v1", type: AiProviderType = AiProviderType.OPENAI_COMPATIBLE) =
        AiConnectionEntity("audio", "Audio", type, url, "unused", null, isDefault = false, createdAt = 1)

    private class FakeEngine(val spoken: MutableList<Triple<String, String, Float>>) : TextToSpeechEngine {
        override fun stop() = Unit
        override fun voices() = listOf("am_adam", "af_heart", "bf_emma")
        override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
            spoken += Triple(text, voice, speed)
            return floatArrayOf(0.1f)
        }
        override fun close() = Unit
    }

    @Test fun `every speaking backend has a provider and Off has none`() {
        val elevenLabs = ElevenLabsTtsProvider(
            OkHttpClient(), ElevenLabsKey(context.getSharedPreferences("test_elevenlabs", Context.MODE_PRIVATE), keys),
            enabled = { true }, play = {},
        )
        val speech = AiSpeech(
            context, OkHttpClient(), keys, readOnDevice = OnDeviceReadAloud(open = { FakeEngine(mutableListOf()) }, play = {}),
            extraTts = listOf(elevenLabs),
        )
        SpeechBackend.entries.filter { it.speaks && it != SpeechBackend.OFF }.forEach { assertNotNull(it.name, speech.tts[it]) }
        assertFalse(speech.tts[SpeechBackend.ELEVENLABS]!!.onDevice)
        assertNull(speech.tts[SpeechBackend.OFF])
        assertTrue(speech.tts[SpeechBackend.ON_DEVICE]!!.onDevice)
        assertFalse(speech.tts[SpeechBackend.ANDROID]!!.onDevice)
        assertFalse(speech.tts[SpeechBackend.SERVER]!!.onDevice)
        assertFalse(speech.tts[SpeechBackend.SERVER]!!.listsVoices)
    }

    @Test fun `a backend can have only one provider`() {
        val provider = OnDeviceTtsProvider(OnDeviceReadAloud(open = { FakeEngine(mutableListOf()) }, play = {}))
        assertThrows(IllegalArgumentException::class.java) { TtsProviders(listOf(provider, provider)) }
    }

    @Test fun `the registry finds the provider for a backend`() = runBlocking {
        val heard = mutableListOf<String>()
        val extra = object : TtsProvider {
            override val backend = SpeechBackend.SERVER
            override val onDevice = false
            override fun selectedVoice(settings: SpeechSettings) = settings.voice
            override fun withVoice(settings: SpeechSettings, voice: String?) = settings.copy(voice = voice.orEmpty())
            override suspend fun voices(settings: SpeechSettings, connection: AiConnectionEntity?) = listOf(TtsVoice("v", "Voice"))
            override suspend fun speak(chunks: Flow<String>, settings: SpeechSettings, connection: AiConnectionEntity?, onPlaying: () -> Unit) {
                chunks.collect { heard += it }
            }
        }
        // The built-in server provider would clash, so check the registry's lookup directly.
        val registry = TtsProviders(listOf(extra))
        registry[SpeechBackend.SERVER]!!.speak(flowOf("Hello there."), SpeechSettings(), null) {}
        assertEquals(listOf("Hello there."), heard)
    }

    @Test fun `on-device speech uses the chosen voice and speaking speed`() = runBlocking {
        val spoken = mutableListOf<Triple<String, String, Float>>()
        val speech = AiSpeech(context, OkHttpClient(), keys, readOnDevice = OnDeviceReadAloud(open = { FakeEngine(spoken) }, play = {}))
        speech.speak("One. Two.", SpeechSettings(output = SpeechBackend.ON_DEVICE, onDeviceVoice = "bf_emma", speechRate = 1.5f), null)
        assertEquals(listOf(Triple("One.", "bf_emma", 1.5f), Triple("Two.", "bf_emma", 1.5f)), spoken)
        val voices = speech.voices(SpeechBackend.ON_DEVICE, SpeechSettings(), null)
        assertEquals(listOf("af_heart", "am_adam", "bf_emma"), voices.map { it.id })
        assertEquals("Emma · British English, female", voices.last().label)
    }

    @Test fun `server speech sends model voice and speed and plays each sentence in order`() = runBlocking {
        val sent = mutableListOf<List<Any>>()
        val played = mutableListOf<String>()
        val provider = ServerTtsProvider(
            synthesize = { _, model, voice, speed, text -> sent += listOf(model, voice, speed, text); text.encodeToByteArray() },
            play = { played += it.decodeToString() },
        )
        var started = 0
        provider.speak(flowOf("First.", "Second."), SpeechSettings(speechModel = "tts", voice = "nova", speechRate = 3f), connection()) { started++ }
        assertEquals(listOf(listOf("tts", "nova", 2f, "First."), listOf("tts", "nova", 2f, "Second.")), sent)
        assertEquals(listOf("First.", "Second."), played)
        assertEquals(1, started)
        val noConnection = assertThrows(AiProviderException::class.java) {
            runBlocking { provider.speak(flowOf("Hi."), SpeechSettings(), connection(type = AiProviderType.ON_DEVICE)) {} }
        }
        assertTrue(noConnection.message!!.contains("OpenAI-compatible"))
    }

    @Test fun `server speed is only sent when it isn't normal`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("a").build())
            server.enqueue(MockResponse.Builder().body("b").build())
            val speech = AiSpeech(context, OkHttpClient(), keys)
            speech.synthesize(connection(server.url("/v1").toString()), "m", "v", "Hi")
            speech.synthesize(connection(server.url("/v1").toString()), "m", "v", "Hi", speed = 1.25f)
            assertFalse("speed" in server.takeRequest().body!!.utf8())
            assertTrue("\"speed\":1.25" in server.takeRequest().body!!.utf8())
        }
    }

    @Test fun `providers read and write their own voice setting`() {
        val speech = AiSpeech(context, OkHttpClient(), keys, readOnDevice = OnDeviceReadAloud(open = { FakeEngine(mutableListOf()) }, play = {}))
        val base = SpeechSettings()
        val android = speech.tts[SpeechBackend.ANDROID]!!
        assertNull(android.selectedVoice(base))
        assertEquals("en-gb-x-a", android.selectedVoice(android.withVoice(base, "en-gb-x-a")))
        val kokoro = speech.tts[SpeechBackend.ON_DEVICE]!!
        assertEquals("am_adam", kokoro.selectedVoice(kokoro.withVoice(base, "am_adam")))
        assertEquals(DEFAULT_KOKORO_VOICE, kokoro.selectedVoice(kokoro.withVoice(base, null)))
        val server = speech.tts[SpeechBackend.SERVER]!!
        assertEquals("nova", server.withVoice(base, "nova").voice)
        // Each provider's voice is kept separately.
        assertEquals(base.voice, android.withVoice(base, "x").voice)
    }

    @Test fun `Android voices put the phone's language and offline voices first and hide uninstalled ones`() {
        fun voice(name: String, tag: String, network: Boolean = false, installed: Boolean = true, quality: Int = 300) =
            AndroidVoiceInfo(name, Locale.forLanguageTag(tag), network, installed, quality)
        val choices = androidVoiceChoices(
            listOf(
                voice("fr-1", "fr-FR"),
                voice("en-us-online", "en-US", network = true, quality = 500),
                voice("en-us-low", "en-US", quality = 200),
                voice("en-us-high", "en-US", quality = 400),
                voice("en-us-missing", "en-US", installed = false),
                voice("en-gb", "en-GB"),
            ),
            preferred = Locale.US,
        )
        assertEquals(listOf("en-gb", "en-us-high", "en-us-low", "en-us-online", "fr-1"), choices.map { it.name })
        assertTrue(choices.first { it.name == "en-us-online" }.label.endsWith("· online"))
    }

    @Test fun `a saved voice that no longer exists falls back to the engine default`() {
        val names = listOf("a", "b")
        assertEquals("b", pickVoice(names, "b") { it })
        assertNull(pickVoice(names, "gone") { it })
        assertNull(pickVoice(names, null) { it })
    }

    @Test fun `speaking speed stays within what every provider accepts`() {
        assertEquals(1f, clampSpeechRate(Float.NaN))
        assertEquals(0.5f, clampSpeechRate(0.1f))
        assertEquals(2f, clampSpeechRate(9f))
        assertEquals(1.25f, clampSpeechRate(1.25f))
        assertTrue(1f in SPEECH_RATES)
    }
}
