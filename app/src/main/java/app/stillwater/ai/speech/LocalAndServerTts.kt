package app.stillwater.ai.speech

import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.flow.Flow

/** The chosen voice model on this phone ([OnDeviceReadAloud], #163): nothing leaves the device. */
internal class OnDeviceTtsProvider(private val read: OnDeviceReadAloud) : TtsProvider {
    override val backend = SpeechBackend.ON_DEVICE
    override val onDevice = true

    override fun selectedVoice(settings: SpeechSettings) = settings.onDeviceVoice

    override fun withVoice(settings: SpeechSettings, voice: String?) =
        settings.copy(onDeviceVoice = voice ?: OnDeviceVoices.of(OnDeviceVoice.parse(settings.onDeviceVoice).model).default.key)

    /** The chosen model's voices, with [OnDeviceVoice.key]s as ids. */
    override suspend fun voices(settings: SpeechSettings, connection: AiConnectionEntity?): List<TtsVoice> {
        val model = OnDeviceVoices.of(OnDeviceVoice.parse(settings.onDeviceVoice).model)
        val own = if (model.voices == null) read.voices(model.useCase) else null
        return model.choices(own).map { it.copy(id = OnDeviceVoice(model.useCase, it.id).key) }
    }

    override suspend fun speak(
        chunks: Flow<String>, settings: SpeechSettings, connection: AiConnectionEntity?, onPlaying: () -> Unit,
    ) = read.speakStream(chunks, settings.onDeviceVoice, clampSpeechRate(settings.speechRate), onPlaying)
}

/**
 * An OpenAI-compatible `audio/speech` endpoint (OpenAI itself or a self-hosted server). The voice is typed in
 * Settings because servers don't share a way to list them. [synthesize] posts one sentence and returns its audio;
 * [play] plays it.
 */
internal class ServerTtsProvider(
    private val synthesize: suspend (AiConnectionEntity, model: String, voice: String, speed: Float, text: String) -> ByteArray,
    private val play: suspend (ByteArray) -> Unit,
) : TtsProvider {
    override val backend = SpeechBackend.SERVER
    override val onDevice = false
    override val listsVoices = false

    override fun selectedVoice(settings: SpeechSettings) = settings.voice

    override fun withVoice(settings: SpeechSettings, voice: String?) = settings.copy(voice = voice.orEmpty())

    override suspend fun voices(settings: SpeechSettings, connection: AiConnectionEntity?) = emptyList<TtsVoice>()

    override suspend fun speak(
        chunks: Flow<String>, settings: SpeechSettings, connection: AiConnectionEntity?, onPlaying: () -> Unit,
    ) {
        val target = connection?.takeIf { it.providerType == AiProviderType.OPENAI_COMPATIBLE }
            ?: throw AiProviderException("Choose an OpenAI-compatible connection for audio in Settings.")
        val model = settings.speechModel.trim()
        val voice = settings.voice.trim()
        if (model.isBlank() || voice.isBlank()) throw AiProviderException("Enter a speech model and voice in Settings.")
        val speed = clampSpeechRate(settings.speechRate)
        speakPipelined(chunks, synthesize = { synthesize(target, model, voice, speed, it) }, play = play, onPlaying = onPlaying)
    }
}
