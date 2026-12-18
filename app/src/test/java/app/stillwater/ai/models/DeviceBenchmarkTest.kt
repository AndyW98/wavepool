package app.stillwater.ai.models

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceBenchmarkTest {

    private class Fake(
        override val name: String,
        override val priority: JobPriority,
        private val ms: Long,
        private val fail: Boolean = false,
    ) : BenchmarkWorkload {
        var opened = 0
        var closed = 0
        override suspend fun open() { opened++ }
        override suspend fun runOnce() {
            delay(ms)
            if (fail) error("model missing")
        }
        override suspend fun close() { closed++ }
    }

    private fun TestScope.benchmark(probe: DeviceProbe = DeviceProbe { DeviceSample(testScheduler.currentTime, 0) }) =
        StandardTestDispatcher(testScheduler).let { d ->
            DeviceBenchmark(
                probe, durationMs = 10_000, sampleEveryMs = 1_000, workDispatcher = d,
                newScheduler = { OnDeviceScheduler(d) }, clock = { testScheduler.currentTime },
            )
        }

    @Test fun `without priorities every workload keeps running and is timed`() = runTest {
        val voice = Fake("ASR", JobPriority.VOICE, 500)
        val chat = Fake("LLM", JobPriority.CHAT, 1_000)
        val background = Fake("Transcribe", JobPriority.BACKGROUND, 2_000)
        val r = benchmark().run(BenchmarkScenario("All", listOf(voice, chat, background), prioritised = false))
        assertEquals(20, r.workloads[0].millis.size)
        assertEquals(10, r.workloads[1].millis.size)
        assertEquals(5, r.workloads[2].millis.size)
        assertEquals(listOf(500L), r.workloads[0].millis.distinct())
        assertEquals(listOf(1, 1, 1), listOf(voice, chat, background).map { it.opened })
        assertEquals(listOf(1, 1, 1), listOf(voice, chat, background).map { it.closed })
    }

    @Test fun `with priorities background work steps aside while voice runs`() = runTest {
        val voice = Fake("ASR", JobPriority.VOICE, 500)
        val background = Fake("Transcribe", JobPriority.BACKGROUND, 2_000)
        val r = benchmark().run(BenchmarkScenario("Voice first", listOf(voice, background), prioritised = true))
        assertEquals(20, r.workloads[0].millis.size)
        assertTrue(r.workloads[1].millis.isEmpty())
        assertEquals(1, background.closed)
    }

    @Test fun `with priorities background work runs when nothing more urgent is busy`() = runTest {
        val background = Fake("Transcribe", JobPriority.BACKGROUND, 2_000)
        val r = benchmark().run(BenchmarkScenario("Alone", listOf(background), prioritised = true))
        assertEquals(5, r.workloads.single().millis.size)
        assertEquals(0, r.workloads.single().yielded)
    }

    @Test fun `a failing workload stops after a few errors and reports the first`() = runTest {
        val r = benchmark().run(BenchmarkScenario("Broken", listOf(Fake("TTS", JobPriority.VOICE, 10, fail = true)), prioritised = true))
        val w = r.workloads.single()
        assertEquals(DeviceBenchmark.MAX_FAILURES, w.failures)
        assertEquals("model missing", w.firstError)
    }

    @Test fun `samples give CPU, memory, battery and thermal figures`() = runTest {
        var n = 0
        val probe = DeviceProbe {
            n++
            DeviceSample(
                atMs = testScheduler.currentTime, cpuMs = testScheduler.currentTime * 2, pssKb = 100_000L + n * 1024,
                batteryMicroAmps = -400_000, batteryPercent = 80 - testScheduler.currentTime.toInt() / 5_000, thermalStatus = if (n > 5) 2 else 0,
            )
        }
        val r = benchmark(probe).run(BenchmarkScenario("Idle", listOf(Fake("LLM", JobPriority.CHAT, 1_000)), prioritised = false))
        assertEquals(200.0, r.cpuPercent!!, 0.01)
        assertEquals(100_000L + n * 1024, r.peakPssKb)
        assertEquals(-400.0, r.meanBatteryMilliAmps!!, 0.01)
        assertEquals(2, r.batteryDrop)
        assertEquals(2, r.maxThermalStatus)
    }

    @Test fun `percentiles use the nearest rank`() {
        val values = (1L..20L).toList().shuffled()
        assertEquals(10L, DeviceBenchmark.percentile(values, 50))
        assertEquals(19L, DeviceBenchmark.percentile(values, 95))
        assertEquals(1L, DeviceBenchmark.percentile(listOf(1L), 95))
        assertNull(DeviceBenchmark.percentile(emptyList(), 50))
    }

    @Test fun `the report has a row per scenario and per workload`() = runTest {
        val b = benchmark()
        val results = b.runAll(
            listOf(
                BenchmarkScenario("Voice + chat", listOf(Fake("ASR", JobPriority.VOICE, 500), Fake("LLM", JobPriority.CHAT, 1_000)), false),
                BenchmarkScenario("Voice + background", listOf(Fake("ASR", JobPriority.VOICE, 500), Fake("Transcribe", JobPriority.BACKGROUND, 1_000)), true),
            ),
        )
        val report = DeviceBenchmark.report(results, "Pixel Test, Android 17", 10_000)
        assertTrue(report, report.contains("Pixel Test, Android 17. 10 s per scenario."))
        assertTrue(report, report.contains("| Voice + chat | none |"))
        assertTrue(report, report.contains("| Voice + background | voice first |"))
        assertTrue(report, report.contains("| Voice + chat | ASR | 20 | 500 | 500 | 500 | – | 0 |"))
        assertTrue(report, report.contains("| Voice + background | Transcribe | 0 |"))
    }
}
