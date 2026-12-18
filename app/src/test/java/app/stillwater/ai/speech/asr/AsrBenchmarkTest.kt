package app.stillwater.ai.speech.asr

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrBenchmarkTest {

    /** Emits a partial after the first chunk and a final [finalDelayMs] after the audio ends. */
    private class FakeBackend(
        private val finalText: String,
        private val finalDelayMs: Long = 300,
        private val fail: String? = null,
        override val id: AsrBackendId = AsrBackendId.SHERPA_STREAMING,
    ) : SpeechRecognitionBackend {
        override val capabilities = AsrCapabilities(partialResults = true, offline = true)
        override suspend fun unavailableReason(): String? = null
        override fun recognize(audio: Flow<FloatArray>, language: String?): Flow<AsrEvent> = flow {
            var first = true
            audio.collect {
                if (first) {
                    first = false
                    delay(50)
                    emit(AsrEvent.Partial("partial"))
                }
            }
            fail?.let { throw AsrException(it) }
            delay(finalDelayMs)
            emit(AsrEvent.Final(finalText))
        }
    }

    private fun TestScope.benchmark(cpu: () -> Long? = { null }) =
        AsrBenchmark(chunkMs = 100, clockMs = { currentTime }, cpuMs = cpu, networkUp = { false })

    /** One second of audio. */
    private val clip = BenchmarkClip("one", FloatArray(ASR_SAMPLE_RATE), "the quick brown fox")

    @Test fun `latencies are measured from the first audio and from the end of the audio`() = runTest {
        var cpu = 1_000L
        val result = benchmark(cpu = { cpu.also { cpu += 250 } }).run(FakeBackend("the quick brown fox", finalDelayMs = 300), clip)
        assertEquals(1000L, result.audioMs)
        assertEquals(50L, result.firstResultMs)
        // Ten 100 ms chunks at real-time pace: the last is sent at 900 ms (+50 ms for the partial), the final 300 ms later.
        assertEquals(300L, result.finalAfterEndMs)
        assertEquals(1, result.partials)
        assertEquals(0.0, result.wordErrorRate!!, 0.0)
        assertEquals(250L, result.cpuMs)
        assertEquals(false, result.networkUp)
        assertNull(result.error)
    }

    @Test fun `without real time the audio is sent at once`() = runTest {
        val fast = AsrBenchmark(chunkMs = 100, realTime = false, clockMs = { currentTime })
        val result = fast.run(FakeBackend("x", finalDelayMs = 10), clip)
        assertEquals(60L, result.totalMs)
    }

    @Test fun `a failure is recorded, not thrown, and has no word error rate`() = runTest {
        val result = benchmark().run(FakeBackend("x", fail = "network error"), clip)
        assertEquals("network error", result.error)
        assertNull(result.wordErrorRate)
        assertEquals(1, result.partials)
    }

    @Test fun `the report has a row per run and a mean per backend`() = runTest {
        val b = benchmark()
        val results = listOf(
            b.run(FakeBackend("the quick brown fox"), clip),
            b.run(FakeBackend("the quick brown box", id = AsrBackendId.WHISPER), clip),
            b.run(FakeBackend("x", fail = "busy | twice", id = AsrBackendId.WHISPER), clip),
        )
        val report = AsrBenchmark.report(results, device = "Pixel", load = null)
        assertTrue(report, "| sherpa-onnx streaming | one | 1.0 | 50 | 300 |" in report)
        assertTrue(report, "25.0%" in report)
        assertTrue(report, "**Failed:** busy \\| twice" in report)
        assertTrue(report, "| Whisper (whisper.cpp) | 1/2 |" in report)
        assertTrue(report, "Concurrent load: none" in report)
    }

    @Test fun `word error rate counts substitutions, deletions and insertions`() {
        assertEquals(0.0, wordErrorRate("Hello, world!", "hello world"), 0.0)
        assertEquals(0.5, wordErrorRate("hello world", "hello"), 0.0)
        assertEquals(0.5, wordErrorRate("hello world", "hello word"), 0.0)
        assertEquals(2.0, wordErrorRate("hi", "hi there friend"), 0.0) // insertions can push it past 100%
        assertEquals(0.0, wordErrorRate("it's", "IT'S"), 0.0)
        assertEquals(1.0, wordErrorRate("", "noise"), 0.0)
        assertEquals(0.0, wordErrorRate("", ""), 0.0)
    }

    @Test fun `chunks split audio without losing samples`() {
        val parts = chunked(FloatArray(2500) { it.toFloat() }, 1000)
        assertEquals(listOf(1000, 1000, 500), parts.map { it.size })
        assertEquals(2499f, parts.last().last())
    }
}
