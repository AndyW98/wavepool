package app.stillwater.ai.speech

import kotlinx.serialization.Serializable

/** Where speech is recognised or spoken. [speaks] is false for a backend that only listens (so far). */
enum class SpeechBackend(val label: String, val listens: Boolean = true, val speaks: Boolean = true) {
    OFF("Off"),
    ANDROID("Android speech services"),
    SERVER("OpenAI-compatible audio"),

    /** Whisper for recognition and the chosen voice model ([OnDeviceVoices]) for speech output. */
    ON_DEVICE("On this device"),

    /** ElevenLabs cloud voices (#103): reads replies aloud only, with the owner's own ElevenLabs key. */
    ELEVENLABS("ElevenLabs (cloud)", listens = false),
}

@Serializable
data class SpeechSettings(
    val input: SpeechBackend = SpeechBackend.OFF,
    val output: SpeechBackend = SpeechBackend.OFF,
    val inputConnectionId: String? = null,
    val outputConnectionId: String? = null,
    val transcriptionModel: String = "whisper-1",
    val speechModel: String = "tts-1",
    val voice: String = "alloy",
    /** The voice model and voice that read aloud on this phone, as an [OnDeviceVoice.key]. */
    val onDeviceVoice: String = DEFAULT_KOKORO_VOICE,
    /** The Android text-to-speech voice by name; null uses the engine's default voice. */
    val androidVoice: String? = null,
    /** Speaking speed for every text-to-speech provider: 1 = normal, see [SPEECH_RATES]. */
    val speechRate: Float = 1f,
    /** The ElevenLabs voice id; null until one is chosen in Settings. */
    val elevenLabsVoice: String? = null,
    /** The ElevenLabs model id, see [DEFAULT_ELEVENLABS_MODEL]. */
    val elevenLabsModel: String = DEFAULT_ELEVENLABS_MODEL,
    /** The voice last chosen for each on-device model (use case id to [OnDeviceVoice.key]), for switching back to it. */
    val onDeviceVoices: Map<String, String> = emptyMap(),
)

/** The speaking speeds Settings offers. */
val SPEECH_RATES = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

/** A stored speed kept within what every provider accepts. */
fun clampSpeechRate(rate: Float): Float = if (rate.isFinite()) rate.coerceIn(0.5f, 2f) else 1f

/** How long the chat waits for [listen][AiSpeech.listen]: on this device it also covers transcribing. */
fun listenTimeoutMs(settings: SpeechSettings): Long = if (settings.input == SpeechBackend.ON_DEVICE) 120_000L else 35_000L
