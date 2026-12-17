package app.stillwater.ai.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiSpeechTest {
    private fun service() = AiSpeech(ApplicationProvider.getApplicationContext<Context>(), OkHttpClient(), object : AiKeyStore {
        override fun encrypt(plain: String, connectionId: String): ByteArray = error("Unused")
        override fun decrypt(cipher: ByteArray, connectionId: String): String = "test-key"
        override fun destroy() = Unit
    })

    private fun endpoint(server: MockWebServer, key: ByteArray? = null) = AiConnectionEntity(
        "audio", "Audio", AiProviderType.OPENAI_COMPATIBLE, server.url("/v1").toString(), "unused", key,
        isDefault = false, createdAt = 1,
    )

    @Test fun `transcription posts multipart WAV and its configured model`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("""{"text":"Hello"}""").build())
            val text = service().transcribe(endpoint(server, byteArrayOf(1)), "speech-in", byteArrayOf(2, 3))
            assertEquals("Hello", text)
            val request = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", request.url.encodedPath)
            assertEquals("Bearer test-key", request.headers["Authorization"])
            assertTrue(request.body!!.utf8().contains("speech-in"))
        }
    }

    @Test fun `speech sends the configured model and voice and returns audio bytes`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("audio").build())
            val audio = service().synthesize(endpoint(server), "speech-out", "voice-1", "Hello")
            assertArrayEquals("audio".encodeToByteArray(), audio)
            val request = server.takeRequest()
            assertEquals("/v1/audio/speech", request.url.encodedPath)
            assertNull(request.headers["Authorization"])
            val body = request.body!!.utf8()
            listOf("speech-out", "voice-1", "Hello").forEach { assertTrue(it in body) }
        }
    }

    @Test fun `an on-device-only chat never reaches the audio server`() {
        MockWebServer().use { server ->
            server.start()
            val settings = SpeechSettings(input = SpeechBackend.SERVER, output = SpeechBackend.SERVER)
            val speaking = assertThrows(AiProviderException::class.java) {
                runBlocking { service().speak("Hello", settings, endpoint(server), onDeviceOnly = true) }
            }
            assertTrue(speaking.message!!.contains("On this device"))
            assertThrows(AiProviderException::class.java) {
                runBlocking { service().listen(settings, endpoint(server), onDeviceOnly = true) }
            }
            val android = SpeechSettings(input = SpeechBackend.ANDROID, output = SpeechBackend.ANDROID)
            assertThrows(AiProviderException::class.java) {
                runBlocking { service().speak("Hello", android, null, onDeviceOnly = true) }
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `server errors never surface the response body`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(401).body("private response").build())
            val error = assertThrows(AiProviderException::class.java) {
                runBlocking { service().synthesize(endpoint(server), "model", "voice", "Hello") }
            }
            assertEquals("The audio server returned an error (401).", error.message)
        }
    }
}
