package app.stillwater.ai.speech.asr

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads a PCM WAV file that is 16 kHz, mono and 16-bit (what every backend is fed) as floats in [-1, 1]. Other
 * formats fail with an [IOException] that says what the file is, rather than being misread.
 */
@Throws(IOException::class)
fun readWav16kMono(bytes: ByteArray): FloatArray {
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun tag(at: Int) = if (at + 4 <= bytes.size) String(bytes, at, 4, Charsets.US_ASCII) else ""
    if (tag(0) != "RIFF" || tag(8) != "WAVE") throw IOException("Not a WAV file")
    var at = 12
    var format: Triple<Int, Int, Int>? = null // encoding, channels, rate
    var bits = 0
    while (at + 8 <= bytes.size) {
        val id = tag(at)
        val size = buffer.getInt(at + 4).toLong() and 0xffffffffL
        val body = at + 8
        if (id == "fmt " && body + 16 <= bytes.size) {
            format = Triple(buffer.getShort(body).toInt() and 0xffff, buffer.getShort(body + 2).toInt(), buffer.getInt(body + 4))
            bits = buffer.getShort(body + 14).toInt()
        } else if (id == "data") {
            val (encoding, channels, rate) = format ?: throw IOException("The WAV file has no format")
            if (encoding != 1 || bits != 16) throw IOException("The WAV file isn't 16-bit PCM")
            if (channels != 1 || rate != ASR_SAMPLE_RATE) throw IOException("The WAV file is $rate Hz with $channels channel(s), not 16 kHz mono")
            val end = minOf(bytes.size.toLong(), body + size).toInt()
            return FloatArray((end - body) / 2) { buffer.getShort(body + it * 2) / 32768f }
        }
        at = body + size.toInt() + (size and 1L).toInt()
    }
    throw IOException("The WAV file has no audio")
}

/** sherpa-onnx's `trans.txt` lines ("0.wav AFTER EARLY NIGHTFALL …") as file name → what was said. */
fun parseTranscripts(text: String): Map<String, String> = text.lines()
    .map { it.trim() }
    .filter { it.isNotEmpty() && ' ' in it }
    .associate { it.substringBefore(' ') to it.substringAfter(' ').trim() }

/**
 * The clips to benchmark: each WAV in [files], with what was said from a `<name>.txt` beside it or from a
 * `trans.txt` in its folder (none: no word error rate). A file that can't be used is reported in [skipped].
 */
fun loadBenchmarkClips(files: List<File>, skipped: (String) -> Unit = {}): List<BenchmarkClip> = files.mapNotNull { file ->
    try {
        val pcm = readWav16kMono(file.readBytes())
        val sidecar = File(file.parentFile, file.nameWithoutExtension + ".txt")
        val reference = sidecar.takeIf { it.isFile }?.readText()?.trim()
            ?: File(file.parentFile, "trans.txt").takeIf { it.isFile }?.let { parseTranscripts(it.readText())[file.name] }
        BenchmarkClip(file.name, pcm, reference)
    } catch (e: IOException) {
        skipped("${file.name}: ${e.message}")
        null
    }
}
