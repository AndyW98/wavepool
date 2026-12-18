package app.stillwater.ai.speech

import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.JobPriority
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.models.ModelNotReadyException
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.models.setUpFirstMessage
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnDeviceSpeechTest {

    private class FakeEngine(private val segments: List<TranscriptSegment> = emptyList()) : SpeechToText {
        var input: FloatArray? = null
        var closed = 0
        val cancelled = CountDownLatch(1)
        var block = false
        val entered = CompletableDeferred<Unit>()
        override fun transcribe(pcm16kMono: FloatArray, language: String?, prompt: String?): List<TranscriptSegment> {
            input = pcm16kMono
            entered.complete(Unit)
            if (block) {
                cancelled.await(10, TimeUnit.SECONDS)
                throw TranscriptionCancelledException()
            }
            return segments
        }
        override fun cancel() = cancelled.countDown()
        override fun close() { closed++ }
    }

    @Test fun `a recorded WAV becomes floats in -1 to 1`() {
        val wav = encodeSpeechWav(shortArrayOf(0, 16384, -32768, 32767), 4)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f, 32767 / 32768f), wavToFloats(wav), 0f)
        assertArrayEquals(floatArrayOf(0.5f), wavToFloats(byteArrayOf(0x00, 0x40)), 0f) // headerless PCM
    }

    @Test fun `segments join into one line`() {
        val segments = listOf(TranscriptSegment(0, 1000, " Hello there. "), TranscriptSegment(1000, 2000, "\nHow are  you?"))
        assertEquals("Hello there. How are you?", joinSegments(segments))
        assertEquals("", joinSegments(emptyList()))
    }

    @Test fun `on this device the question is transcribed with the chat model and the engine is freed`() = runBlocking {
        val engine = FakeEngine(listOf(TranscriptSegment(0, 900, " Play the next song.")))
        var asked: UseCase? = null
        val speech = OnDeviceSpeech { asked = it; engine }
        val text = speech.transcribeWav(encodeSpeechWav(ShortArray(1600), 1600))
        assertEquals("Play the next song.", text)
        assertEquals(UseCase.SPEAK_TO_ASSISTANT, asked)
        assertEquals(1600, engine.input!!.size)
        assertEquals(1, engine.closed)
    }

    @Test fun `recognition holds a voice lease on the voice threads`() = runBlocking {
        val scheduler = OnDeviceScheduler(OnDeviceScheduler.voiceThreads({}, threads = 1))
        var yielding = false
        var thread = ""
        val inner = FakeEngine(listOf(TranscriptSegment(0, 900, " Hi.")))
        val engine = object : SpeechToText by inner {
            override fun transcribe(pcm16kMono: FloatArray, language: String?, prompt: String?): List<TranscriptSegment> {
                yielding = scheduler.active.value.containsKey(JobPriority.VOICE)
                thread = Thread.currentThread().name
                return inner.transcribe(pcm16kMono, language, prompt)
            }
        }
        assertEquals("Hi.", OnDeviceSpeech(scheduler) { engine }.transcribeWav(encodeSpeechWav(ShortArray(160), 160)))
        assertTrue(yielding)
        assertTrue(thread.startsWith("voice-"))
        assertTrue(scheduler.active.value.isEmpty())
    }

    @Test fun `without the model the error points to Settings, AI`() = runBlocking {
        val container = ApplicationProvider.getApplicationContext<StillwaterApp>().container
        container.modelStore.delete(UseCase.SPEAK_TO_ASSISTANT)
        try {
            OnDeviceSpeech(engines = container.speechEngines).transcribeWav(encodeSpeechWav(ShortArray(160), 160))
            fail("expected an error")
        } catch (e: AiProviderException) {
            assertEquals("Set up Speak to the assistant in Settings → AI first", e.message)
        }
        val missing = OnDeviceSpeech { throw ModelNotReadyException(setUpFirstMessage(it)) }
        try {
            missing.transcribeWav(ByteArray(0))
            fail("expected an error")
        } catch (e: AiProviderException) {
            assertTrue(e.message!!.contains("Settings → AI"))
        }
    }

    @Test fun `cancelling the question cancels the engine`() = runBlocking {
        val engine = FakeEngine().apply { block = true }
        val job = launch(Dispatchers.Default) { OnDeviceSpeech { engine }.transcribeWav(encodeSpeechWav(ShortArray(160), 160)) }
        withTimeout(10_000) { engine.entered.await() }
        job.cancel()
        withTimeout(10_000) { job.join() }
        assertEquals(0L, engine.cancelled.count)
        assertEquals(1, engine.closed)
    }

    @Test fun `cancelling while opening the engine closes it without recognising audio`() = runBlocking {
        val opening = CompletableDeferred<Unit>()
        val finishOpen = CountDownLatch(1)
        val engine = FakeEngine()
        val speech = OnDeviceSpeech {
            opening.complete(Unit)
            check(finishOpen.await(10, TimeUnit.SECONDS))
            engine
        }
        val job = launch { speech.transcribeWav(encodeSpeechWav(ShortArray(160), 160)) }
        try {
            withTimeout(10_000) { opening.await() }
            job.cancel()
        } finally {
            finishOpen.countDown()
        }
        withTimeout(10_000) { job.join() }
        assertEquals(1, engine.closed)
        assertFalse(engine.entered.isCompleted)
    }

    @Test fun `on this device listens and routes output to local synthesis`() = runBlocking {
        assertTrue(SpeechBackend.ON_DEVICE.listens)
        assertTrue(SpeechBackend.ON_DEVICE.speaks)
        assertEquals("On this device", SpeechBackend.ON_DEVICE.label)
        assertEquals(120_000L, listenTimeoutMs(SpeechSettings(input = SpeechBackend.ON_DEVICE)))
        assertEquals(35_000L, listenTimeoutMs(SpeechSettings(input = SpeechBackend.SERVER)))
        val read = mutableListOf<Pair<String, String>>()
        val speech = AiSpeech(ApplicationProvider.getApplicationContext<Context>(), OkHttpClient(), object : AiKeyStore {
            override fun encrypt(plain: String, connectionId: String): ByteArray = error("Unused")
            override fun decrypt(cipher: ByteArray, connectionId: String): String = error("Unused")
            override fun destroy() = Unit
        }, readOnDevice = OnDeviceReadAloud(
            open = {
                object : TextToSpeechEngine {
                    override fun stop() = Unit
                    override fun voices() = listOf("af_heart", "am_adam")
                    override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
                        read += text to voice
                        return floatArrayOf(0.1f)
                    }
                    override fun close() = Unit
                }
            },
            play = {},
        ))
        speech.speak("**Hello** there. Bye", SpeechSettings(output = SpeechBackend.ON_DEVICE, onDeviceVoice = "am_adam"), null)
        assertEquals(listOf("Hello there." to "am_adam", "Bye." to "am_adam"), read)
    }
}
