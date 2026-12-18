package app.stillwater.ai.models

/**
 * Something the AI does for the owner on this device. Each use case has one default model ([ModelRegistry]).
 * [available] is false until the app can run the use case's engine: such use cases are listed in the registry
 * (and the licences screen) but not offered in Settings yet.
 */
enum class UseCase(val id: String, val title: String, val available: Boolean = true) {
    ISOLATE_PART("isolate-part", "Isolate a part in recordings"),
    SPEAK_TO_ASSISTANT("speak-to-assistant", "Speak to the assistant"),
    TRANSCRIBE_RECORDINGS("transcribe-recordings", "Transcribe recordings"),
    READ_ALOUD("read-aloud", "Read aloud"),
    CHAT_ON_DEVICE("chat-on-device", "Chat on this device"),

    /** Streaming speech recognition (sherpa-onnx, #72): partial results while you speak. English only for now. */
    LIVE_SPEECH("live-speech", "Live speech recognition (English, preview)"),
}

/** One file to download: [sizeBytes] and [sha256] are checked when known (null skips the check). */
data class ModelDownload(
    val url: String,
    val fileName: String,
    val sizeBytes: Long?,
    val sha256: String?,
)

/** What turns the downloaded files into the installed model file (the engine-specific step runs a [ModelPreparer]). */
enum class ModelPreparation {
    /** The single download is the model file. */
    NONE,

    /** `downloads[0]` is a BS-RoFormer PyTorch checkpoint and `downloads[1]` its YAML config: convert to GGUF. */
    BS_ROFORMER_CHECKPOINT,

    /**
     * `downloads[0]` is a sherpa-onnx model release (`.tar.bz2`): extract the streaming transducer's int8 files and
     * its test clips next to the installed file, which is written last.
     */
    SHERPA_ARCHIVE,
}

/** The file format an engine loads; "Use a file from this device" checks a picked file's header against it. */
enum class ModelFormat(val extension: String, val label: String) {
    /** ggml's GGUF container (BSRoformer.cpp, TTS.cpp, llama.cpp). */
    GGUF("gguf", "GGUF"),

    /** whisper.cpp's own ggml model file (`ggml-*.bin`, magic `0x67676d6c`). */
    WHISPER_GGML("bin", "whisper.cpp ggml"),

    /** A folder of sherpa-onnx ONNX files: set up only from its release, never from a single picked file. */
    SHERPA_ONNX("onnx", "sherpa-onnx"),
}

/** A model's licence, shown in Settings → About → Open-source licences. */
data class ModelLicence(val name: String, val url: String)

/** A use case's default model: what to fetch, how to prepare it and what ends up on the phone. */
data class ModelSpec(
    val id: String,
    val name: String,
    val downloads: List<ModelDownload>,
    val preparation: ModelPreparation,
    /** Name of the installed file in the model folder (use cases with the same default model share it). */
    val installedFileName: String,
    /** Approximate size of the installed file. */
    val installedBytes: Long,
    val format: ModelFormat,
    val licence: ModelLicence,
    /** Where the model comes from (its page), for the licences screen. */
    val sourceUrl: String,
) {
    /**
     * Total download size. A file of unknown size counts as the installed size when it is the model itself
     * ([ModelPreparation.NONE]), else as 0.
     */
    val downloadBytes: Long
        get() = downloads.sumOf { it.sizeBytes ?: if (preparation == ModelPreparation.NONE) installedBytes else 0L }
}

object ModelRegistry {
    private const val MVSEP_RELEASE =
        "https://github.com/ZFTurbo/Music-Source-Separation-Training/releases/download/v1.0.21"
    private const val WHISPER_REPO = "https://huggingface.co/ggerganov/whisper.cpp"
    private const val WHISPER_REVISION = "5359861c739e955e79d9a303bcbc70fb988958b1"
    private val MIT_WHISPER = ModelLicence("MIT", "$WHISPER_REPO/blob/main/README.md")

    /** MVSep's public 53-stem BS-RoFormer (MIT), converted on the phone to a `q8_0` GGUF. */
    val isolatePart = ModelSpec(
        id = "mvsep-53stems",
        name = "MVSep Mega 53 Stems",
        downloads = listOf(
            ModelDownload(
                url = "$MVSEP_RELEASE/mvsep_mega_model_bs_roformer_53_stems_v1.ckpt",
                fileName = "mvsep-53stems.ckpt",
                sizeBytes = 1_368_919_887L,
                sha256 = "c62820893bbf86d4e734f966bd142d9157cfc8bb8e79e9d8f9ea553f3ff3519f",
            ),
            ModelDownload(
                url = "$MVSEP_RELEASE/mvsep_mega_model_bs_roformer_53_stems.yaml",
                fileName = "mvsep-53stems.yaml",
                sizeBytes = 4_184L,
                sha256 = "7e198062a251587088adb91215a4f44ab59e67bd62fcc805cf54d6e7dfc51103",
            ),
        ),
        preparation = ModelPreparation.BS_ROFORMER_CHECKPOINT,
        installedFileName = "mvsep-53stems-q8_0.gguf",
        installedBytes = 733_000_000L,
        format = ModelFormat.GGUF,
        licence = ModelLicence("MIT", "https://github.com/ZFTurbo/Music-Source-Separation-Training/blob/main/LICENSE"),
        sourceUrl = "https://github.com/ZFTurbo/Music-Source-Separation-Training/releases/tag/v1.0.21",
    )

    /** Whisper base (multilingual, `q5_1`) for short spoken questions. */
    val whisperBase = ModelSpec(
        id = "whisper-base-q5_1",
        name = "Whisper base (q5_1)",
        downloads = listOf(
            ModelDownload("$WHISPER_REPO/resolve/$WHISPER_REVISION/ggml-base-q5_1.bin", "ggml-base-q5_1.bin",
                sizeBytes = 59_707_625L, sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
        ),
        preparation = ModelPreparation.NONE,
        installedFileName = "ggml-base-q5_1.bin",
        installedBytes = 59_707_625L,
        format = ModelFormat.WHISPER_GGML,
        licence = MIT_WHISPER,
        sourceUrl = WHISPER_REPO,
    )

    /** Whisper small (multilingual, `q5_1`) for recordings, where accuracy matters more than speed. */
    val whisperSmall = ModelSpec(
        id = "whisper-small-q5_1",
        name = "Whisper small (q5_1)",
        downloads = listOf(
            ModelDownload("$WHISPER_REPO/resolve/$WHISPER_REVISION/ggml-small-q5_1.bin", "ggml-small-q5_1.bin",
                sizeBytes = 190_085_487L, sha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb"),
        ),
        preparation = ModelPreparation.NONE,
        installedFileName = "ggml-small-q5_1.bin",
        installedBytes = 190_085_487L,
        format = ModelFormat.WHISPER_GGML,
        licence = MIT_WHISPER,
        sourceUrl = WHISPER_REPO,
    )

    /** Kokoro-82M Q8 with built-in English phonemization. */
    val kokoro = ModelSpec(
        id = "kokoro-no-espeak",
        name = "Kokoro 82M (Q8)",
        downloads = listOf(
            ModelDownload(
                "https://huggingface.co/mmwillet2/Kokoro_GGUF/resolve/e9e81d8e813948353195c9db77ef065476335c8d/Kokoro_no_espeak_Q8.gguf",
                "kokoro-no-espeak-q8.gguf",
                sizeBytes = 206_432_608L,
                sha256 = "b5f16905757e494f802cffa06f5726b738158e336ceabdc7d9101e7045df65fb",
            ),
        ),
        preparation = ModelPreparation.NONE,
        installedFileName = "kokoro-no-espeak-q8.gguf",
        installedBytes = 206_432_608L,
        format = ModelFormat.GGUF,
        licence = ModelLicence("Apache-2.0", "https://huggingface.co/hexgrad/Kokoro-82M"),
        sourceUrl = "https://huggingface.co/mmwillet2/Kokoro_GGUF",
    )

    val chatModel = ModelSpec(
        id = "gemma-4-e2b-it-qat-q4_0",
        name = "Gemma 4 E2B (Q4_0)",
        downloads = listOf(
            ModelDownload(
                "https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf/resolve/675cff42a74c774d6cb76f76d8eacb49b48c9b93/gemma-4-E2B_q4_0-it.gguf",
                "gemma-4-e2b-q4_0.gguf",
                sizeBytes = 3_349_516_256L,
                sha256 = "fa401b55b07ee70a54c6dae3903c783a6e65064312529ea57175cb5f8dec6634",
            ),
        ),
        preparation = ModelPreparation.NONE,
        installedFileName = "gemma-4-e2b-q4_0.gguf",
        installedBytes = 3_349_516_256L,
        format = ModelFormat.GGUF,
        licence = ModelLicence("Apache-2.0", "https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf"),
        sourceUrl = "https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf",
    )

    val compactChatModel = ModelSpec(
        id = "qwen3.5-0.8b-q4_k_m",
        name = "Qwen3.5 0.8B (Q4_K_M)",
        downloads = listOf(
            ModelDownload(
                "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf",
                "qwen3.5-0.8b-q4_k_m.gguf",
                sizeBytes = 532_517_120L,
                sha256 = "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
            ),
        ),
        preparation = ModelPreparation.NONE,
        installedFileName = "qwen3.5-0.8b-q4_k_m.gguf",
        installedBytes = 532_517_120L,
        format = ModelFormat.GGUF,
        licence = ModelLicence("Apache-2.0", "https://huggingface.co/Qwen/Qwen3.5-0.8B"),
        sourceUrl = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF",
    )

    private const val SHERPA_MODELS = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"

    /**
     * A small (20M parameter) streaming Zipformer transducer for English, trained on LibriSpeech, int8. The release
     * archive also holds float32 files, which aren't kept. Its test clips are kept for the speech benchmark.
     */
    val liveSpeech = ModelSpec(
        id = "sherpa-zipformer-en-20m",
        name = "Streaming Zipformer English 20M (int8)",
        downloads = listOf(
            ModelDownload(
                "$SHERPA_MODELS/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17.tar.bz2",
                "sherpa-zipformer-en-20m.tar.bz2",
                sizeBytes = 127_887_156L,
                sha256 = "9c559283e8498d3fe95913c79ca1cb454bb26281ac2b102b41306c7d752765d9",
            ),
        ),
        preparation = ModelPreparation.SHERPA_ARCHIVE,
        installedFileName = "sherpa-zipformer-en-20m/tokens.txt",
        installedBytes = 44_400_000L,
        format = ModelFormat.SHERPA_ONNX,
        licence = ModelLicence("Apache-2.0", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"),
        sourceUrl = "https://k2-fsa.github.io/sherpa/onnx/pretrained_models/online-transducer/zipformer-transducer-models.html",
    )

    /**
     * Gemma needs about 4.1 GB free, which a 6 GB phone rarely has. Phones sold as 8 GB report
     * about 7.4 GB total, so the cut-off sits at 7 GB rather than 8.
     */
    fun chatForMemory(totalBytes: Long): ModelSpec =
        if (totalBytes >= 7_000_000_000L) chatModel else compactChatModel

    fun defaultFor(useCase: UseCase): ModelSpec = when (useCase) {
        UseCase.ISOLATE_PART -> isolatePart
        UseCase.SPEAK_TO_ASSISTANT -> whisperBase
        UseCase.TRANSCRIBE_RECORDINGS -> whisperSmall
        UseCase.READ_ALOUD -> kokoro
        UseCase.CHAT_ON_DEVICE -> chatModel
        UseCase.LIVE_SPEECH -> liveSpeech
    }

    /** Every default model once (use cases may share one), for the licences screen. */
    val all: List<ModelSpec> get() = UseCase.entries.map(::defaultFor).distinctBy { it.id }
}

/** "1.4 GB" / "730 MB": decimal units, as phones show storage. */
fun formatModelSize(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)
    else -> "${(bytes / 10_000_000L) * 10} MB"
}

/** The Settings size line, e.g. "1.4 GB download, about 730 MB on the phone", or "About 190 MB" when the download is the model. */
fun sizeLine(spec: ModelSpec): String = when (spec.preparation) {
    ModelPreparation.NONE -> "About ${formatModelSize(spec.installedBytes)} download"
    else -> "${formatModelSize(spec.downloadBytes)} download, about ${formatModelSize(spec.installedBytes)} on the phone"
}
