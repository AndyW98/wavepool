package app.stillwater.ai.speech

import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.UseCase
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The voice models that run on the app's sherpa-onnx library (#163): KittenTTS, Supertonic, Pocket TTS and Piper.
 * [stop] takes effect at the engine's next chunk of audio, so a stopped sentence may finish in the background; its
 * audio isn't played.
 */
internal class SherpaVoiceEngine private constructor(
    private val model: UseCase,
    private val tts: OfflineTts,
    private val words: SpokenWords?,
    private val reference: SpeechAudio?,
) : TextToSpeechEngine {
    @Volatile private var stopped = false

    override val sampleRate: Int = tts.sampleRate()

    override fun voices(): List<String> = OnDeviceVoices.of(model).voices.orEmpty().map { it.id }

    override fun synthesize(text: String, voice: String, speed: Float): FloatArray {
        val spoken = words?.readable(text) ?: text
        val config = GenerationConfig(
            speed = speed, sid = OnDeviceVoices.speakerId(model, voice),
            referenceAudio = reference?.samples, referenceSampleRate = reference?.sampleRate ?: 0,
            extra = if (model == UseCase.VOICE_SUPERTONIC) mapOf("lang" to "en") else null,
        )
        val audio = try {
            tts.generateWithConfigAndCallback(spoken, config) { if (stopped) 0 else 1 }
        } catch (e: RuntimeException) {
            throw IOException("Couldn't generate audio from the speech model.", e)
        }
        return audio.samples
    }

    override fun stop() { stopped = true }

    override fun close() = tts.release()

    companion object {
        /** Loads [model] from [dir], its installed folder; blocking. */
        @Throws(IOException::class)
        fun open(model: UseCase, dir: File, threads: Int = WhisperEngine.defaultThreads()): SherpaVoiceEngine {
            val config = sherpaVoiceConfig(model, dir, threads)
            val name = OnDeviceVoices.of(model).name
            val reference = File(dir, ModelRegistry.VOICE_CLIP).takeIf { model == UseCase.VOICE_POCKET }?.let { readWav(it.readBytes()) }
            val words = File(dir, ModelRegistry.VOICE_LEXICON).takeIf { it.isFile }?.let(SpokenWords::load)
            val tts = try {
                OfflineTts(config = config)
            } catch (e: LinkageError) {
                throw IOException("$name isn't supported on this device.", e)
            } catch (e: RuntimeException) {
                throw IOException("Couldn't load $name. Delete it and download it again.", e)
            }
            return SherpaVoiceEngine(model, tts, words, reference)
        }
    }
}

/** sherpa-onnx's settings for [model] installed in [dir]; fails when a file is missing, naming it. */
@Throws(IOException::class)
internal fun sherpaVoiceConfig(model: UseCase, dir: File, threads: Int): OfflineTtsConfig {
    fun file(name: String): String =
        File(dir, name).takeIf { it.isFile }?.path ?: throw IOException("The voice model is missing $name. Delete it and download it again.")
    fun network(): String =
        dir.listFiles { f -> f.extension == "onnx" }?.singleOrNull()?.path ?: throw IOException("The voice model is damaged. Delete it and download it again.")

    val models = OfflineTtsModelConfig(numThreads = threads)
    var rules = ""
    when (model) {
        UseCase.VOICE_KITTEN_NANO, UseCase.VOICE_KITTEN_MINI -> {
            models.kitten = OfflineTtsKittenModelConfig(
                model = network(), voices = file("voices.bin"), tokens = file("tokens.txt"), lexicon = file(ModelRegistry.VOICE_LEXICON),
            )
            rules = file(ModelRegistry.VOICE_RULES)
        }
        UseCase.VOICE_PIPER -> {
            models.vits = OfflineTtsVitsModelConfig(model = network(), tokens = file("tokens.txt"), lexicon = file(ModelRegistry.VOICE_LEXICON))
            rules = file(ModelRegistry.VOICE_RULES)
        }
        UseCase.VOICE_SUPERTONIC -> models.supertonic = OfflineTtsSupertonicModelConfig(
            durationPredictor = file("duration_predictor.int8.onnx"), textEncoder = file("text_encoder.int8.onnx"),
            vectorEstimator = file("vector_estimator.int8.onnx"), vocoder = file("vocoder.int8.onnx"),
            ttsJson = file("tts.json"), unicodeIndexer = file("unicode_indexer.bin"), voiceStyle = file("voice.bin"),
        )
        UseCase.VOICE_POCKET -> {
            file(ModelRegistry.VOICE_CLIP)
            models.pocket = OfflineTtsPocketModelConfig(
                lmFlow = file("lm_flow.int8.onnx"), lmMain = file("lm_main.int8.onnx"), encoder = file("encoder.onnx"),
                decoder = file("decoder.int8.onnx"), textConditioner = file("text_conditioner.onnx"),
                vocabJson = file("vocab.json"), tokenScoresJson = file("token_scores.json"),
            )
        }
        else -> throw IOException("${model.title} isn't a sherpa-onnx voice.")
    }
    return OfflineTtsConfig(model = models, ruleFsts = rules)
}

/** A PCM (16, 24 or 32 bit) or 32-bit float WAV file as mono samples. */
@Throws(IOException::class)
internal fun readWav(bytes: ByteArray): SpeechAudio {
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun tag(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
    if (bytes.size < 12 || tag(0) != "RIFF" || tag(8) != "WAVE") throw IOException("The voice clip isn't a WAV file.")
    var format = 0
    var channels = 0
    var rate = 0
    var bits = 0
    var at = 12
    while (at + 8 <= bytes.size) {
        val size = data.getInt(at + 4)
        val start = at + 8
        if (size < 0) break
        when (tag(at)) {
            "fmt " -> if (start + 16 <= bytes.size) {
                format = data.getShort(start).toInt() and 0xffff
                channels = data.getShort(start + 2).toInt()
                rate = data.getInt(start + 4)
                bits = data.getShort(start + 14).toInt()
                // WAVE_FORMAT_EXTENSIBLE keeps the real format at the start of its sub-format id.
                if (format == 0xfffe && size >= 26 && start + 26 <= bytes.size) format = data.getShort(start + 24).toInt() and 0xffff
            }
            "data" -> {
                val width = bits / 8
                if (channels < 1 || rate < 1 || !(format == 1 && bits in setOf(16, 24, 32) || format == 3 && bits == 32)) break
                val frames = minOf(size, bytes.size - start) / (width * channels)
                val samples = FloatArray(frames) { frame ->
                    var sum = 0f
                    for (channel in 0 until channels) {
                        val p = start + (frame * channels + channel) * width
                        sum += when {
                            format == 3 -> data.getFloat(p)
                            bits == 16 -> data.getShort(p) / 32_768f
                            bits == 24 -> ((data.getShort(p).toInt() and 0xffff) or (bytes[p + 2].toInt() shl 16)) / 8_388_608f
                            else -> data.getInt(p) / 2_147_483_648f
                        }
                    }
                    sum / channels
                }
                return SpeechAudio(samples, rate)
            }
        }
        at = start + size + (size and 1)
    }
    throw IOException("The voice clip's format isn't supported.")
}
