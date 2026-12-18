package app.stillwater.ai.speech

import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceConversationTest {
    /** Full duplex ears that hear whatever the test sends; [open] tells whether the microphone is on. */
    private class LiveEars : VoiceEars {
        override val fullDuplex = true
        val inputs = Channel<VoiceInput>(Channel.UNLIMITED)
        var open = false
        var finished = 0
        override fun hear(): Flow<VoiceInput> = kotlinx.coroutines.flow.flow {
            open = true
            try {
                inputs.receiveAsFlow().collect { emit(it) }
            } finally {
                open = false
            }
        }
        override fun finishUtterance() { finished++ }
    }

    private class Fakes(val ears: VoiceEars) {
        val events = mutableListOf<String>()
        val enabled = MutableStateFlow(true)
        val approval = MutableStateFlow(false)
        var stopped = 0
        var speak: suspend (Flow<String>, () -> Unit) -> Unit = { reply, onPlaying ->
            onPlaying()
            events += "speak ${reply.toList().last()}"
        }
        var ask: suspend (String) -> Flow<String> = { words -> events += "ask $words"; flowOf("Re", "Re: $words") }

        fun conversation(clock: () -> Long = { 0L }) = VoiceConversation(
            ears = ears,
            ask = { ask(it) },
            speak = { reply, onPlaying -> speak(reply, onPlaying) },
            stopReply = { stopped++ },
            aiEnabled = enabled,
            approvalPending = approval,
            clock = clock,
        )
    }

    /** Half duplex ears over [UtteranceEars]: each listen takes the next phrase (or waits for one). */
    private class Phrases {
        val events = mutableListOf<String>()
        val phrases = Channel<String>(Channel.UNLIMITED)
        var finished = 0
        val ears = UtteranceEars(
            listen = { onTranscribing ->
                events += "listen"
                try {
                    val words = phrases.receive()
                    onTranscribing()
                    yield()
                    words
                } catch (e: kotlinx.coroutines.CancellationException) {
                    events += "listen stopped"
                    throw e
                }
            },
            finish = { finished++ },
        )
    }

    private fun Fakes.asks() = events.filter { it.startsWith("ask") }

    @Test fun `it sends what you say, speaks the streamed reply and listens again`() = runTest {
        val mic = Phrases()
        val fakes = Fakes(mic.ears)
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        runCurrent()
        assertEquals(VoicePhase.LISTENING, talk.phase.value)
        mic.phrases.send("  Hello  ")
        runCurrent()
        assertEquals(listOf("ask Hello", "speak Re: Hello"), fakes.events)
        assertEquals(VoicePhase.LISTENING, talk.phase.value)
        assertEquals("listen", mic.events.last())
        call.cancelAndJoin()
        assertEquals(VoicePhase.IDLE, talk.phase.value)
    }

    @Test fun `silence doesn't send anything`() = runTest {
        val mic = Phrases()
        val fakes = Fakes(mic.ears)
        val call = launch { fakes.conversation().run() }
        mic.phrases.send(" ")
        mic.phrases.send("Hi")
        runCurrent()
        testScheduler.advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("ask Hi", "speak Re: Hi"), fakes.events)
        call.cancelAndJoin()
    }

    @Test fun `the phase follows transcribing, thinking and speaking`() = runTest {
        val mic = Phrases()
        val fakes = Fakes(mic.ears)
        val seen = mutableListOf<VoicePhase>()
        val reply = CompletableDeferred<Unit>()
        val playing = CompletableDeferred<Unit>()
        fakes.ask = { flowOf("Ok") }
        fakes.speak = { _, onPlaying -> reply.await(); onPlaying(); playing.await() }
        val talk = fakes.conversation()
        val watch = launch { talk.phase.collect { seen += it } }
        val call = launch { talk.run() }
        runCurrent()
        mic.phrases.send("Hi")
        runCurrent()
        reply.complete(Unit)
        runCurrent()
        playing.complete(Unit)
        runCurrent()
        call.cancelAndJoin()
        runCurrent()
        watch.cancel()
        assertEquals(
            listOf(
                VoicePhase.IDLE, VoicePhase.LISTENING, VoicePhase.TRANSCRIBING, VoicePhase.THINKING,
                VoicePhase.SPEAKING, VoicePhase.LISTENING, VoicePhase.IDLE,
            ),
            seen,
        )
    }

    @Test fun `half duplex ears listen while the assistant works but not while it speaks`() = runTest {
        val mic = Phrases()
        val fakes = Fakes(mic.ears)
        val tool = CompletableDeferred<Unit>()
        val playing = CompletableDeferred<Unit>()
        fakes.speak = { _, onPlaying -> tool.await(); onPlaying(); playing.await() }
        val call = launch { fakes.conversation().run() }
        mic.phrases.send("Find my notes")
        runCurrent()
        // The assistant is working (a tool runs): the microphone is still on.
        assertEquals("listen", mic.events.last())
        tool.complete(Unit)
        runCurrent()
        assertEquals("listen stopped", mic.events.last())
        playing.complete(Unit)
        runCurrent()
        assertEquals("listen", mic.events.last())
        call.cancelAndJoin()
    }

    @Test fun `you can keep talking while a reply runs without stopping it`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val tool = CompletableDeferred<Unit>()
        fakes.speak = { reply, onPlaying ->
            tool.await()
            onPlaying()
            fakes.events += "speak ${reply.toList().last()}"
        }
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Rename my files"))
        runCurrent()
        assertEquals(VoicePhase.THINKING, talk.phase.value)
        ears.inputs.send(VoiceInput.Utterance("only the PDFs"))
        ears.inputs.send(VoiceInput.Utterance("in Downloads"))
        runCurrent()
        assertEquals(listOf("only the PDFs", "in Downloads"), talk.queued.value)
        assertEquals(listOf("ask Rename my files"), fakes.asks())
        assertEquals(0, fakes.stopped)
        assertTrue(ears.open)
        tool.complete(Unit)
        runCurrent()
        assertEquals(
            listOf("ask Rename my files", "speak Re: Rename my files", "ask only the PDFs in Downloads", "speak Re: only the PDFs in Downloads"),
            fakes.events,
        )
        assertEquals(emptyList<String>(), talk.queued.value)
        call.cancelAndJoin()
    }

    @Test fun `partial results are the live transcript until the utterance ends`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Partial("what's the"))
        runCurrent()
        assertEquals("what's the", talk.heard.value)
        ears.inputs.send(VoiceInput.Partial("what's the weather"))
        runCurrent()
        assertEquals("what's the weather", talk.heard.value)
        assertEquals(emptyList<String>(), fakes.asks())
        ears.inputs.send(VoiceInput.Utterance("what's the weather"))
        runCurrent()
        assertEquals("", talk.heard.value)
        assertEquals(listOf("ask what's the weather"), fakes.asks())
        call.cancelAndJoin()
    }

    @Test fun `full duplex ears drop the assistant's own voice while it speaks and just after`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val playing = CompletableDeferred<Unit>()
        fakes.ask = { words -> fakes.events += "ask $words"; flowOf("The forecast says sunny and warm all afternoon.") }
        fakes.speak = { reply, onPlaying -> reply.collect {}; onPlaying(); playing.await() }
        val talk = fakes.conversation(clock = { testScheduler.currentTime })
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Weather?"))
        runCurrent()
        assertEquals(VoicePhase.SPEAKING, talk.phase.value)
        ears.inputs.send(VoiceInput.Partial("sunny and warm"))
        ears.inputs.send(VoiceInput.Utterance("sunny and warm all afternoon"))
        runCurrent()
        assertEquals("", talk.heard.value)
        assertEquals(emptyList<String>(), talk.queued.value)
        ears.inputs.send(VoiceInput.Utterance("and tomorrow"))
        runCurrent()
        assertEquals(listOf("and tomorrow"), talk.queued.value)
        playing.complete(Unit)
        runCurrent()
        // The second reply also talks about the forecast: an echo that ends just after speech is still dropped …
        ears.inputs.send(VoiceInput.Utterance("the forecast says sunny"))
        runCurrent()
        assertEquals(listOf("ask Weather?", "ask and tomorrow"), fakes.asks())
        call.cancelAndJoin()
    }

    @Test fun `after the echo tail the same words are taken as yours`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        fakes.ask = { words -> fakes.events += "ask $words"; flowOf("Sunny and warm.") }
        val talk = fakes.conversation(clock = { testScheduler.currentTime })
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Weather?"))
        runCurrent()
        ears.inputs.send(VoiceInput.Utterance("sunny and warm"))
        runCurrent()
        assertEquals(listOf("ask Weather?"), fakes.asks())
        testScheduler.advanceTimeBy(VoiceConversation.ECHO_TAIL_MS + 1)
        ears.inputs.send(VoiceInput.Utterance("sunny and warm"))
        runCurrent()
        assertEquals(listOf("ask Weather?", "ask sunny and warm"), fakes.asks())
        call.cancelAndJoin()
    }

    @Test fun `push to talk finishes only while the microphone is on`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val talk = fakes.conversation()
        talk.finishTalking()
        assertEquals(0, ears.finished)
        val call = launch { talk.run() }
        runCurrent()
        talk.finishTalking()
        assertEquals(1, ears.finished)
        fakes.approval.value = true
        runCurrent()
        talk.finishTalking()
        assertEquals(1, ears.finished)
        call.cancelAndJoin()
    }

    @Test fun `interrupting stops the reply and sends what you queued next`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        var first = true
        fakes.speak = { reply, onPlaying ->
            onPlaying()
            if (first) {
                first = false
                try { awaitCancellation() } finally { fakes.events += "speech stopped" }
            } else fakes.events += "speak ${reply.toList().last()}"
        }
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Tell me a long story"))
        runCurrent()
        assertEquals(VoicePhase.SPEAKING, talk.phase.value)
        ears.inputs.send(VoiceInput.Utterance("actually a short one"))
        runCurrent()
        talk.interrupt()
        runCurrent()
        assertEquals(1, fakes.stopped)
        assertEquals(
            listOf("ask Tell me a long story", "speech stopped", "ask actually a short one", "speak Re: actually a short one"),
            fakes.events,
        )
        assertEquals(VoicePhase.LISTENING, talk.phase.value)
        assertTrue(call.isActive)
        call.cancelAndJoin()
    }

    @Test fun `the microphone stays off while an action waits for approval`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val replyDone = CompletableDeferred<Unit>()
        fakes.speak = { _, _ -> replyDone.await() }
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Delete the old files"))
        runCurrent()
        fakes.approval.value = true
        runCurrent()
        assertEquals(VoicePhase.WAITING_FOR_APPROVAL, talk.phase.value)
        assertFalse(ears.open)
        // The reply ends (e.g. the agent's turn finished) while the approval is still pending.
        replyDone.complete(Unit)
        runCurrent()
        assertEquals(VoicePhase.WAITING_FOR_APPROVAL, talk.phase.value)
        assertFalse(ears.open)
        fakes.approval.value = false
        runCurrent()
        assertEquals(VoicePhase.LISTENING, talk.phase.value)
        assertTrue(ears.open)
        call.cancelAndJoin()
    }

    @Test fun `turning AI off ends the conversation`() = runTest {
        val fakes = Fakes(LiveEars())
        val talk = fakes.conversation()
        var failure: Throwable? = null
        val call = launch { failure = runCatching { talk.run() }.exceptionOrNull() }
        runCurrent()
        fakes.enabled.value = false
        runCurrent()
        assertTrue(call.isCompleted)
        assertTrue(failure.toString(), failure is AiProviderException)
        assertEquals(VoicePhase.IDLE, talk.phase.value)
    }

    @Test fun `a failed reply ends the conversation with its error`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        fakes.ask = { throw AiProviderException("No connection") }
        var failure: Throwable? = null
        val call = launch { failure = runCatching { fakes.conversation().run() }.exceptionOrNull() }
        ears.inputs.send(VoiceInput.Utterance("Hi"))
        runCurrent()
        assertTrue(call.isCompleted)
        assertEquals("No connection", failure?.message)
        assertFalse(ears.open)
    }

    @Test fun `a microphone failure ends the conversation`() = runTest {
        val ears = object : VoiceEars {
            override val fullDuplex = true
            override fun hear(): Flow<VoiceInput> = kotlinx.coroutines.flow.flow { throw AiProviderException("Couldn't start the microphone.") }
            override fun finishUtterance() = Unit
        }
        var failure: Throwable? = null
        val call = launch { failure = runCatching { Fakes(ears).conversation().run() }.exceptionOrNull() }
        runCurrent()
        assertTrue(call.isCompleted)
        assertEquals("Couldn't start the microphone.", failure?.message)
    }
}
