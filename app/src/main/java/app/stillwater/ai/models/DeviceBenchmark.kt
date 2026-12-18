package app.stillwater.ai.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ceil

/** One reading of the phone's state; null where the phone doesn't report it. */
data class DeviceSample(
    /** Wall clock, milliseconds. */
    val atMs: Long,
    /** CPU time this process has used, milliseconds (all threads, all cores). */
    val cpuMs: Long,
    /** This process's proportional set size, kilobytes. */
    val pssKb: Long? = null,
    /** Battery current, microamps (Android: negative while discharging on most phones). */
    val batteryMicroAmps: Long? = null,
    val batteryPercent: Int? = null,
    /** Android's thermal status, 0 (none) to 6 (shutdown); Android 10+. */
    val thermalStatus: Int? = null,
)

/** Reads [DeviceSample]s (a port: Android's `Debug`, `BatteryManager` and `PowerManager` on a phone, fakes in tests). */
fun interface DeviceProbe {
    fun sample(): DeviceSample
}

/**
 * Repeated model work for [DeviceBenchmark]: [open] loads the model once, [runOnce] is one unit (recognise a clip,
 * synthesise a sentence, write a short reply) and must stop promptly when cancelled, [close] frees it.
 */
interface BenchmarkWorkload {
    val name: String
    val priority: JobPriority
    suspend fun open() {}
    suspend fun runOnce()
    suspend fun close() {}
}

/**
 * Workloads that run at the same time. With [prioritised] they go through an [OnDeviceScheduler] as the app does
 * (#95): voice on its raised-priority threads holding a voice lease, chat holding a chat lease, and background work
 * stepping aside (cancelled, then waiting) while either is busy. Without it everything runs on the same threads
 * with no leases, which is how the phone would behave without the scheduler.
 */
data class BenchmarkScenario(val name: String, val workloads: List<BenchmarkWorkload>, val prioritised: Boolean)

data class WorkloadResult(
    val name: String,
    val priority: JobPriority,
    /** Duration of each completed [BenchmarkWorkload.runOnce], milliseconds. */
    val millis: List<Long>,
    /** Runs a voice or chat lease cancelled (background only). */
    val yielded: Int = 0,
    val failures: Int = 0,
    val firstError: String? = null,
)

data class ScenarioResult(
    val scenario: String,
    val prioritised: Boolean,
    val wallMs: Long,
    val workloads: List<WorkloadResult>,
    val samples: List<DeviceSample>,
) {
    /** Average CPU use over the run in percent of one core (400 % = four cores busy). */
    val cpuPercent: Double? get() {
        val first = samples.firstOrNull() ?: return null
        val last = samples.last()
        val wall = last.atMs - first.atMs
        return if (wall <= 0) null else (last.cpuMs - first.cpuMs) * 100.0 / wall
    }
    val peakPssKb: Long? get() = samples.mapNotNull { it.pssKb }.maxOrNull()
    /** Mean battery current, milliamps, as reported (sign as the phone reports it). */
    val meanBatteryMilliAmps: Double? get() = samples.mapNotNull { it.batteryMicroAmps }.takeIf { it.isNotEmpty() }?.average()?.div(1_000)
    val batteryDrop: Int? get() {
        val levels = samples.mapNotNull { it.batteryPercent }
        return if (levels.size < 2) null else levels.first() - levels.last()
    }
    val maxThermalStatus: Int? get() = samples.mapNotNull { it.thermalStatus }.maxOrNull()
}

/**
 * Measures memory, CPU, battery and thermal impact of on-device models running together, and how long voice work
 * takes while they do (#95). The model work itself only means something on a phone (the debug
 * `DeviceBenchmarkActivity` runs it); the JVM tests drive it with fake workloads and a fake probe.
 */
class DeviceBenchmark(
    private val probe: DeviceProbe,
    private val durationMs: Long,
    private val sampleEveryMs: Long = 1_000,
    /** Pause between scenarios so heat from one doesn't throttle the next. */
    private val coolDownMs: Long = 0,
    /** Where workloads run when not prioritised (and chat or background work always runs). */
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val newScheduler: () -> OnDeviceScheduler = { OnDeviceScheduler() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun runAll(scenarios: List<BenchmarkScenario>, onProgress: (String) -> Unit = {}): List<ScenarioResult> =
        scenarios.mapIndexed { i, scenario ->
            if (i > 0 && coolDownMs > 0) {
                onProgress("Cooling down for ${coolDownMs / 1_000} s…")
                delay(coolDownMs)
            }
            onProgress("${scenario.name}…")
            run(scenario).also { r -> onProgress(summaryLine(r)) }
        }

    suspend fun run(scenario: BenchmarkScenario): ScenarioResult {
        val scheduler = newScheduler()
        val opened = mutableListOf<BenchmarkWorkload>()
        try {
            for (w in scenario.workloads) {
                w.open()
                opened += w
            }
            val samples = mutableListOf<DeviceSample>()
            val start = clock()
            val deadline = start + durationMs
            val results = coroutineScope {
                val sampler = launch {
                    while (isActive) {
                        samples += probe.sample()
                        delay(sampleEveryMs)
                    }
                }
                val runs = scenario.workloads.map { w ->
                    async { loop(w, scheduler, scenario.prioritised, deadline) }
                }
                val done = runs.map { it.await() }
                sampler.cancel()
                done
            }
            samples += probe.sample()
            return ScenarioResult(scenario.name, scenario.prioritised, clock() - start, results, samples)
        } finally {
            withContext(NonCancellable) { opened.forEach { runCatching { it.close() } } }
        }
    }

    private suspend fun loop(w: BenchmarkWorkload, scheduler: OnDeviceScheduler, prioritised: Boolean, deadline: Long): WorkloadResult {
        val millis = mutableListOf<Long>()
        var yielded = 0
        var failures = 0
        var firstError: String? = null
        val dispatcher = if (prioritised && w.priority == JobPriority.VOICE) scheduler.voiceDispatcher else workDispatcher
        val stepAside = scheduler.mustYield(w.priority)
        suspend fun timed(): Long {
            val began = clock()
            withContext(dispatcher) { w.runOnce() }
            return clock() - began
        }
        while (clock() < deadline) {
            try {
                when {
                    !prioritised -> millis += timed()
                    w.priority == JobPriority.BACKGROUND -> {
                        stepAside.first { !it }
                        if (clock() >= deadline) break
                        val took = runUnlessRecording(stepAside) { timed() }
                        if (took == null) yielded++ else millis += took
                    }
                    else -> millis += scheduler.hold(w.priority) { timed() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                if (firstError == null) firstError = e.message ?: e::class.java.simpleName
                if (failures >= MAX_FAILURES) break
            }
        }
        return WorkloadResult(w.name, w.priority, millis, yielded, failures, firstError)
    }

    companion object {
        /** A workload that keeps failing stops early instead of filling the run with errors. */
        const val MAX_FAILURES = 3

        val THERMAL_NAMES = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")

        /** The [p]th percentile (0–100) of [values], nearest rank; null when empty. */
        fun percentile(values: List<Long>, p: Int): Long? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            val rank = ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }

        fun summaryLine(r: ScenarioResult): String = buildString {
            append(r.scenario).append(": ")
            append(r.workloads.joinToString { w ->
                "${w.name} ${w.millis.size}× p50 ${percentile(w.millis, 50) ?: "–"} ms"
            })
        }

        /** A Markdown report: one row per scenario for the phone, then one row per workload. */
        fun report(results: List<ScenarioResult>, device: String, durationMs: Long): String = buildString {
            appendLine("# On-device model benchmark")
            appendLine()
            appendLine("$device. ${durationMs / 1_000} s per scenario.")
            appendLine()
            appendLine("| Scenario | Priorities | CPU (% of a core) | Peak memory (MB) | Battery (mA) | Battery drop (%) | Thermal |")
            appendLine("|---|---|---|---|---|---|---|")
            for (r in results) {
                appendLine(
                    "| ${r.scenario} | ${if (r.prioritised) "voice first" else "none"} | ${r.cpuPercent?.let { f0(it) } ?: "–"} | " +
                        "${r.peakPssKb?.let { f0(it / 1024.0) } ?: "–"} | ${r.meanBatteryMilliAmps?.let { f0(it) } ?: "–"} | " +
                        "${r.batteryDrop ?: "–"} | ${r.maxThermalStatus?.let { THERMAL_NAMES.getOrElse(it) { s -> "$s" } } ?: "–"} |",
                )
            }
            appendLine()
            appendLine("| Scenario | Workload | Runs | Median (ms) | p95 (ms) | Max (ms) | Stepped aside | Failures |")
            appendLine("|---|---|---|---|---|---|---|---|")
            for (r in results) for (w in r.workloads) {
                appendLine(
                    "| ${r.scenario} | ${w.name} | ${w.millis.size} | ${percentile(w.millis, 50) ?: "–"} | " +
                        "${percentile(w.millis, 95) ?: "–"} | ${w.millis.maxOrNull() ?: "–"} | " +
                        "${if (w.priority == JobPriority.BACKGROUND && r.prioritised) w.yielded.toString() else "–"} | " +
                        "${if (w.failures == 0) "0" else "${w.failures} (${w.firstError})"} |",
                )
            }
        }

        private fun f0(v: Double) = String.format(Locale.ROOT, "%.0f", v)
    }
}
