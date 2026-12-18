package app.stillwater.ai.speech.asr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import java.util.Locale

/** A recorded utterance to recognise, with what was said ([reference]) when known, for the word error rate. */
class BenchmarkClip(val name: String, val pcm: FloatArray, val reference: String?) {
    val durationMs: Long get() = pcm.size * 1000L / ASR_SAMPLE_RATE
}

/** One backend on one clip. Times are milliseconds; null when not measured or not applicable. */
data class AsrRunResult(
    val backend: AsrBackendId,
    val clip: String,
    val audioMs: Long,
    /** From the first audio sent to the first partial (or final) result. */
    val firstResultMs: Long?,
    /** From the last audio sent to the last final result: what a speaker waits for after they stop. */
    val finalAfterEndMs: Long?,
    /** Wall time of the whole run. */
    val totalMs: Long,
    val partials: Int,
    val transcript: String,
    /** Word error rate against the clip's reference (0 is perfect), or null without one. */
    val wordErrorRate: Double?,
    /** CPU time this app's process used during the run; other apps' recognition services don't count here. */
    val cpuMs: Long?,
    /** Whether the backend says it keeps audio on the phone. */
    val offline: Boolean,
    /** Whether the phone had a network connection during the run (run in airplane mode to test offline use). */
    val networkUp: Boolean?,
    val error: String? = null,
)

/**
 * Measures [SpeechRecognitionBackend]s on the same clips (#72): latency to the first partial result, latency after
 * the speaker stops, word error rate, and CPU time. Audio is fed in [chunkMs] chunks at real-time pace (as a
 * microphone would deliver it) unless [realTime] is false. Clocks and meters are injected so the logic runs in
 * JVM tests; the numbers themselves only mean something on a phone.
 */
class AsrBenchmark(
    private val chunkMs: Int = 100,
    private val realTime: Boolean = true,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** This process's CPU time in milliseconds (`Process.getElapsedCpuTime()` on Android), or null. */
    private val cpuMs: () -> Long? = { null },
    private val networkUp: () -> Boolean? = { null },
) {
    suspend fun run(backend: SpeechRecognitionBackend, clip: BenchmarkClip, language: String? = null): AsrRunResult {
        val chunkSamples = ASR_SAMPLE_RATE * chunkMs / 1000
        val chunks = chunked(clip.pcm, chunkSamples)
        val cpuBefore = cpuMs()
        val network = networkUp()
        val start = clockMs()
        var audioEnd: Long? = null
        var firstResult: Long? = null
        var lastFinal: Long? = null
        var partials = 0
        val audio = flow {
            for ((index, chunk) in chunks.withIndex()) {
                if (realTime && index > 0) delay(chunkMs.toLong())
                emit(chunk)
            }
            audioEnd = clockMs()
        }
        fun result(events: List<AsrEvent>, error: String?): AsrRunResult {
            val end = clockMs()
            val transcript = events.transcript()
            return AsrRunResult(
                backend = backend.id,
                clip = clip.name,
                audioMs = clip.durationMs,
                firstResultMs = firstResult?.let { it - start },
                finalAfterEndMs = lastFinal?.let { final -> (final - (audioEnd ?: final)).coerceAtLeast(0) },
                totalMs = end - start,
                partials = partials,
                transcript = transcript,
                wordErrorRate = if (error == null) clip.reference?.let { wordErrorRate(it, transcript) } else null,
                cpuMs = cpuBefore?.let { before -> cpuMs()?.let { it - before } },
                offline = backend.capabilities.offline,
                networkUp = network,
                error = error,
            )
        }
        val events = mutableListOf<AsrEvent>()
        return try {
            backend.recognize(audio, language).onEach { event ->
                val now = clockMs()
                if (firstResult == null) firstResult = now
                when (event) {
                    is AsrEvent.Partial -> partials++
                    is AsrEvent.Final -> lastFinal = now
                }
                events += event
            }.toList()
            result(events, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            result(events, e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        /** A Markdown report: one row per run, then the mean per backend over the runs that succeeded. */
        fun report(results: List<AsrRunResult>, device: String? = null, load: String? = null): String = buildString {
            appendLine("# Speech recognition benchmark")
            appendLine()
            device?.let { appendLine("Device: $it  ") }
            appendLine("Concurrent load: ${load ?: "none"}")
            appendLine()
            appendLine("| Backend | Clip | Audio s | First result ms | After end ms | Total ms | Partials | WER | CPU ms | Offline | Network | Transcript / error |")
            appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|")
            for (r in results) {
                appendLine(
                    "| ${r.backend.label} | ${r.clip} | ${seconds(r.audioMs)} | ${r.firstResultMs ?: "–"} | ${r.finalAfterEndMs ?: "–"} | " +
                        "${r.totalMs} | ${r.partials} | ${r.wordErrorRate?.let(::percent) ?: "–"} | ${r.cpuMs ?: "–"} | " +
                        "${if (r.offline) "yes" else "no"} | ${r.networkUp?.let { if (it) "up" else "off" } ?: "?"} | " +
                        "${cell(r.error?.let { "**Failed:** $it" } ?: r.transcript)} |",
                )
            }
            appendLine()
            appendLine("## Mean per backend")
            appendLine()
            appendLine("| Backend | Runs ok | First result ms | After end ms | WER | CPU ms per audio s |")
            appendLine("|---|---|---|---|---|---|")
            for ((backend, runs) in results.groupBy { it.backend }) {
                val ok = runs.filter { it.error == null }
                val cpuPerSecond = ok.mapNotNull { r -> r.cpuMs?.takeIf { r.audioMs > 0 }?.let { it * 1000.0 / r.audioMs } }
                appendLine(
                    "| ${backend.label} | ${ok.size}/${runs.size} | ${mean(ok.mapNotNull { it.firstResultMs?.toDouble() })} | " +
                        "${mean(ok.mapNotNull { it.finalAfterEndMs?.toDouble() })} | " +
                        "${ok.mapNotNull { it.wordErrorRate }.takeIf { it.isNotEmpty() }?.average()?.let(::percent) ?: "–"} | " +
                        "${mean(cpuPerSecond)} |",
                )
            }
        }

        private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.1f", ms / 1000.0)
        private fun percent(rate: Double) = String.format(Locale.ROOT, "%.1f%%", rate * 100)
        private fun mean(values: List<Double>) = if (values.isEmpty()) "–" else String.format(Locale.ROOT, "%.0f", values.average())
        private fun cell(text: String) = text.replace("|", "\\|").replace("\n", " ")
    }
}

/** Words for scoring: lower case, without punctuation (apostrophes inside words stay). */
internal fun scoringWords(text: String): List<String> =
    text.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}'\\s]"), " ")
        .split(Regex("\\s+"))
        .map { it.trim('\'') }
        .filter { it.isNotEmpty() }

/** (substitutions + deletions + insertions) / reference words; an empty reference scores 0 only for an empty guess. */
fun wordErrorRate(reference: String, hypothesis: String): Double {
    val ref = scoringWords(reference)
    val hyp = scoringWords(hypothesis)
    if (ref.isEmpty()) return if (hyp.isEmpty()) 0.0 else 1.0
    var previous = IntArray(hyp.size + 1) { it }
    for (i in 1..ref.size) {
        val current = IntArray(hyp.size + 1)
        current[0] = i
        for (j in 1..hyp.size) {
            val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
            current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
        }
        previous = current
    }
    return previous[hyp.size].toDouble() / ref.size
}
