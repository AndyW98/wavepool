package app.stillwater.ai.models

/** One line of Settings → About → Open-source licences. */
data class OpenSourceNotice(val name: String, val licence: String, val url: String, val detail: String)

/**
 * What Settings → About → Open-source licences lists for on-device AI: the native engines built into the app
 * and the models it can download (only for use cases it offers). Engines of later phases are added with them.
 */
object OpenSourceNotices {
    val engines = listOf(
        OpenSourceNotice("ggml", "MIT", "https://github.com/ggml-org/ggml", "Machine-learning library under every engine"),
        OpenSourceNotice(
            "BSRoformer.cpp", "MIT", "https://github.com/chenmozhijin/BSRoformer.cpp",
            "Part isolation engine (vendored, with changes)",
        ),
        OpenSourceNotice("whisper.cpp", "MIT", "https://github.com/ggml-org/whisper.cpp", "Speech to text engine (v1.9.6)"),
        OpenSourceNotice("llama.cpp", "MIT", "https://github.com/ggml-org/llama.cpp/blob/v1.1.0/LICENSE", "On-device chat engine (v1.1.0)"),
        OpenSourceNotice(
            "sherpa-onnx", "Apache-2.0", "https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.4/LICENSE",
            "Live speech recognition and more read-aloud voices (v2.0.4 release AAR)",
        ),
        OpenSourceNotice("ONNX Runtime", "MIT", "https://github.com/microsoft/onnxruntime/blob/main/LICENSE", "Runs sherpa-onnx's models"),
        OpenSourceNotice("TTS.cpp", "MIT", "https://github.com/mmwillet/TTS.cpp/blob/c04c77a/LICENSE", "Kokoro speech synthesis engine"),
    )

    /** What some voices download besides the model: English words and numbers, and the voice Pocket TTS speaks in. */
    private val voiceData = listOf(
        OpenSourceNotice(
            "English pronunciation list", "Licence not stated", "https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models",
            "For: KittenTTS and Piper voices · lexicon-en-us.txt from sherpa-onnx's voice releases",
        ),
        OpenSourceNotice(
            "English text rules", "Apache-2.0", "https://github.com/NVIDIA/NeMo-text-processing/blob/main/LICENSE",
            "For: KittenTTS and Piper voices · from NVIDIA NeMo text processing",
        ),
        OpenSourceNotice(
            "Alba McKenna's voice", "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/",
            "For: Pocket TTS voice · from Kyutai's voice collection, huggingface.co/kyutai/tts-voices",
        ),
    )

    /** Downloadable models, each once, with the use cases it can serve (as the default or chosen from the [ModelPool]). */
    fun models(): List<OpenSourceNotice> = ModelRegistry.all.map { spec ->
        val uses = UseCase.entries.filter { it.available && (ModelRegistry.defaultFor(it) == spec || spec in ModelPool.specsFor(it)) }
        OpenSourceNotice(spec.name, spec.licence.name, spec.licence.url, "For: ${uses.joinToString { it.title }} · ${spec.sourceUrl}")
    } + voiceData
}
