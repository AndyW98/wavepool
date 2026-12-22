package app.stillwater.ai.speech

import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.UseCase

/**
 * The voice that reads aloud on this phone (#163): one of the voice models and a voice of that model. [key] is what
 * [SpeechSettings.onDeviceVoice] stores: Kokoro's plain voice id (`af_heart`), or `<model>/<voice>` for the others.
 */
internal data class OnDeviceVoice(val model: UseCase, val voice: String) {
    val key: String get() = if (model == UseCase.READ_ALOUD) voice else "${model.id}/$voice"

    companion object {
        fun parse(key: String): OnDeviceVoice {
            val model = OnDeviceVoices.all.firstOrNull { it.useCase != UseCase.READ_ALOUD && key.startsWith("${it.useCase.id}/") }
                ?: return OnDeviceVoice(UseCase.READ_ALOUD, key)
            return OnDeviceVoice(model.useCase, key.substringAfter('/'))
        }
    }
}

/** A voice model Settings offers. [voices] is null for Kokoro, whose model lists its own. */
internal class OnDeviceVoiceModel(
    val useCase: UseCase,
    val name: String,
    /** What to know before choosing it, in one or two sentences. */
    val about: String,
    val voices: List<TtsVoice>?,
    val defaultVoice: String,
) {
    val spec: ModelSpec get() = ModelRegistry.defaultFor(useCase)
    val default: OnDeviceVoice get() = OnDeviceVoice(useCase, defaultVoice)

    /** The voices to offer; [fromModel] is what an installed Kokoro lists. Ids are the model's own, not keys. */
    fun choices(fromModel: List<String>? = null): List<TtsVoice> =
        voices ?: voiceChoices(fromModel).map { TtsVoice(it.id, it.label) }

    fun labelOf(voice: String): String =
        if (voices == null) parseKokoroVoice(voice).label else voices.firstOrNull { it.id == voice }?.label ?: voice
}

internal object OnDeviceVoices {
    /** KittenTTS 0.8's voices in the order of the model's speaker ids; names from its `config.json`. */
    private val kitten = listOf(
        "Jasper" to "male", "Bella" to "female", "Bruno" to "male", "Luna" to "female",
        "Hugo" to "male", "Rosie" to "female", "Leo" to "male", "Kiki" to "female",
    ).map { (name, gender) -> TtsVoice(name, "$name · $gender") }

    val all = listOf(
        OnDeviceVoiceModel(
            UseCase.READ_ALOUD, "Kokoro", "The app's first voice model, with the most voices.", null, DEFAULT_KOKORO_VOICE,
        ),
        OnDeviceVoiceModel(
            UseCase.VOICE_KITTEN_NANO, "KittenTTS Nano", "Small. Words it doesn't know are split up or spelled out.", kitten, "Bella",
        ),
        OnDeviceVoiceModel(
            UseCase.VOICE_KITTEN_MINI, "KittenTTS Mini", "Larger than Nano. Words it doesn't know are split up or spelled out.", kitten, "Bella",
        ),
        OnDeviceVoiceModel(
            UseCase.VOICE_SUPERTONIC, "Supertonic 3", "Reads any English text without a word list. Its licence limits some uses.",
            (1..10).map { TtsVoice("$it", "Voice $it") }, "1",
        ),
        OnDeviceVoiceModel(
            UseCase.VOICE_POCKET, "Pocket TTS", "The heaviest of these. The speaking speed setting doesn't change it.",
            listOf(TtsVoice("alba", "Alba · female")), "alba",
        ),
        OnDeviceVoiceModel(
            UseCase.VOICE_PIPER, "Piper Kristin", "A small American English voice. Words it doesn't know are split up or spelled out.",
            listOf(TtsVoice("kristin", "Kristin · American English, female")), "kristin",
        ),
    )

    fun of(useCase: UseCase): OnDeviceVoiceModel = all.first { it.useCase == useCase }

    /** The speaker id sherpa-onnx uses for [voice] of [useCase] (the position in the model's list). */
    fun speakerId(useCase: UseCase, voice: String): Int =
        of(useCase).voices.orEmpty().indexOfFirst { it.id == voice }.coerceAtLeast(0)
}

/** What every voice model reads in a preview or a measurement, so they can be compared: a time, a pause and a question. */
internal const val VOICE_SAMPLE = "Your bus leaves at 7:45, so there's time for coffee. Shall I read you the news first?"

/** [SpeechSettings] with [model] reading aloud, in the voice last chosen for it. */
internal fun SpeechSettings.withOnDeviceModel(model: UseCase): SpeechSettings {
    val current = OnDeviceVoice.parse(onDeviceVoice)
    if (current.model == model) return this
    val remembered = onDeviceVoices + (current.model.id to onDeviceVoice)
    return copy(onDeviceVoice = remembered[model.id] ?: OnDeviceVoices.of(model).default.key, onDeviceVoices = remembered)
}
