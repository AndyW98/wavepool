package app.stillwater.ai.speech

import app.stillwater.ai.speech.asr.AsrBackendId
import app.stillwater.ai.speech.asr.AsrCapabilities
import app.stillwater.ai.speech.asr.AsrEvent
import app.stillwater.ai.speech.asr.AsrException
import app.stillwater.ai.speech.asr.SpeechRecognitionBackend
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceEarsTest {
    /** Counts chunks: a partial per chunk, a final when its input ends. */
    private class CountingBackend(var reason: String? = null) : SpeechRecognitionBackend {
        override val id = AsrBackendId.SHERPA_STREAMING
        override val capabilities = AsrCapabilities(partialResults = true, offline = true)
        var sessions = 0
        override suspend fun unavailableReason() = reason
        override fun recognize(audio: Flow<FloatArray>, language: String?): Flow<AsrEvent> = flow {
            sessions++
            var count = 0
            audio.collect { count++; emit(AsrEvent.Partial("words $count")) }
            emit(AsrEvent.Final("said $count"))
        }
    }

    @Test fun `streaming ears report partials, and push to talk ends the utterance on the same microphone`() = runTest {
        val backend = CountingBackend()
        val mic = Channel<FloatArray>(Channel.UNLIMITED)
        var opened = 0
        val ears = StreamingEars(backend, microphone = { opened++; mic.receiveAsFlow() })
        val heard = mutableListOf<VoiceInput>()
        val job = launch { ears.hear().collect { heard += it } }
        mic.send(FloatArray(4))
        mic.send(FloatArray(4))
        runCurrent()
        assertEquals(listOf(VoiceInput.Partial("words 1"), VoiceInput.Partial("words 2")), heard)
        ears.finishUtterance()
        mic.send(FloatArray(4))
        runCurrent()
        assertEquals(VoiceInput.Utterance("said 3"), heard.last())
        mic.send(FloatArray(4))
        runCurrent()
        assertEquals(VoiceInput.Partial("words 1"), heard.last())
        assertEquals(2, backend.sessions)
        assertEquals(1, opened)
        assertTrue(ears.fullDuplex)
        job.cancel()
    }

    @Test fun `streaming ears fail when the microphone stops`() = runTest {
        val ears = StreamingEars(CountingBackend(), microphone = { emptyFlow() })
        val failure = runCatching { ears.hear().toList() }.exceptionOrNull()
        assertTrue(failure.toString(), failure is AsrException)
    }

    @Test fun `utterance ears are half duplex and report transcribing before the words`() = runTest {
        val phrases = Channel<String>(Channel.UNLIMITED)
        var finished = 0
        val ears = UtteranceEars(listen = { onTranscribing -> phrases.receive().also { onTranscribing() } }, finish = { finished++ })
        val heard = mutableListOf<VoiceInput>()
        val job = launch { ears.hear().collect { heard += it } }
        phrases.send(" hello ")
        runCurrent()
        assertEquals(listOf(VoiceInput.Transcribing, VoiceInput.Utterance("hello")), heard)
        ears.finishUtterance()
        assertEquals(1, finished)
        assertFalse(ears.fullDuplex)
        job.cancel()
    }

    @Test fun `voice mode uses live recognition only on this device with its model set up`() = runTest {
        val utterances = UtteranceEars(listen = { "" }, finish = {})
        val ready = CountingBackend()
        val onDevice = SpeechSettings(input = SpeechBackend.ON_DEVICE)
        assertTrue(chooseVoiceEars(onDevice, ready, { emptyFlow() }) { utterances } is StreamingEars)
        assertEquals(utterances, chooseVoiceEars(onDevice, CountingBackend("Set it up first"), { emptyFlow() }) { utterances })
        assertEquals(utterances, chooseVoiceEars(onDevice, null, { emptyFlow() }) { utterances })
        assertEquals(utterances, chooseVoiceEars(SpeechSettings(input = SpeechBackend.ANDROID), ready, { emptyFlow() }) { utterances })
    }

    @Test fun `echo is words the assistant just said`() {
        val spoken = "The forecast says sunny and warm all afternoon."
        assertTrue(isLikelyEcho("sunny and warm", spoken))
        assertTrue(isLikelyEcho("Forecast, says sunny!", spoken))
        assertFalse(isLikelyEcho("what about tomorrow", spoken))
        assertFalse(isLikelyEcho("and what about tomorrow", spoken))
        assertFalse(isLikelyEcho("", spoken))
        assertFalse(isLikelyEcho("sunny", ""))
    }
}
