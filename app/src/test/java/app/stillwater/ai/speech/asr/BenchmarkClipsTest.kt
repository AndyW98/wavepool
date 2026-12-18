package app.stillwater.ai.speech.asr

import app.stillwater.ai.speech.encodeSpeechWav
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BenchmarkClipsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun wav(rate: Int, channels: Int = 1, bits: Int = 16, samples: ShortArray = shortArrayOf(0, 16384)): ByteArray {
        val data = samples.size * 2
        return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * 2 * channels)
            .putShort((2 * channels).toShort()).putShort(bits.toShort()).put("data".toByteArray()).putInt(data)
            .apply { samples.forEach { putShort(it) } }.array()
    }

    @Test fun `a 16 kHz mono WAV is read as floats`() {
        assertArrayEquals(floatArrayOf(0f, 0.5f), readWav16kMono(encodeSpeechWav(shortArrayOf(0, 16384), 2)), 0f)
    }

    @Test fun `other formats are refused with what they are`() {
        for ((bytes, message) in listOf(
            wav(8_000) to "The WAV file is 8000 Hz with 1 channel(s), not 16 kHz mono",
            wav(16_000, channels = 2) to "The WAV file is 16000 Hz with 2 channel(s), not 16 kHz mono",
            wav(16_000, bits = 8) to "The WAV file isn't 16-bit PCM",
            "not a wav at all".toByteArray() to "Not a WAV file",
        )) {
            try {
                readWav16kMono(bytes)
                fail("expected $message")
            } catch (e: IOException) {
                assertEquals(message, e.message)
            }
        }
    }

    @Test fun `trans txt lines map file names to what was said`() {
        assertEquals(
            mapOf("0.wav" to "AFTER EARLY NIGHTFALL", "1.wav" to "GOD AS A"),
            parseTranscripts("0.wav AFTER EARLY NIGHTFALL\n\n1.wav  GOD AS A\nbroken\n"),
        )
    }

    @Test fun `clips take their reference from a sidecar or trans txt and skip unusable files`() {
        val dir = tmp.newFolder("clips")
        dir.resolve("a.wav").writeBytes(wav(16_000))
        dir.resolve("a.txt").writeText(" hello there \n")
        dir.resolve("b.wav").writeBytes(wav(16_000))
        dir.resolve("c.wav").writeBytes(wav(16_000))
        dir.resolve("trans.txt").writeText("b.wav GOOD MORNING\n")
        dir.resolve("8k.wav").writeBytes(wav(8_000))
        val skipped = mutableListOf<String>()
        val clips = loadBenchmarkClips(listOf("a.wav", "b.wav", "c.wav", "8k.wav").map(dir::resolve)) { skipped += it }
        assertEquals(listOf("a.wav", "b.wav", "c.wav"), clips.map { it.name })
        assertEquals("hello there", clips[0].reference)
        assertEquals("GOOD MORNING", clips[1].reference)
        assertNull(clips[2].reference)
        assertEquals(listOf("8k.wav: The WAV file is 8000 Hz with 1 channel(s), not 16 kHz mono"), skipped)
    }
}
