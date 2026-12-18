package app.stillwater.ai.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.Locale

/** Android's text-to-speech service (whatever engine the owner chose in system settings). */
internal class AndroidTtsProvider(private val context: Context, private val levels: SpeechLevels) : TtsProvider {
    override val backend = SpeechBackend.ANDROID

    /** The system engine may synthesise on its provider's servers, so it never counts as on-device. */
    override val onDevice = false

    override fun selectedVoice(settings: SpeechSettings) = settings.androidVoice

    override fun withVoice(settings: SpeechSettings, voice: String?) = settings.copy(androidVoice = voice)

    override suspend fun voices(settings: SpeechSettings, connection: AiConnectionEntity?): List<TtsVoice> =
        withTextToSpeech(context) { engine ->
            androidVoiceChoices(engine.voices.orEmpty().map(::androidVoiceInfo)).map {
                TtsVoice(it.name, it.label, offline = !it.networkRequired)
            }
        }

    override suspend fun speak(
        chunks: Flow<String>, settings: SpeechSettings, connection: AiConnectionEntity?, onPlaying: () -> Unit,
    ) = withAndroidSpeech(context, levels::output, voice = settings.androidVoice, rate = settings.speechRate) { say ->
        speakPipelined(chunks, synthesize = { it }, play = say, onPlaying = onPlaying)
    }
}

/** What Settings needs to know about one Android voice. */
internal data class AndroidVoiceInfo(
    val name: String,
    val locale: Locale,
    val networkRequired: Boolean,
    val installed: Boolean,
    val quality: Int,
) {
    /** "English (United States) · en-us-x-iob-local", plus "· online" for a voice that needs the network. */
    val label: String
        get() = buildString {
            append(locale.getDisplayName(Locale.getDefault()).ifBlank { locale.toLanguageTag() })
            append(" · ").append(name)
            if (networkRequired) append(" · online")
        }
}

private fun androidVoiceInfo(voice: Voice) = AndroidVoiceInfo(
    name = voice.name,
    locale = voice.locale,
    networkRequired = voice.isNetworkConnectionRequired,
    installed = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty(),
    quality = voice.quality,
)

/**
 * The installed voices to offer: the phone's language first, then by language; within one language offline voices
 * before online ones, higher quality first, then by name.
 */
internal fun androidVoiceChoices(voices: List<AndroidVoiceInfo>, preferred: Locale = Locale.getDefault()): List<AndroidVoiceInfo> =
    voices.filter { it.installed }.sortedWith(
        compareBy<AndroidVoiceInfo> { it.locale.language != preferred.language }
            .thenBy { it.locale.getDisplayName(Locale.getDefault()) }
            .thenBy { it.networkRequired }
            .thenByDescending { it.quality }
            .thenBy { it.name },
    )

/** The engine's voice named [name], or null (keep the engine's default) when it's not set or no longer exists. */
internal fun <V> pickVoice(voices: Collection<V>, name: String?, nameOf: (V) -> String): V? =
    name?.let { wanted -> voices.firstOrNull { nameOf(it) == wanted } }

/** Starts Android's text-to-speech engine for [block] and always shuts it down afterwards. */
private suspend fun <T> withTextToSpeech(context: Context, block: suspend (TextToSpeech) -> T): T =
    withContext(Dispatchers.Main.immediate) {
        val initialized = CompletableDeferred<Int>()
        val engine = TextToSpeech(context) { initialized.complete(it) }
        try {
            if (initialized.await() != TextToSpeech.SUCCESS) throw AiProviderException("Android text-to-speech is unavailable.")
            block(engine)
        } finally {
            engine.stop()
            engine.shutdown()
        }
    }

/**
 * One Android text-to-speech engine for a whole read; [block]'s `say` speaks one part and waits until it is heard.
 * [voice] picks one of the engine's voices by name (a voice that no longer exists falls back to the engine's
 * default); [rate] is the speaking speed, 1 = normal.
 */
internal suspend fun <T> withAndroidSpeech(
    context: Context,
    onLevel: (Float) -> Unit = {},
    voice: String? = null,
    rate: Float = 1f,
    block: suspend (say: suspend (String) -> Unit) -> T,
): T = withTextToSpeech(context) { engine ->
    try {
        pickVoice(engine.voices.orEmpty(), voice) { it.name }?.let(engine::setVoice)
        engine.setSpeechRate(clampSpeechRate(rate))
        var index = 0
        block { part ->
            val done = CompletableDeferred<Unit>()
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                // The synthesised audio as it is produced: close to, but a little ahead of, what is heard.
                override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
                    if (audio != null) onLevel(audioLevelOfPcm16(audio))
                }
                override fun onDone(utteranceId: String?) { onLevel(0f); done.complete(Unit) }
                override fun onError(utteranceId: String?) {
                    done.completeExceptionally(AiProviderException("Android text-to-speech couldn't play the reply."))
                }
            })
            if (engine.speak(part, TextToSpeech.QUEUE_FLUSH, null, (index++).toString()) == TextToSpeech.ERROR) {
                throw AiProviderException("Android text-to-speech couldn't play the reply.")
            }
            done.await()
        }
    } finally {
        onLevel(0f)
    }
}
