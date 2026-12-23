package app.stillwater.ai.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRegistryTest {
    @Test fun `isolating a part defaults to the public checkpoint converted on the phone`() {
        val spec = ModelRegistry.defaultFor(UseCase.ISOLATE_PART)
        assertEquals("Isolate a part in recordings", UseCase.ISOLATE_PART.title)
        assertEquals(ModelPreparation.BS_ROFORMER_CHECKPOINT, spec.preparation)
        val (ckpt, config) = spec.downloads
        assertEquals(
            "https://github.com/ZFTurbo/Music-Source-Separation-Training/releases/download/v1.0.21/mvsep_mega_model_bs_roformer_53_stems_v1.ckpt",
            ckpt.url,
        )
        assertEquals(1_368_919_887L, ckpt.sizeBytes)
        assertEquals("c62820893bbf86d4e734f966bd142d9157cfc8bb8e79e9d8f9ea553f3ff3519f", ckpt.sha256)
        assertTrue(config.url.endsWith("/v1.0.21/mvsep_mega_model_bs_roformer_53_stems.yaml"))
        assertEquals(4_184L, config.sizeBytes)
        assertEquals("7e198062a251587088adb91215a4f44ab59e67bd62fcc805cf54d6e7dfc51103", config.sha256)
        assertEquals("mvsep-53stems-q8_0.gguf", spec.installedFileName)
        assertEquals(1_368_919_887L + 4_184L, spec.downloadBytes)
    }

    @Test fun `the size line reads in phone units`() {
        assertEquals("1.4 GB download, about 730 MB on the phone", sizeLine(ModelRegistry.isolatePart))
        assertEquals("2.0 GB", formatModelSize(2_000_000_000L))
        assertEquals("50 MB", formatModelSize(55_000_000L))
    }

    @Test fun `every use case has a default model with distinct installed files`() {
        val names = UseCase.entries.map { ModelRegistry.defaultFor(it).installedFileName }
        assertEquals(names.size, names.toSet().size)
        assertEquals(UseCase.entries.size, UseCase.entries.map { it.id }.toSet().size)
    }

    @Test fun `speech to text uses public whisper ggml files, small for recordings and base for the chat`() {
        val speak = ModelRegistry.defaultFor(UseCase.SPEAK_TO_ASSISTANT)
        val transcribe = ModelRegistry.defaultFor(UseCase.TRANSCRIBE_RECORDINGS)
        val revision = "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1"
        assertEquals("$revision/ggml-base-q5_1.bin", speak.downloads.single().url)
        assertEquals("$revision/ggml-small-q5_1.bin", transcribe.downloads.single().url)
        listOf(speak, transcribe).forEach {
            assertEquals(ModelFormat.WHISPER_GGML, it.format)
            assertEquals(ModelPreparation.NONE, it.preparation)
            assertEquals("MIT", it.licence.name)
            assertEquals(it.installedBytes, it.downloads.single().sizeBytes)
            assertTrue(it.downloads.single().sha256.orEmpty().matches(Regex("[0-9a-f]{64}")))
        }
        assertEquals("About 50 MB download", sizeLine(speak))
        assertEquals("About 190 MB download", sizeLine(transcribe))
        assertEquals(59_707_625L, speak.downloadBytes)
        assertEquals(190_085_487L, transcribe.downloadBytes)
    }

    @Test fun `local chat picks a compact checkpoint on lower memory phones`() {
        assertEquals(ModelRegistry.compactChatModel, ModelRegistry.chatForMemory(4_000_000_000L))
        assertEquals(ModelRegistry.chatModel, ModelRegistry.chatForMemory(7_400_000_000L))
        assertEquals(ModelRegistry.compactChatModel, ModelRegistry.chatForMemory(6_000_000_000L))
        listOf(ModelRegistry.chatModel, ModelRegistry.compactChatModel).forEach { spec ->
            assertEquals(spec.installedBytes, spec.downloads.single().sizeBytes)
            assertTrue(spec.downloads.single().sha256.orEmpty().matches(Regex("[0-9a-f]{64}")))
        }
    }

    @Test fun `the optimizer's extra candidates are single files pinned to a commit, size and hash`() {
        val extra = listOf(ModelRegistry.largeChatModel, ModelRegistry.mediumChatModel, ModelRegistry.whisperTurbo)
        assertEquals(listOf(5_154_941_280L, 1_280_835_840L, 574_041_195L), extra.map { it.downloadBytes })
        assertEquals(listOf(ModelFormat.GGUF, ModelFormat.GGUF, ModelFormat.WHISPER_GGML), extra.map { it.format })
        assertEquals(listOf("Apache-2.0", "Apache-2.0", "MIT"), extra.map { it.licence.name })
        extra.forEach {
            val file = it.downloads.single()
            assertEquals(ModelPreparation.NONE, it.preparation)
            assertEquals(it.installedBytes, file.sizeBytes)
            assertTrue(file.url, file.url.matches(Regex("https://huggingface\\.co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/[^/]+")))
            assertTrue(file.sha256.orEmpty().matches(Regex("[0-9a-f]{64}")))
        }
        assertEquals(ModelRegistry.all.size, ModelRegistry.all.map { it.installedFileName }.toSet().size)
    }

    @Test fun `the voices to compare are pinned sherpa-onnx releases with their own folders`() {
        val voices = UseCase.entries.filter { it.extraVoice }.map(ModelRegistry::defaultFor)
        assertEquals(5, voices.size)
        for (spec in voices) {
            assertEquals(ModelPreparation.SHERPA_VOICE, spec.preparation)
            assertEquals(ModelFormat.SHERPA_ONNX, spec.format)
            assertTrue(spec.installedFileName, spec.installedFileName.startsWith("${spec.id}/"))
            assertTrue(spec.downloads.all { (it.sizeBytes ?: 0L) > 0L && it.sha256.orEmpty().matches(Regex("[0-9a-f]{64}")) })
        }
        assertEquals(listOf("Apache-2.0", "Apache-2.0", "OpenRAIL-M", "CC BY 4.0", "Public domain data"), voices.map { it.licence.name })
        assertEquals(ModelRegistry.kokoro, ModelRegistry.defaultFor(UseCase.READ_ALOUD))
    }

    @Test fun `all use cases have engines and default model notices`() {
        assertEquals(UseCase.entries.toList(), UseCase.entries.filter { it.available })
        assertEquals(UseCase.entries.size + 4, ModelRegistry.all.size) // and the compact chat model and the optimizer's three
        assertTrue(ModelRegistry.all.all { it.licence.url.startsWith("https://") && it.sourceUrl.startsWith("https://") })
    }
}
