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
            "Streaming speech recognition engine (v2.0.4 release AAR)",
        ),
        OpenSourceNotice("ONNX Runtime", "MIT", "https://github.com/microsoft/onnxruntime/blob/main/LICENSE", "Runs sherpa-onnx's models"),
        OpenSourceNotice("TTS.cpp", "MIT", "https://github.com/mmwillet/TTS.cpp/blob/c04c77a/LICENSE", "Kokoro speech synthesis engine"),
    )

    /** Downloadable default models, each once, with the use cases it serves. */
    fun models(): List<OpenSourceNotice> = UseCase.entries.filter { it.available }
        .groupBy { ModelRegistry.defaultFor(it) }
        .map { (spec, uses) ->
            OpenSourceNotice(spec.name, spec.licence.name, spec.licence.url, "For: ${uses.joinToString { it.title }} · ${spec.sourceUrl}")
        } + ModelRegistry.compactChatModel.let { spec ->
            OpenSourceNotice(spec.name, spec.licence.name, spec.licence.url, "For: Chat on this device · ${spec.sourceUrl}")
        }
}
