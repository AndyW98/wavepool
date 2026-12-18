package app.stillwater.ai.speech

import app.stillwater.ai.data.AiConnectionEntity
import kotlinx.coroutines.flow.Flow

/**
 * One text-to-speech engine that replies can be read aloud through (#73). Which provider speaks is chosen in
 * Settings ([SpeechSettings.output]) and has nothing to do with the chat model or its connection.
 *
 * A provider owns its own synthesis and playback. Every provider plays streamed text the same way: the reply is
 * split into sentences as it arrives ([speakableChunks]) and each sentence plays while the next one is synthesised
 * ([speakPipelined]), so speech starts after the first sentence rather than the whole reply.
 *
 * Providers never fall back to one another: if the chosen one can't speak, the read fails with its message. That
 * keeps a paid or cloud provider from being used without the owner choosing it.
 */
internal interface TtsProvider {
    /** The Settings choice this provider serves. */
    val backend: SpeechBackend

    /** True only when the text and audio never leave this phone; required for an on-device-only sandbox (#24). */
    val onDevice: Boolean

    /** True when [voices] lists the choices; false when the voice is typed in (an OpenAI-compatible server). */
    val listsVoices: Boolean get() = true

    /** The voice [settings] selects for this provider; null means the engine's own default. */
    fun selectedVoice(settings: SpeechSettings): String?

    /** [settings] with this provider's voice set to [voice] (null: the engine's default). */
    fun withVoice(settings: SpeechSettings, voice: String?): SpeechSettings

    /** The voices to offer in Settings, in display order. May load the engine. */
    suspend fun voices(settings: SpeechSettings, connection: AiConnectionEntity?): List<TtsVoice>

    /**
     * Speaks [chunks] (speakable sentences, as they arrive) with [settings]' voice and [SpeechSettings.speechRate].
     * Returns once everything has been heard; cancelling stops playback and pending synthesis at once.
     * [onPlaying] is called once, just before the first audio plays.
     */
    suspend fun speak(chunks: Flow<String>, settings: SpeechSettings, connection: AiConnectionEntity?, onPlaying: () -> Unit)
}

/** A voice as Settings shows it. [offline] is false for a voice that needs the network to speak. */
internal data class TtsVoice(val id: String, val label: String, val offline: Boolean = true)

/** The text-to-speech providers available on this install, one per [SpeechBackend] that speaks. */
internal class TtsProviders(providers: List<TtsProvider>) {
    private val byBackend = providers.associateBy { it.backend }

    init {
        require(byBackend.size == providers.size) { "One text-to-speech provider per backend." }
        require(SpeechBackend.OFF !in byBackend) { "Off has no provider." }
    }

    operator fun get(backend: SpeechBackend): TtsProvider? = byBackend[backend]

    val all: List<TtsProvider> get() = byBackend.values.toList()
}
