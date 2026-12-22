package app.stillwater.ai.speech

import app.stillwater.ai.models.DeviceProbe
import app.stillwater.ai.models.DeviceSample
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OnDeviceVoicesTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Engine(private val voices: List<String>, override val sampleRate: Int, val log: MutableList<String>) : TextToSpeechEngine {
        override fun stop() = Unit
        override fun voices() = voices
        override fun synthesize(text: String, voice: String, speed: Float): FloatArray { log += "$voice: $text"; return FloatArray(sampleRate) }
        override fun close() { log += "close" }
    }

    @Test fun `a voice's key names its model, and Kokoro's stay plain ids`() {
        for (model in OnDeviceVoices.all) assertEquals(model.default, OnDeviceVoice.parse(model.default.key))
        assertEquals("af_heart", OnDeviceVoices.of(UseCase.READ_ALOUD).default.key)
        assertEquals("voice-piper/kristin", OnDeviceVoices.of(UseCase.VOICE_PIPER).default.key)
        assertEquals(OnDeviceVoice(UseCase.READ_ALOUD, "unknown/voice"), OnDeviceVoice.parse("unknown/voice"))
    }

    @Test fun `every extra voice model is offered, with a default it has`() {
        assertEquals(UseCase.entries.filter { it.extraVoice } + UseCase.READ_ALOUD, OnDeviceVoices.all.map { it.useCase }.sortedBy { it == UseCase.READ_ALOUD })
        for (model in OnDeviceVoices.all) assertTrue(model.name, model.choices().any { it.id == model.defaultVoice })
        assertEquals(3, OnDeviceVoices.speakerId(UseCase.VOICE_KITTEN_MINI, "Luna"))
        assertEquals(9, OnDeviceVoices.speakerId(UseCase.VOICE_SUPERTONIC, "10"))
    }

    @Test fun `switching models brings back the voice last chosen for each`() {
        val start = SpeechSettings(onDeviceVoice = "bf_emma")
        val kitten = start.withOnDeviceModel(UseCase.VOICE_KITTEN_NANO)
        assertEquals("voice-kitten-nano/Bella", kitten.onDeviceVoice)
        val back = kitten.copy(onDeviceVoice = "voice-kitten-nano/Leo").withOnDeviceModel(UseCase.READ_ALOUD)
        assertEquals("bf_emma", back.onDeviceVoice)
        assertEquals("voice-kitten-nano/Leo", back.withOnDeviceModel(UseCase.VOICE_KITTEN_NANO).onDeviceVoice)
    }

    @Test fun `reading opens the chosen model and plays at its sample rate`() = runTest {
        val opened = mutableListOf<UseCase>()
        val rates = mutableListOf<Int>()
        val log = mutableListOf<String>()
        val read = OnDeviceReadAloud(
            open = { opened += it; Engine(listOf("Bella", "Luna"), 44_100, log) }, play = { rates += it.sampleRate },
        )
        read.speak("Hello.", "voice-kitten-mini/Luna")
        read.speak("Hello.", "voice-kitten-mini/Gone")
        assertEquals(listOf(UseCase.VOICE_KITTEN_MINI, UseCase.VOICE_KITTEN_MINI), opened)
        assertEquals(listOf(44_100, 44_100), rates)
        assertEquals(listOf("Luna: Hello.", "close", "Bella: Hello.", "close"), log)
    }

    @Test fun `a model that isn't set up is an error and no other model is tried`() = runTest {
        val opened = mutableListOf<UseCase>()
        val read = OnDeviceReadAloud(open = { opened += it; throw IOException("Set it up first") }, play = {})
        try {
            read.speak("Hello.", "voice-piper/kristin")
            fail("expected an error")
        } catch (e: AiProviderException) {
            assertEquals("Set it up first", e.message)
        }
        assertEquals(listOf(UseCase.VOICE_PIPER), opened)
    }

    @Test fun `changing the voice stops the read in progress, closes its engine and lets the next one start`() = runTest {
        val log = mutableListOf<String>()
        val playing = CompletableDeferred<Unit>()
        var hang = true
        val read = OnDeviceReadAloud(
            open = { Engine(listOf("af_heart", "Bella"), 24_000, log) },
            play = { playing.complete(Unit); if (hang) awaitCancellation() },
        )
        read.stopCurrent() // nothing is reading: no effect on the next read
        var error: String? = null
        val job = launch { try { read.speak("One. Two.", "af_heart") } catch (e: AiProviderException) { error = e.message } }
        playing.await()
        hang = false
        read.stopCurrent()
        read.speak("Three.", "voice-kitten-nano/Bella")
        job.join()
        assertEquals(OnDeviceReadAloud.STOPPED, error)
        assertEquals(listOf("af_heart: One.", "close", "Bella: Three.", "close"), log)
    }

    @Test fun `measuring times the load, the first sentence and the whole sample without playing it`() = runTest {
        var now = 0L
        val log = mutableListOf<String>()
        var reads = 0
        val read = OnDeviceReadAloud(
            open = {
                now += 900
                object : TextToSpeechEngine {
                    private var made = 0
                    override fun stop() = Unit
                    override fun voices() = listOf("alba")
                    override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
                        now += if (made++ == 0) 700 else 500
                        return FloatArray(24_000)
                    }
                    override fun close() { log += "close" }
                }
            },
            play = { log += "play" },
        )
        val probe = DeviceProbe { DeviceSample(now, now * 2, if (reads++ == 0) 200_000 else 300_000 + 7_200, null, null, null) }
        val result = read.measure(OnDeviceVoice(UseCase.VOICE_POCKET, "alba"), probe, { now }, sampleEveryMs = 10_000_000)
        assertEquals(900, result.loadMs)
        assertEquals(1_600, result.coldFirstAudioMs)
        assertEquals(500, result.warmFirstSentenceMs)
        assertEquals(1_000, result.warmMs)
        assertEquals(2_000, result.audioMs)
        assertEquals(0.5, result.realTimeFactor!!, 1e-9)
        assertEquals(300L, result.peakMemoryMb)
        assertEquals(200L, result.cpuPercent)
        assertEquals(listOf("close"), log)
        val report = VoiceMeasurement.report(listOf(result), "a phone")
        assertTrue(report, report.contains("| Pocket TTS | Alba · female | 900 | 1600 | 500 | 1000 | 2000 | 0.50 | 300 | 104 | 200 |"))
        assertNull(VoiceMeasurement(result.voice, 1, 1, 1, 1, 0, emptyList()).realTimeFactor)
    }

    private val words = SpokenWords(
        setOf("wave", "pool", "open", "code", "re", "factored", "the", "cat", "cats", "don't", "cafe", "i", "note", "book", "notebook", "a", "s", "ku", "bernet", "es"),
    )

    @Test fun `words the pronunciation list lacks are split into known words or spelled out`() {
        assertEquals("Wave pool", words.readable("Wavepool"))
        assertEquals("the cat, don't", words.readable("the cat, don't"))
        assertEquals("open Code", words.readable("openCode"))
        assertEquals("re factored", words.readable("refactored"))
        assertEquals("X Q Z", words.readable("xqz"))
        assertEquals("K U B E R N E T E S", words.readable("Kubernetes"))
        assertEquals("cafe", words.readable("café"))
        assertEquals("cats", words.readable("cat's"))
        assertEquals("don’t at 7:45.", SpokenWords(setOf("don't", "at")).readable("don’t at 7:45.").replace("don't", "don’t"))
        assertEquals("привет", words.readable("привет"))
    }

    @Test fun `the word list is read without comments and phrases`() {
        val file = tmp.newFile("lexicon.txt").apply { writeText("# note\nHello || h e\nice cream || a b\nworld || w\n") }
        assertEquals("hello world I C E", SpokenWords.load(file).readable("hello world ice"))
    }

    private fun wav(format: Int, bits: Int, channels: Int, frames: Int, junk: Boolean = false, put: ByteBuffer.() -> Unit): ByteArray {
        val data = frames * channels * bits / 8
        return ByteBuffer.allocate(44 + data + if (junk) 12 else 0).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVE".toByteArray())
            if (junk) { put("LIST".toByteArray()); putInt(3); put(ByteArray(4)) }
            put("fmt ".toByteArray()); putInt(16); putShort(format.toShort()); putShort(channels.toShort())
            putInt(24_000); putInt(24_000 * channels * bits / 8); putShort((channels * bits / 8).toShort()); putShort(bits.toShort())
            put("data".toByteArray()); putInt(data); put()
        }.array()
    }

    @Test fun `WAV clips are read as mono floats`() {
        val stereo = readWav(wav(1, 16, 2, 2, junk = true) { putShort(16_384); putShort(0); putShort(-32_768); putShort(-32_768) })
        assertEquals(24_000, stereo.sampleRate)
        assertArrayEquals(floatArrayOf(0.25f, -1f), stereo.samples, 1e-6f)
        assertArrayEquals(floatArrayOf(0.5f), readWav(wav(3, 32, 1, 1) { putFloat(0.5f) }).samples, 1e-6f)
        assertArrayEquals(floatArrayOf(-0.5f), readWav(wav(1, 24, 1, 1) { put(byteArrayOf(0, 0, 0xC0.toByte())) }).samples, 1e-6f)
        for (bad in listOf(ByteArray(3), "not a wav file at all".toByteArray(), wav(7, 8, 1, 4) {})) {
            try {
                readWav(bad)
                fail("expected an error")
            } catch (_: IOException) {
            }
        }
    }

    @Test fun `each model's settings name its installed files, and a missing file is reported`() {
        fun dir(vararg names: String) = tmp.newFolder().apply { names.forEach { File(this, it).writeText("x") } }
        val lexicon = arrayOf(ModelRegistry.VOICE_LEXICON, ModelRegistry.VOICE_RULES, "tokens.txt")
        val kitten = dir("model.int8.onnx", "voices.bin", *lexicon)
        with(sherpaVoiceConfig(UseCase.VOICE_KITTEN_NANO, kitten, 2)) {
            assertEquals(File(kitten, "model.int8.onnx").path, model.kitten.model)
            assertEquals(File(kitten, ModelRegistry.VOICE_LEXICON).path, model.kitten.lexicon)
            assertEquals(File(kitten, ModelRegistry.VOICE_RULES).path, ruleFsts)
            assertEquals(2, model.numThreads)
        }
        val piper = dir("en_US-kristin-medium.onnx", *lexicon)
        assertEquals(File(piper, "en_US-kristin-medium.onnx").path, sherpaVoiceConfig(UseCase.VOICE_PIPER, piper, 2).model.vits.model)
        try {
            sherpaVoiceConfig(UseCase.VOICE_KITTEN_NANO, piper, 2)
            fail("expected an error")
        } catch (e: IOException) {
            assertEquals("The voice model is missing voices.bin. Delete it and download it again.", e.message)
        }
    }
}
