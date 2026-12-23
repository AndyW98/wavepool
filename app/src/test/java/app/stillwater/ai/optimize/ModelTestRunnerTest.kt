package app.stillwater.ai.optimize

import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.LocalTextEngine
import app.stillwater.ai.speech.SpeechToText
import app.stillwater.ai.speech.TextToSpeechEngine
import app.stillwater.ai.speech.TranscriptSegment
import app.stillwater.ai.speech.asr.BenchmarkClip
import app.stillwater.isolation.MvsepStems
import app.stillwater.isolation.StemModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

class ModelTestRunnerTest {
    private val clock = AtomicLong()
    private var peak = 1_000L

    /** What each sentence takes, in the order they are made. */
    private var sentenceMs: (Int) -> Long = { 100 }
    private val events = mutableListOf<String>()
    private var hear: (FloatArray) -> String = { "" }
    private var reply: (String) -> List<String> = { listOf("Hi") }
    private var voiceFails = false

    private val engines = object : TestEngines {
        override fun chat(file: File, threads: Int?) = object : LocalTextEngine {
            override fun load() { clock.addAndGet(3_000) }
            override fun reset() = Unit
            override fun generate(request: AiRequest, emit: (AiEvent) -> Unit) {
                clock.addAndGet(400)
                reply(request.messages.last().text).forEach { emit(AiEvent.Text(it)); clock.addAndGet(100) }
            }
            override fun stop() = Unit
            override fun close() { synchronized(events) { events += "chat closed" } }
        }

        override fun speech(file: File, threads: Int?): SpeechToText {
            clock.addAndGet(50)
            if (file.name == "listener") { peak = 9_000; events += "listener opened" }
            return object : SpeechToText {
                override fun transcribe(pcm16kMono: FloatArray, language: String?, prompt: String?): List<TranscriptSegment> {
                    clock.addAndGet(200)
                    return listOf(TranscriptSegment(0, 1, hear(pcm16kMono)))
                }
                override fun cancel() = Unit
                override fun close() = Unit
            }
        }

        override fun voice(model: UseCase, file: File, threads: Int?): TextToSpeechEngine {
            if (voiceFails) throw IOException("Couldn't load the voice.")
            return object : TextToSpeechEngine {
                var made = 0
                override val sampleRate = 16_000
                override fun stop() = Unit
                override fun voices() = listOf("alba")
                override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
                    clock.addAndGet(sentenceMs(made++))
                    // Half a second of silence, then one second of sound.
                    return FloatArray(8_000) + FloatArray(16_000) { if (it % 2 == 0) 0.5f else -0.5f }
                }
                override fun close() { synchronized(events) { events += "voice closed" } }
            }
        }

        override fun stems(file: File, threads: Int?, stem: Int) = object : StemModel {
            override fun stemCount() = MvsepStems.names.size
            override fun sampleRate() = 44_100
            override fun separate(stereoInterleaved: FloatArray, stem: Int): FloatArray {
                clock.addAndGet(30_000)
                return stereoInterleaved
            }
            override fun cancel() = Unit
            override fun close() = Unit
        }
    }

    // Each clip's first sample says which one it is.
    private val clips = SpeechClips {
        (1..12).map { n -> BenchmarkClip("$n.wav", FloatArray(16_000 * n) { n / 100f }, "alpha beta gamma number$n") }
    }

    private fun run(vararg jobs: TestJob, together: Boolean = false) =
        ModelTestRunner(engines, clips, { peak }, clock::get).run(TestCommand(jobs.toList(), together))

    private fun measured(result: ModelTestResult) = (result as? ModelTestResult.Measured ?: error("$result")).metrics
    private val voiceJob = TestJob(OptimizerJob.READ_ALOUD, "voice", voice = UseCase.VOICE_POCKET, listener = "listener")

    @Test fun `a voice is scored on its middle and slowest of five runs, warm and without silence`() {
        // One unmeasured sentence, then five runs of three; the third run is slow.
        sentenceMs = { made -> if (made == 0) 9_000 else if ((made - 1) / 3 == 2) 700 else 100 }
        hear = { VOICE_TEST_TEXT }
        val m = measured(run(voiceJob).single())
        assertEquals(600L, m.waitMs) // 100 ms of work and 500 ms of silence before the first sound
        assertEquals(1_200L, m.worstWaitMs)
        assertEquals(300L, m.totalMs)
        assertEquals(0.1, m.realTimeFactor!!, 0.001) // 300 ms for 3 s of sound
    }

    @Test fun `every sentence is checked in every run, after the voice is closed so its memory isn't blurred`() {
        var heard = 0
        val sentences = listOf(
            "Your bus leaves at 7:45, so there's time for coffee.", "Shall I read you the news first?",
            "Tomorrow looks dry, with a light wind in the afternoon.",
        )
        hear = { sentences[heard++ % 3] }
        val good = measured(run(voiceJob).single())
        assertEquals(true, good.spokenInFull)
        assertEquals(15, heard)
        assertEquals(1_000L, good.peakMemoryBytes)
        assertEquals(listOf("voice closed", "listener opened"), events)

        heard = 0
        hear = { sentences[heard++ % 3].let { if (heard == 14) "Shall I read" else it } }
        assertEquals(false, measured(run(voiceJob).single()).spokenInFull)
        assertNull(measured(run(voiceJob.copy(listener = null)).single()).spokenInFull)
        hear = { throw IOException("The listener broke.") } // says nothing about the voice
        assertNull(measured(run(voiceJob).single()).spokenInFull)
    }

    @Test fun `a quick voice test makes one run and doesn't listen`() {
        var made = 0
        sentenceMs = { made++; 100 }
        val m = measured(run(voiceJob.copy(quick = true)).single())
        assertEquals(4, made)
        assertEquals(300L, m.totalMs)
        assertNull(m.spokenInFull)
    }

    @Test fun `speaking to the assistant loads the model each time and counts wrong words over ten clips`() {
        hear = { pcm -> "alpha beta gamma " + (pcm[0] * 100 + 0.5f).toInt().let { if (it == 3) "wrong" else "number$it" } }
        val m = measured(run(TestJob(OptimizerJob.SPEAK_TO_ASSISTANT, "whisper")).single())
        assertEquals(250L, m.waitMs)
        assertEquals(2_500L, m.totalMs)
        assertEquals(1.0 / 40, m.wordErrorRate!!, 0.0001)
    }

    @Test fun `a recording is transcribed in half minutes and scored as a whole`() {
        // 78 seconds: 30 + 30 + 18.
        var piece = 0
        val words = (1..12).joinToString(" ") { "alpha beta gamma number$it" }.split(" ").chunked(16).map { it.joinToString(" ") }
        hear = { words[piece++] }
        val m = measured(run(TestJob(OptimizerJob.TRANSCRIBE_RECORDINGS, "whisper")).single())
        assertEquals(3, piece)
        assertEquals(600L, m.totalMs)
        assertEquals(600 / 78_000.0, m.realTimeFactor!!, 0.0001)
        assertEquals(0.0, m.wordErrorRate!!, 0.0)
        assertNull(m.waitMs)
    }

    @Test fun `chat is scored on questions, tool tasks and speed`() {
        reply = { prompt ->
            when {
                "7 plus 5" in prompt -> listOf("It is ", "12")
                "planet" in prompt -> listOf("Mars")
                "bicycle" in prompt -> List(11) { "word " }
                else -> listOf("7 cold green")
            }
        }
        val m = measured(run(TestJob(OptimizerJob.CHAT, "chat")).single())
        assertEquals(4, m.answersCorrect)
        assertEquals(5, m.answersTotal)
        assertEquals(13, m.tasksTotal)
        assertEquals(2, m.tasksCorrect) // no tools were offered here, so only the two that need none
        assertEquals(400L, m.waitMs)
        assertEquals(10.0, m.tokensPerSecond!!, 0.001)
    }

    @Test fun `part isolation times one window, which moves a song on by 20 seconds`() {
        val m = measured(run(TestJob(OptimizerJob.ISOLATE_PART, File.createTempFile("stems", ".gguf").apply { deleteOnExit() }.path)).single())
        assertEquals(30_000L, m.totalMs)
        assertEquals(1.5, m.realTimeFactor!!, 0.0001)
    }

    @Test fun `an engine's error is the reason it failed`() {
        voiceFails = true
        assertEquals(ModelTestResult.Failed("Couldn't load the voice."), run(voiceJob).single())
        assertEquals(ModelTestResult.Failed("The app can't run this voice."), run(voiceJob.copy(voice = null)).single())
        sentenceMs = { throw OutOfMemoryError() }
        voiceFails = false
        assertEquals(ModelTestResult.Failed("It ran out of memory."), run(voiceJob).single())
    }

    @Test fun `together every model does its rounds and one that fails doesn't hold up the others`() {
        hear = { "x" }
        val jobs = arrayOf(TestJob(OptimizerJob.SPEAK_TO_ASSISTANT, "whisper"), TestJob(OptimizerJob.CHAT, "chat"), voiceJob.copy(listener = null))
        val all = run(*jobs, together = true).map(::measured)
        assertTrue(all.all { it.waitMs != null && it.peakMemoryBytes == 1_000L })
        assertTrue(events.containsAll(listOf("chat closed", "voice closed")))

        voiceFails = true
        val (speech, chat, voice) = run(*jobs, together = true)
        assertTrue(speech is ModelTestResult.Measured && chat is ModelTestResult.Measured)
        assertEquals(ModelTestResult.Failed("Couldn't load the voice."), voice)

        voiceFails = false
        sentenceMs = { made -> if (made == 5) throw IOException("Broke down.") else 100 }
        assertEquals(ModelTestResult.Failed("Broke down."), run(*jobs, together = true).last())
    }
}
