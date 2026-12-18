package app.stillwater.ai.speech.asr

import app.stillwater.ai.models.ModelNotReadyException
import app.stillwater.ai.speech.SpeechToText
import app.stillwater.ai.speech.TranscriptSegment
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class WhisperBackendTest {

    private class FakeEngine(private val text: String) : SpeechToText {
        var input: FloatArray? = null
        var closed = 0
        override fun transcribe(pcm16kMono: FloatArray, language: String?, prompt: String?): List<TranscriptSegment> {
            input = pcm16kMono
            return if (text.isEmpty()) emptyList() else listOf(TranscriptSegment(0, 1000, " $text "))
        }
        override fun cancel() = Unit
        override fun close() { closed++ }
    }

    @Test fun `the whole utterance is transcribed once, with no partials`() = runBlocking {
        val engine = FakeEngine("hello there")
        val backend = WhisperBackend({ engine }, ready = { true })
        val events = backend.recognize(flowOf(floatArrayOf(0.1f, 0.2f), floatArrayOf(0.3f))).toList()
        assertEquals(listOf(AsrEvent.Final("hello there")), events)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), engine.input, 0f)
        assertEquals(1, engine.closed)
        assertEquals(false, backend.capabilities.partialResults)
        assertNull(backend.unavailableReason())
    }

    @Test fun `no audio or no words gives no final`() = runBlocking {
        assertEquals(emptyList<AsrEvent>(), WhisperBackend({ FakeEngine("x") }, { true }).recognize(emptyFlow()).toList())
        assertEquals(emptyList<AsrEvent>(), WhisperBackend({ FakeEngine("") }, { true }).recognize(flowOf(FloatArray(10))).toList())
    }

    @Test fun `a missing model is an AsrException with the set-up hint`() = runBlocking {
        val backend = WhisperBackend({ throw ModelNotReadyException("Set up first") }, ready = { false })
        assertEquals("Set up Speak to the assistant in Settings → AI first", backend.unavailableReason())
        try {
            backend.recognize(flowOf(FloatArray(10))).toList()
            fail("expected a failure")
        } catch (e: AsrException) {
            assertEquals("Set up first", e.message)
        }
    }
}
