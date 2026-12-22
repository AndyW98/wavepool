package app.stillwater.ai.models

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * [ModelPreparation.SHERPA_ARCHIVE]: extracts a sherpa-onnx streaming transducer release (`.tar.bz2`) into the
 * folder of the installed file. Only the int8 encoder, decoder and joiner, `tokens.txt` and the test clips are
 * kept, renamed to the names the engine loads (`encoder.int8.onnx` …, see `SHERPA_MODEL_FILES`). Files are
 * extracted into a staging folder that is renamed into place only when complete, so a half-extracted model never
 * counts as ready.
 */
object SherpaArchive {
    /** Archive entry name (after the top folder) → installed name; any other entry is skipped. */
    internal fun installedName(entry: String): String? {
        val name = entry.substringAfter('/', "")
        return when {
            name == "tokens.txt" -> "tokens.txt"
            name.startsWith("encoder-") && name.endsWith(".int8.onnx") -> "encoder.int8.onnx"
            name.startsWith("decoder-") && name.endsWith(".int8.onnx") -> "decoder.int8.onnx"
            name.startsWith("joiner-") && name.endsWith(".int8.onnx") -> "joiner.int8.onnx"
            name == "test_wavs/trans.txt" -> "test_wavs/trans.txt"
            name.startsWith("test_wavs/") && name.endsWith(".wav") && '/' !in name.removePrefix("test_wavs/") &&
                !name.removePrefix("test_wavs/").startsWith(".") -> name
            else -> null
        }
    }

    /** The files a usable model must have. */
    internal val REQUIRED = setOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")

    /** Extracts [archive] (a `.tar.bz2` stream of [totalBytes]) so that [out] is the installed file. */
    @Throws(IOException::class)
    fun extract(archive: InputStream, totalBytes: Long, out: File, onProgress: (Float) -> Unit, isCancelled: () -> Boolean) {
        installFolder(out) { staging ->
            val seen = unpack(archive, totalBytes, staging, onProgress, isCancelled, ::installedName)
            val missing = REQUIRED - seen
            if (missing.isNotEmpty()) throw IOException("The model archive has no ${missing.sorted().joinToString()}")
        }
    }

    /** Extracts the entries of [archive] that [nameOf] names into [target]; returns their names. */
    internal fun unpack(
        archive: InputStream, totalBytes: Long, target: File, onProgress: (Float) -> Unit, isCancelled: () -> Boolean,
        nameOf: (String) -> String?,
    ): Set<String> {
        val counting = CountingInputStream(archive)
        val seen = mutableSetOf<String>()
        TarArchiveInputStream(BZip2CompressorInputStream(counting.buffered())).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                if (isCancelled()) throw IOException("Cancelled")
                if (!entry.isFile) continue
                val name = nameOf(entry.name) ?: continue
                val file = File(target, name)
                file.parentFile?.mkdirs()
                file.outputStream().use { tar.copyTo(it) }
                seen += name
                if (totalBytes > 0) onProgress((counting.count.toFloat() / totalBytes).coerceIn(0f, 1f))
            }
        }
        return seen
    }

    /** Fills a staging folder with [fill], then makes it the folder of [out], which must be one of its files. */
    internal fun installFolder(out: File, fill: (File) -> Unit) {
        val dir = out.parentFile ?: throw IOException("No folder for the model")
        val staging = File(dir.parentFile, ".${dir.name}.extracting").apply { deleteRecursively(); mkdirs() }
        try {
            fill(staging)
            if (!File(staging, out.name).isFile) throw IOException("The model archive has no ${out.name}")
            dir.deleteRecursively()
            if (!staging.renameTo(dir)) throw IOException("Can't install the model files")
            if (!out.isFile) throw IOException("Can't install the model files")
        } finally {
            staging.deleteRecursively()
        }
    }

    /** The [ModelPreparer] for [ModelPreparation.SHERPA_ARCHIVE]. */
    val preparer = ModelPreparer { downloads, out, onProgress, isCancelled ->
        val archive = downloads.single()
        archive.inputStream().use { extract(it, archive.length(), out, onProgress, isCancelled) }
    }

    private class CountingInputStream(private val source: InputStream) : InputStream() {
        var count = 0L
            private set

        override fun read(): Int = source.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = source.read(b, off, len).also { if (it > 0) count += it }
        override fun close() = source.close()
    }
}
