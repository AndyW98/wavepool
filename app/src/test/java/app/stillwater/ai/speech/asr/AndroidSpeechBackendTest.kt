package app.stillwater.ai.speech.asr

import android.speech.SpeechRecognizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidSpeechBackendTest {

    @Test fun `on-device recognition needs Android 12 and fed audio needs Android 13`() {
        assertEquals("Android's on-device recognizer needs Android 12 or later", androidUnavailableReason(30, onDevice = true) { true })
        assertEquals("Feeding recorded audio to Android recognition needs Android 13 or later", androidUnavailableReason(31, onDevice = true) { true })
        assertEquals("Feeding recorded audio to Android recognition needs Android 13 or later", androidUnavailableReason(32, onDevice = false) { true })
        assertNull(androidUnavailableReason(33, onDevice = true) { true })
    }

    @Test fun `a phone without a recognizer says which one is missing`() {
        assertEquals("This phone has no on-device speech recognizer", androidUnavailableReason(35, onDevice = true) { false })
        assertEquals("This phone has no speech recognition service", androidUnavailableReason(35, onDevice = false) { false })
    }

    @Test fun `audio is fed as 16-bit little-endian PCM, clipped to the range`() {
        assertArrayEquals(
            byteArrayOf(0, 0, 0xff.toByte(), 0x7f, 0x01, 0x80.toByte(), 0xff.toByte(), 0x7f),
            pcm16(floatArrayOf(0f, 1f, -1f, 2f)),
        )
    }

    @Test fun `error codes have readable names`() {
        assertEquals("network error", androidErrorName(SpeechRecognizer.ERROR_NETWORK))
        assertEquals("language not downloaded", androidErrorName(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
        assertEquals("error 999", androidErrorName(999))
    }
}
