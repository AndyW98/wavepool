package app.stillwater.ai.speech

import app.stillwater.ai.models.DeviceSample
import java.util.Locale

/**
 * How one voice model did on this phone reading [VOICE_SAMPLE] (#163), measured by [OnDeviceReadAloud.measure].
 * Times are milliseconds.
 */
internal data class VoiceMeasurement(
    val voice: OnDeviceVoice,
    /** Loading the model. */
    val loadMs: Long,
    /** Making the first sentence right after loading; with [loadMs], the wait before the first sound. */
    val firstSentenceMs: Long,
    /** Making the same first sentence again with the model warm. */
    val warmFirstSentenceMs: Long,
    /** Making the whole sample with the model warm. */
    val warmMs: Long,
    /** How long the sample's audio lasts. */
    val audioMs: Long,
    val samples: List<DeviceSample>,
) {
    val coldFirstAudioMs: Long get() = loadMs + firstSentenceMs

    /** Time to make the audio divided by its length: below 1 it keeps ahead of playback. */
    val realTimeFactor: Double? get() = if (audioMs > 0) warmMs.toDouble() / audioMs else null

    /** The app's highest memory use while measuring, and how much of it came on top of the first reading. */
    val peakMemoryMb: Long? get() = samples.mapNotNull { it.pssKb }.maxOrNull()?.div(1_024)
    val addedMemoryMb: Long? get() = samples.mapNotNull { it.pssKb }.let { p -> if (p.isEmpty()) null else (p.max() - p.first()) / 1_024 }

    /** Average CPU use in percent of one core. */
    val cpuPercent: Long? get() {
        val first = samples.firstOrNull() ?: return null
        val wall = samples.last().atMs - first.atMs
        return if (wall <= 0) null else (samples.last().cpuMs - first.cpuMs) * 100 / wall
    }

    /** "First sound 1.2 s (0.4 s once loaded) · 0.31× real time · +180 MB memory". */
    val summary: String
        get() = listOfNotNull(
            "First sound ${seconds(coldFirstAudioMs)} (${seconds(warmFirstSentenceMs)} once loaded)",
            realTimeFactor?.let { "%.2f× real time".format(Locale.ROOT, it) },
            addedMemoryMb?.let { "+$it MB memory" },
            cpuPercent?.let { "$it% CPU" },
        ).joinToString(" · ")

    companion object {
        private fun seconds(ms: Long) = "%.1f s".format(Locale.ROOT, ms / 1_000.0)

        /** A Markdown table to copy into the review notes; [device] names the phone. */
        fun report(results: List<VoiceMeasurement>, device: String): String = buildString {
            appendLine("On-device voices on $device")
            appendLine()
            appendLine("Sample: \"$VOICE_SAMPLE\" CPU is in percent of one core.")
            appendLine()
            appendLine("| Model | Voice | Load (ms) | First sound, cold (ms) | First sound, warm (ms) | Whole sample (ms) | Audio (ms) | Real-time factor | Peak memory (MB) | Added memory (MB) | CPU (%) |")
            appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
            for (r in results) {
                val model = OnDeviceVoices.of(r.voice.model)
                appendLine(
                    "| ${model.name} | ${model.labelOf(r.voice.voice)} | ${r.loadMs} | ${r.coldFirstAudioMs} | ${r.warmFirstSentenceMs} | " +
                        "${r.warmMs} | ${r.audioMs} | ${r.realTimeFactor?.let { "%.2f".format(Locale.ROOT, it) } ?: "–"} | " +
                        "${r.peakMemoryMb ?: "–"} | ${r.addedMemoryMb ?: "–"} | ${r.cpuPercent ?: "–"} |",
                )
            }
        }
    }
}
