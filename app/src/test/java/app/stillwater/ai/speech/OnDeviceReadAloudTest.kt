package app.stillwater.ai.speech

import org.junit.Assert.assertTrue
import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.JobPriority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class OnDeviceReadAloudTest {
    @Test fun `reading holds a voice lease and synthesizes on the voice threads`() = runTest {
        val scheduler = OnDeviceScheduler(OnDeviceScheduler.voiceThreads({}, threads = 1))
        val seen = mutableListOf<String>()
        val reader = OnDeviceReadAloud(
            open = {
                object : TextToSpeechEngine {
                    override fun stop() = Unit
                    override fun voices() = listOf("af_heart")
                    override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
                        seen += "${Thread.currentThread().name.substringBefore('-')} ${scheduler.active.value[JobPriority.VOICE]}"
                        return floatArrayOf(0.5f)
                    }
                    override fun close() = Unit
                }
            },
            play = { seen += "play ${scheduler.active.value[JobPriority.VOICE]}" },
            scheduler = scheduler,
        )
        reader.speak("Hello there.", "af_heart")
        assertEquals(listOf("voice 1", "play 1"), seen)
        assertTrue(scheduler.active.value.isEmpty())
    }

    @Test fun `local speech plays each sentence before synthesizing the next one`() = runTest {
        val activity = mutableListOf<String>()
        val reader = OnDeviceReadAloud(
            open = {
                object : TextToSpeechEngine {
                    override fun stop() = Unit
                    override fun voices() = listOf("af_heart", "am_adam")
                    override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
                        activity += "$voice: $text"
                        return floatArrayOf(0.5f)
                    }
                    override fun close() { activity += "close" }
                }
            },
            play = { activity += "play" },
        )

        reader.speak("First sentence. Second sentence!", "am_adam")

        assertEquals(listOf("am_adam: First sentence.", "play", "am_adam: Second sentence!", "play", "close"), activity)
    }

    @Test fun `stopping playback closes the engine and never synthesizes the remaining sentences`() = runTest {
        val heard = CompletableDeferred<Unit>()
        val spoken = mutableListOf<String>()
        val reader = OnDeviceReadAloud(
            open = {
                object : TextToSpeechEngine {
                    override fun stop() = Unit
                    override fun voices() = listOf("af_heart")
                    override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
                        spoken += text
                        return floatArrayOf(0.5f)
                    }
                    override fun close() { spoken += "close" }
                }
            },
            play = { heard.complete(Unit); awaitCancellation() },
        )
        val job = launch { reader.speak("First sentence. Second sentence.", "unavailable") }
        heard.await()
        job.cancelAndJoin()

        assertEquals(listOf("First sentence.", "close"), spoken)
    }
}
