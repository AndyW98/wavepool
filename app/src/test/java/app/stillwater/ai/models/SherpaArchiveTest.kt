package app.stillwater.ai.models

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class SherpaArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private val top = "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"

    private fun archive(names: List<String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
            for (name in names) {
                val body = "content of $name".toByteArray()
                tar.putArchiveEntry(TarArchiveEntry("$top/$name").apply { size = body.size.toLong() })
                tar.write(body)
                tar.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    private val release = listOf(
        "tokens.txt", "encoder-epoch-99-avg-1.int8.onnx", "decoder-epoch-99-avg-1.int8.onnx", "joiner-epoch-99-avg-1.int8.onnx",
        "encoder-epoch-99-avg-1.onnx", "decoder-epoch-99-avg-1.onnx", "joiner-epoch-99-avg-1.onnx", "README.md",
        "export-onnx-en-20M.sh", "test_wavs/0.wav", "test_wavs/8k.wav", "test_wavs/trans.txt",
    )

    @Test fun `only the int8 model, tokens and test clips are kept, under the engine's names`() {
        val out = File(tmp.root, "models/sherpa-zipformer-en-20m/tokens.txt")
        val bytes = archive(release)
        val progress = mutableListOf<Float>()
        SherpaArchive.extract(ByteArrayInputStream(bytes), bytes.size.toLong(), out, { progress += it }) { false }
        val dir = out.parentFile!!
        assertEquals(
            listOf("decoder.int8.onnx", "encoder.int8.onnx", "joiner.int8.onnx", "test_wavs/0.wav", "test_wavs/8k.wav", "test_wavs/trans.txt", "tokens.txt"),
            dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.sorted().toList(),
        )
        assertEquals("content of encoder-epoch-99-avg-1.int8.onnx", File(dir, "encoder.int8.onnx").readText())
        assertTrue(progress.isNotEmpty() && progress.all { it in 0f..1f })
        assertFalse("no staging folder is left", File(tmp.root, "models/.sherpa-zipformer-en-20m.extracting").exists())
    }

    @Test fun `an archive without the model files fails and installs nothing`() {
        val out = File(tmp.root, "models/m/tokens.txt")
        val bytes = archive(listOf("tokens.txt", "README.md"))
        try {
            SherpaArchive.extract(ByteArrayInputStream(bytes), bytes.size.toLong(), out, {}) { false }
            fail("expected a failure")
        } catch (e: IOException) {
            assertEquals("The model archive has no decoder.int8.onnx, encoder.int8.onnx, joiner.int8.onnx", e.message)
        }
        assertFalse(out.exists())
    }

    @Test fun `entries outside the model's names are ignored, including path tricks`() {
        assertNull(SherpaArchive.installedName("$top/../../evil.onnx"))
        assertNull(SherpaArchive.installedName("$top/test_wavs/../tokens.txt.wav/x"))
        assertNull(SherpaArchive.installedName("$top/test_wavs/..wav"))
        assertNull(SherpaArchive.installedName("tokens.txt")) // no top folder
        assertEquals("tokens.txt", SherpaArchive.installedName("$top/tokens.txt"))
    }

    @Test fun `a voice is installed flat with its extra files, and keeps each licence`() {
        fun tar(top: String, names: List<String>) = tmp.newFile("$top.tar.bz2").apply {
            TarArchiveOutputStream(BZip2CompressorOutputStream(outputStream())).use { tar ->
                for (name in names) {
                    val body = "$top $name".toByteArray()
                    tar.putArchiveEntry(TarArchiveEntry("$top/$name").apply { size = body.size.toLong() })
                    tar.write(body)
                    tar.closeArchiveEntry()
                }
            }
        }
        val voice = tar("kitten", listOf("model.onnx", "tokens.txt", "LICENSE", "README.md", "model.onnx.json", "espeak-ng-data/en_dict", "test_wavs/a.wav"))
        val rules = tar("english-tn", listOf("english_tn.fst", "LICENSE"))
        val lexicon = tmp.newFile("lexicon-en-us.txt").apply { writeText("words") }
        val out = File(tmp.root, "models/voice/tokens.txt")
        SherpaVoiceArchive.preparer.prepare(listOf(voice, lexicon, rules), out, {}) { false }
        assertEquals(
            listOf("LICENSE", "LICENSE-english-tn", "english_tn.fst", "lexicon-en-us.txt", "model.onnx", "tokens.txt"),
            out.parentFile!!.list()!!.sorted(),
        )
        assertEquals("kitten LICENSE", File(out.parentFile, "LICENSE").readText())
        assertNull(SherpaVoiceArchive.installedName("kitten/../../evil.onnx", first = true))

        val bad = File(tmp.root, "models/bad/tokens.txt")
        try {
            SherpaVoiceArchive.preparer.prepare(listOf(rules), bad, {}) { false }
            fail("expected a failure")
        } catch (e: IOException) {
            assertEquals("The model archive has no tokens.txt", e.message)
        }
        assertFalse(bad.parentFile!!.exists())
    }

    @Test fun `the live speech model is pinned and can't be replaced by a picked file`() {
        val spec = ModelRegistry.defaultFor(UseCase.LIVE_SPEECH)
        assertEquals(ModelPreparation.SHERPA_ARCHIVE, spec.preparation)
        assertTrue(spec.downloads.single().sha256!!.length == 64)
        assertEquals("sherpa-zipformer-en-20m/tokens.txt", spec.installedFileName)
        assertFalse(ModelStore.matches(ModelFormat.SHERPA_ONNX, "anything".toByteArray()))
        assertFalse(HuggingFaceModels.accepts(ModelFormat.SHERPA_ONNX, "encoder.onnx"))
    }
}
