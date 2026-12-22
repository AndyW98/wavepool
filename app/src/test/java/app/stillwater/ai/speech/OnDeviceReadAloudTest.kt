package app.stillwater.ai.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import app.stillwater.ai.models.DeviceSample
import app.stillwater.ai.models.UseCase
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.JobPriority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
        reader.releaseNow()

        assertEquals(listOf("am_adam: First sentence.", "play", "am_adam: Second sentence!", "play", "close"), activity)
    }

    @Test fun `stopping playback keeps the engine and never synthesizes the remaining sentences`() = runTest {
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

        assertEquals(listOf("First sentence."), spoken)
        assertTrue(reader.releaseNow())
        assertEquals(listOf("First sentence.", "close"), spoken)
    }

    /** Logs each load and close by number. [files] and [onSynthesize] stand in for the model store and the engine. */
    private class Warm(
        scope: TestScope,
        scheduler: OnDeviceScheduler = OnDeviceScheduler(StandardTestDispatcher(scope.testScheduler)),
    ) {
        val log = mutableListOf<String>()
        var files = "a"
        var onSynthesize: (String) -> Unit = {}
        var onPlay: suspend () -> Unit = {}
        private var opened = 0
        val reader = OnDeviceReadAloud(
            open = { model ->
                val n = ++opened
                log += "load $n ${model.id}"
                object : TextToSpeechEngine {
                    override fun stop() { log += "stop $n" }
                    override fun voices() = listOf("af_heart", "Bella")
                    override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
                        onSynthesize(text)
                        return floatArrayOf(0.5f)
                    }
                    override fun close() { log += "close $n" }
                }
            },
            play = { onPlay() },
            files = { files.ifEmpty { throw IOException("Set it up first") } },
            scheduler = scheduler,
            scope = scope.backgroundScope,
            graceMs = 1_000,
            io = StandardTestDispatcher(scope.testScheduler),
        )

        suspend fun read(voice: String = "af_heart") = reader.speak("Hello.", voice)
    }

    private val kokoro = UseCase.READ_ALOUD.id
    private val kitten = UseCase.VOICE_KITTEN_NANO.id

    @Test fun `a second read within the grace period reuses the engine, which is freed after it`() = runTest {
        val warm = Warm(this)
        warm.read()
        advanceTimeBy(900)
        warm.read()
        advanceTimeBy(900) // the first read's timer would have fired by now
        assertEquals(listOf("load 1 $kokoro"), warm.log)
        advanceTimeBy(101)
        assertEquals(listOf("load 1 $kokoro", "close 1"), warm.log)
        warm.read()
        assertEquals("load 2 $kokoro", warm.log.last())
    }

    @Test fun `another model or changed files close the kept engine first`() = runTest {
        val warm = Warm(this)
        warm.read()
        warm.read("voice-kitten-nano/Bella")
        warm.files = "b"
        warm.read("voice-kitten-nano/Bella")
        assertEquals(listOf("load 1 $kokoro", "close 1", "load 2 $kitten", "close 2", "load 3 $kitten"), warm.log)
    }

    @Test fun `a model that can no longer be used frees its engine and fails the read`() = runTest {
        val warm = Warm(this)
        warm.read()
        warm.files = ""
        assertEquals("Set it up first", runCatching { warm.read() }.exceptionOrNull()?.message)
        assertEquals(listOf("load 1 $kokoro", "close 1"), warm.log)
    }

    @Test fun `releasing frees an idle engine at once, and only the model asked for`() = runTest {
        val warm = Warm(this)
        assertFalse(warm.reader.releaseNow())
        warm.read()
        assertFalse(warm.reader.releaseNow(UseCase.VOICE_PIPER))
        assertTrue(warm.reader.releaseNow(UseCase.READ_ALOUD))
        assertEquals(listOf("load 1 $kokoro", "close 1"), warm.log)
    }

    @Test fun `releasing during a read lets it finish and then frees the engine`() = runTest {
        val warm = Warm(this)
        val playing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        warm.onPlay = { playing.complete(Unit); finish.await() }
        val job = launch { warm.read() }
        playing.await()
        assertFalse(warm.reader.releaseNow())
        assertEquals(listOf("load 1 $kokoro"), warm.log)
        finish.complete(Unit)
        job.join()
        assertEquals(listOf("load 1 $kokoro", "close 1"), warm.log)
    }

    @Test fun `an engine stopped while synthesizing is closed, not reused`() = runTest {
        val warm = Warm(this, OnDeviceScheduler()) // real threads: it is stopped while it works
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        warm.onSynthesize = { started.countDown(); stopped.await(5, TimeUnit.SECONDS) }
        val job = launch { warm.read() }
        runCurrent()
        // Synthesis runs on the voice threads, outside virtual time.
        while (started.count > 0) { Thread.sleep(1); runCurrent() }
        job.cancel()
        runCurrent()
        stopped.countDown()
        job.join()
        assertEquals(listOf("load 1 $kokoro", "stop 1", "close 1"), warm.log)
    }

    @Test fun `an engine that failed to synthesize is closed, not reused`() = runTest {
        val warm = Warm(this)
        warm.onSynthesize = { throw IOException("Broken") }
        assertEquals("Broken", runCatching { warm.read() }.exceptionOrNull()?.message)
        assertEquals(listOf("load 1 $kokoro", "close 1"), warm.log)
    }

    @Test fun `measuring loads afresh and closes its own engine`() = runTest {
        val warm = Warm(this)
        warm.read()
        warm.reader.measure(OnDeviceVoice(UseCase.READ_ALOUD, "af_heart"), { DeviceSample(0, 0, 0, null, null, null) }, { 0 }, 10_000_000)
        assertEquals(listOf("load 1 $kokoro", "close 1", "load 2 $kokoro", "close 2"), warm.log)
    }
}
