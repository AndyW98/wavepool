package app.stillwater.ai.speech.asr

import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.JobPriority
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class SherpaStreamingBackendTest {

    /** Says the words in [script] one per decode; "|" marks an endpoint after the words before it. */
    private class FakeDecoder(script: List<String>) : StreamingDecoder {
        private val steps = ArrayDeque(script)
        private val words = mutableListOf<String>()
        private var endpoint = false
        val accepted = mutableListOf<Int>()
        var finished = false
        var resets = 0
        var closed = 0

        override fun accept(samples: FloatArray) { accepted += samples.size }
        override fun inputFinished() { finished = true }
        override fun decode() {
            when (val next = steps.removeFirstOrNull()) {
                null -> Unit
                "|" -> endpoint = true
                "" -> Unit
                else -> words += next
            }
        }
        override fun text() = words.joinToString(" ")
        override fun isEndpoint() = endpoint
        override fun reset() { resets++; words.clear(); endpoint = false }
        override fun close() { closed++ }
    }

    private fun backend(decoder: StreamingDecoder) = SherpaStreamingBackend({ decoder }, ready = { true }, setUpHint = "set up")

    private fun audio(chunks: Int) = flowOf(*Array(chunks) { FloatArray(1600) })

    @Test fun `partials grow while audio arrives and the end flushes a final`() = runBlocking {
        val decoder = FakeDecoder(listOf("hello", "", "there", "", ""))
        val events = backend(decoder).recognize(audio(4)).toList()
        assertEquals(
            listOf(AsrEvent.Partial("hello"), AsrEvent.Partial("hello there"), AsrEvent.Final("hello there")),
            events,
        )
        assertTrue(decoder.finished)
        assertEquals(SherpaStreamingBackend.TAIL_PADDING_SAMPLES, decoder.accepted.last())
        assertEquals(1, decoder.closed)
    }

    @Test fun `listening holds a voice lease and decodes on the voice threads`() = runBlocking {
        val scheduler = OnDeviceScheduler(OnDeviceScheduler.voiceThreads({}, threads = 1))
        val seen = mutableListOf<String>()
        val decoder = object : StreamingDecoder by FakeDecoder(listOf("hi", "")) {
            override fun decode() {
                seen += "${Thread.currentThread().name.substringBefore('-')} ${scheduler.active.value[JobPriority.VOICE]}"
            }
        }
        SherpaStreamingBackend({ decoder }, ready = { true }, setUpHint = "set up", scheduler = scheduler).recognize(audio(1)).toList()
        assertEquals(listOf("voice 1", "voice 1"), seen)
        assertTrue(scheduler.active.value.isEmpty())
    }

    @Test fun `an endpoint finishes an utterance mid-stream and starts the next`() = runBlocking {
        val decoder = FakeDecoder(listOf("one", "|", "two", ""))
        val events = backend(decoder).recognize(audio(3)).toList()
        assertEquals(
            listOf(AsrEvent.Partial("one"), AsrEvent.Final("one"), AsrEvent.Partial("two"), AsrEvent.Final("two")),
            events,
        )
        assertEquals("two finals", listOf("one", "two"), events.filterIsInstance<AsrEvent.Final>().map { it.text })
        assertEquals("one two", events.transcript())
    }

    @Test fun `silence gives no events`() = runBlocking {
        val events = backend(FakeDecoder(emptyList())).recognize(audio(3)).toList()
        assertEquals(emptyList<AsrEvent>(), events)
    }

    @Test fun `the decoder is closed when the caller stops early`() = runBlocking {
        val decoder = FakeDecoder(listOf("a", "b", "c"))
        backend(decoder).recognize(audio(3)).take(1).toList()
        assertEquals(1, decoder.closed)
    }

    @Test fun `a model that can't load fails with its reason`() = runBlocking {
        val failing = SherpaStreamingBackend({ throw IOException("no model") }, ready = { false }, setUpHint = "Set it up")
        assertEquals("Set it up", failing.unavailableReason())
        try {
            failing.recognize(audio(1)).toList()
            fail("expected a failure")
        } catch (e: AsrException) {
            assertEquals("no model", e.message)
        }
    }
}
