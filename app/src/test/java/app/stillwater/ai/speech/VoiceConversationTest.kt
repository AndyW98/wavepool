package app.stillwater.ai.speech

import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
        val task = MutableStateFlow<LiveTask?>(null)
        var progressUpdates = true

        fun conversation(clock: () -> Long = { 0L }) = VoiceConversation(
            ears = ears,
            ask = { ask(it) },
            speak = { reply, onPlaying -> speak(reply, onPlaying) },
            stopReply = { stopped++ },
            aiEnabled = enabled,
            approvalPending = approval,
            task = task,
            progressUpdates = { progressUpdates },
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
        // Your own words cut the reply short and go next.
        ears.inputs.send(VoiceInput.Utterance("and tomorrow"))
        runCurrent()
        assertEquals(listOf("ask Weather?", "ask and tomorrow"), fakes.asks())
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

    @Test fun `stop task cancels the reply and sends what you queued next`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val long = LongReply()
        fakes.ask = { words -> fakes.events += "ask $words"; if (words == "Tell me a long story") long.flow else flowOf("Re: $words") }
        fakes.speak = { reply, onPlaying ->
            onPlaying()
            if (fakes.events.none { it == "speech stopped" }) {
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
        // Talking over it only silenced the reply; the work goes on until you stop the task.
        assertEquals(0, fakes.stopped)
        assertEquals(listOf("ask Tell me a long story", "speech stopped"), fakes.events)
        talk.stopTask()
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

    /** A reply that keeps arriving (the assistant still writing and running tools) until the test closes it. */
    private class LongReply {
        val text = Channel<String>(Channel.UNLIMITED)
        val flow: Flow<String> = text.receiveAsFlow()
    }

    /** Speech that plays until cancelled, logging when it starts and stops. */
    private fun Fakes.speakUntilStopped() {
        speak = { reply, onPlaying ->
            reply.first() // The first words arrive before anything plays.
            events += "speak"
            onPlaying()
            try { reply.collect {}; awaitCancellation() } finally { events += "speech stopped" }
        }
    }

    @Test fun `stop speaking silences the reply but the task keeps running`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val long = LongReply()
        fakes.ask = { words -> fakes.events += "ask $words"; if (words == "Sort my files") long.flow else flowOf("Done: $words") }
        fakes.speakUntilStopped()
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Sort my files"))
        long.text.send("Sorting your files")
        runCurrent()
        assertEquals(VoicePhase.SPEAKING, talk.phase.value)
        talk.stopSpeaking()
        runCurrent()
        // Speech is off, the work is not: no stop, the phase is back to thinking and the turn still runs.
        assertEquals(listOf("ask Sort my files", "speak", "speech stopped"), fakes.events)
        assertEquals(0, fakes.stopped)
        assertTrue(talk.speechStopped.value)
        assertEquals(VoicePhase.THINKING, talk.phase.value)
        ears.inputs.send(VoiceInput.Utterance("then tidy Downloads"))
        long.text.send("Sorting your files … 40 moved")
        runCurrent()
        assertEquals(listOf("then tidy Downloads"), talk.queued.value)
        assertEquals(listOf("ask Sort my files"), fakes.asks())
        // The assistant finishes; the queued words go next and that reply speaks again.
        long.text.close()
        runCurrent()
        assertEquals(listOf("ask Sort my files", "ask then tidy Downloads"), fakes.asks())
        assertEquals(VoicePhase.SPEAKING, talk.phase.value)
        assertFalse(talk.speechStopped.value)
        assertEquals("speak", fakes.events.last())
        call.cancelAndJoin()
    }

    @Test fun `stop speaking does nothing when no reply is under way`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        runCurrent()
        talk.stopSpeaking()
        assertFalse(talk.speechStopped.value)
        ears.inputs.send(VoiceInput.Utterance("Hello"))
        runCurrent()
        assertEquals(listOf("ask Hello", "speak Re: Hello"), fakes.events)
        call.cancelAndJoin()
    }

    @Test fun `stop speaking before the reply plays keeps that reply quiet`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val long = LongReply()
        fakes.ask = { words -> fakes.events += "ask $words"; long.flow }
        fakes.speakUntilStopped()
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Index my PDFs"))
        runCurrent()
        talk.stopSpeaking()
        runCurrent()
        long.text.send("Indexed 12 PDFs")
        long.text.close()
        runCurrent()
        assertEquals("ask Index my PDFs", fakes.events.last())
        assertFalse("speech never played", fakes.events.contains("speak"))
        assertEquals(VoicePhase.LISTENING, talk.phase.value)
        call.cancelAndJoin()
    }

    @Test fun `talking over the reply silences it and queues what you say`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val long = LongReply()
        fakes.ask = { words -> fakes.events += "ask $words"; if (words == "Back up my photos") long.flow else flowOf("Ok") }
        fakes.speakUntilStopped()
        val talk = fakes.conversation(clock = { testScheduler.currentTime })
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Back up my photos"))
        long.text.send("Backing up 300 photos to the tablet now.")
        runCurrent()
        // One word isn't enough to cut the reply off, and its own voice never is.
        ears.inputs.send(VoiceInput.Partial("hmm"))
        ears.inputs.send(VoiceInput.Partial("backing up 300 photos"))
        runCurrent()
        assertEquals(VoicePhase.SPEAKING, talk.phase.value)
        ears.inputs.send(VoiceInput.Partial("skip the screenshots"))
        runCurrent()
        assertEquals("speech stopped", fakes.events.last())
        assertTrue(talk.speechStopped.value)
        assertEquals(VoicePhase.THINKING, talk.phase.value)
        ears.inputs.send(VoiceInput.Utterance("skip the screenshots"))
        runCurrent()
        assertEquals(listOf("skip the screenshots"), talk.queued.value)
        assertEquals(0, fakes.stopped)
        long.text.close()
        runCurrent()
        assertEquals(listOf("ask Back up my photos", "ask skip the screenshots"), fakes.asks())
        call.cancelAndJoin()
    }

    @Test fun `saying stop silences the reply and isn't sent`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val long = LongReply()
        fakes.ask = { words -> fakes.events += "ask $words"; if (words == "Convert the videos") long.flow else flowOf("Ok") }
        fakes.speakUntilStopped()
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Convert the videos"))
        long.text.send("Converting four videos")
        runCurrent()
        ears.inputs.send(VoiceInput.Partial("stop"))
        runCurrent()
        assertTrue(talk.speechStopped.value)
        ears.inputs.send(VoiceInput.Utterance("Stop."))
        ears.inputs.send(VoiceInput.Utterance("okay, be quiet please"))
        runCurrent()
        assertEquals(emptyList<String>(), talk.queued.value)
        assertEquals(0, fakes.stopped)
        long.text.close()
        runCurrent()
        assertEquals(listOf("ask Convert the videos"), fakes.asks())
        // With no reply under way, "stop" is just something you said.
        ears.inputs.send(VoiceInput.Utterance("stop"))
        runCurrent()
        assertEquals(listOf("ask Convert the videos", "ask stop"), fakes.asks())
        call.cancelAndJoin()
    }

    @Test fun `half duplex ears listen again once speech is stopped`() = runTest {
        val mic = Phrases()
        val fakes = Fakes(mic.ears)
        val long = LongReply()
        fakes.ask = { words -> fakes.events += "ask $words"; long.flow }
        fakes.speakUntilStopped()
        val talk = fakes.conversation()
        val call = launch { talk.run() }
        mic.phrases.send("Find duplicates")
        long.text.send("Looking for duplicates")
        runCurrent()
        assertEquals("listen stopped", mic.events.last())
        talk.stopSpeaking()
        runCurrent()
        assertEquals("listen", mic.events.last())
        assertEquals(VoicePhase.THINKING, talk.phase.value)
        call.cancelAndJoin()
    }

    @Test fun `stop phrases are recognised and other words are not`() {
        listOf("stop", "Stop.", "stop talking", "OK, stop please", "be quiet", "Shh", "that’s enough", "hey assistant stop")
            .forEach { assertTrue(it, isStopSpeakingCommand(it)) }
        listOf("", "please", "stop the download", "don't stop", "cancel the task", "stop working on it", "quiet hours on")
            .forEach { assertFalse(it, isStopSpeakingCommand(it)) }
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

    /** Speech that records every whole text it is given (the reply with any progress lines) until it ends. */
    private fun Fakes.speakAll(heard: MutableList<String>) {
        speak = { reply, onPlaying ->
            reply.collect { heard += it }
            onPlaying()
        }
    }

    @Test fun `asking how it's going while a tool runs is answered at once and not sent`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val long = LongReply()
        val heard = mutableListOf<String>()
        fakes.ask = { words -> fakes.events += "ask $words"; long.flow }
        fakes.speakAll(heard)
        fakes.progressUpdates = false
        val talk = fakes.conversation(clock = { testScheduler.currentTime })
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Index my PDFs"))
        long.text.send("Let me look.")
        runCurrent()
        fakes.task.value = LiveTask("chat", 0).on(AgentEvent.ActionStarted("index_pdfs"))
        testScheduler.advanceTimeBy(5_000)
        ears.inputs.send(VoiceInput.Utterance("What's happening?"))
        runCurrent()
        assertEquals(emptyList<String>(), talk.queued.value)
        assertEquals(listOf("ask Index my PDFs"), fakes.asks())
        assertEquals("Let me look.\n\nI'm working on: index pdfs, for 5 seconds.\n\n", heard.last())
        // The reply goes on after the answer, in the same voice.
        long.text.send("Let me look.\n\nIndexed 12 PDFs.")
        long.text.close()
        runCurrent()
        assertEquals("Let me look.\n\nI'm working on: index pdfs, for 5 seconds.\n\n\n\nIndexed 12 PDFs.", heard.last())
        assertEquals(VoicePhase.LISTENING, talk.phase.value)
        call.cancelAndJoin()
    }

    @Test fun `a long tool run gets a spoken update unless updates are off`() = runTest {
        for (on in listOf(true, false)) {
            val ears = LiveEars()
            val fakes = Fakes(ears)
            val long = LongReply()
            val heard = mutableListOf<String>()
            fakes.ask = { words -> fakes.events += "ask $words"; long.flow }
            fakes.speakAll(heard)
            fakes.progressUpdates = on
            val talk = fakes.conversation(clock = { testScheduler.currentTime })
            val call = launch { talk.run() }
            ears.inputs.send(VoiceInput.Utterance("Convert the videos"))
            long.text.send("Converting.")
            runCurrent()
            fakes.task.value = LiveTask("chat", 0).on(AgentEvent.ActionStarted("convert_video"))
            testScheduler.advanceTimeBy(ProgressNarrator.LONG_STEP_MS + 2_000)
            runCurrent()
            val expected = if (on) "Converting.\n\nStill working: convert video.\n\n" else "Converting."
            assertEquals(expected, heard.last())
            long.text.close()
            call.cancelAndJoin()
        }
    }

    @Test fun `after speech is stopped a progress question is still answered, on its own`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val long = LongReply()
        val said = mutableListOf<String>()
        fakes.ask = { words -> fakes.events += "ask $words"; long.flow }
        fakes.speak = { reply, onPlaying ->
            val all = mutableListOf<String>()
            try { reply.collect { all += it }; onPlaying(); said += all.last() } catch (e: kotlinx.coroutines.CancellationException) {
                fakes.events += "speech stopped"; throw e
            }
        }
        val talk = fakes.conversation(clock = { testScheduler.currentTime })
        val call = launch { talk.run() }
        ears.inputs.send(VoiceInput.Utterance("Back up my photos"))
        long.text.send("Backing up.")
        runCurrent()
        talk.stopSpeaking()
        fakes.task.value = LiveTask("chat", 0).on(AgentEvent.ActionStarted("copy_files"))
        testScheduler.advanceTimeBy(60_000)
        runCurrent()
        // Stopped speech stays quiet: no proactive updates.
        assertEquals(emptyList<String>(), said)
        ears.inputs.send(VoiceInput.Utterance("status"))
        runCurrent()
        assertTrue(said.single(), said.single().startsWith("I'm working on: copy files"))
        assertTrue(talk.speechStopped.value)
        assertEquals(listOf("ask Back up my photos"), fakes.asks())
        long.text.close()
        runCurrent()
        call.cancelAndJoin()
    }

    @Test fun `with no reply under way a progress question goes to the assistant`() = runTest {
        val ears = LiveEars()
        val fakes = Fakes(ears)
        val call = launch { fakes.conversation().run() }
        ears.inputs.send(VoiceInput.Utterance("status"))
        runCurrent()
        assertEquals(listOf("ask status"), fakes.asks())
        call.cancelAndJoin()
    }
}
