package app.stillwater.ai.speech

import app.stillwater.ai.speech.asr.AsrEvent
import app.stillwater.ai.speech.asr.AsrException
import app.stillwater.ai.speech.asr.SpeechRecognitionBackend
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** What the listening side of voice mode reports. */
sealed interface VoiceInput {
    /** The best guess so far for what is being said (replaces the previous one). */
    data class Partial(val text: String) : VoiceInput

    /** Speech ended and is being recognised (engines without partial results). */
    data object Transcribing : VoiceInput

    /** A finished utterance; empty when nothing was understood. */
    data class Utterance(val text: String) : VoiceInput
}

/**
 * The microphone side of [VoiceConversation]: it listens until cancelled and reports what it hears. Voice mode
 * doesn't branch on engines; it only asks whether the ears can stay open while the reply is spoken.
 */
interface VoiceEars {
    /**
     * True when listening can go on while the assistant speaks (full duplex): the microphone uses Android's echo
     * cancellation and [VoiceConversation] drops what sounds like its own reply. False closes the microphone while
     * the reply plays, so the assistant never hears itself.
     */
    val fullDuplex: Boolean

    /** Listens until cancelled. May fail with an [AsrException] or [app.stillwater.ai.provider.AiProviderException]. */
    fun hear(): Flow<VoiceInput>

    /** Push to talk: end the utterance in progress now (its words are still recognised). */
    fun finishUtterance()
}

/**
 * One utterance at a time through [AiSpeech.listen] (Android speech services, an audio server or Whisper): no
 * partial results, and half duplex, because these engines record without echo cancellation.
 */
class UtteranceEars(
    private val listen: suspend (onTranscribing: () -> Unit) -> String,
    private val finish: () -> Unit,
) : VoiceEars {
    override val fullDuplex = false

    override fun hear(): Flow<VoiceInput> = channelFlow {
        while (true) {
            val words = listen { trySend(VoiceInput.Transcribing) }.trim()
            send(VoiceInput.Utterance(words))
            // A backend that returns at once when it hears nothing mustn't spin.
            if (words.isEmpty()) delay(SILENCE_PAUSE_MS)
        }
    }

    override fun finishUtterance() = finish()

    companion object {
        const val SILENCE_PAUSE_MS = 350L
    }
}

/**
 * A streaming recognizer (sherpa-onnx, #72) fed by one open [microphone]: partial results while you speak, and an
 * endpoint (a pause) ends each utterance without closing the microphone, so you can keep talking while the
 * assistant works or speaks. Push to talk ends the recognizer's input, which makes it finish the utterance; the next
 * one starts on the same microphone.
 */
class StreamingEars(
    private val backend: SpeechRecognitionBackend,
    /** 16 kHz mono chunks in [-1, 1] from a microphone with echo cancellation; runs until cancelled. */
    private val microphone: () -> Flow<FloatArray>,
    private val language: String? = null,
) : VoiceEars {
    override val fullDuplex = true
    private val finish = AtomicBoolean(false)

    override fun hear(): Flow<VoiceInput> = channelFlow {
        finish.set(false)
        // A slow decode drops the oldest audio rather than letting the microphone fall behind without bound.
        val mic = Channel<FloatArray>(MIC_BUFFER_CHUNKS, BufferOverflow.DROP_OLDEST)
        launch {
            try {
                microphone().collect { mic.send(it) }
            } finally {
                mic.close()
            }
        }
        while (true) {
            val utterance = flow {
                for (chunk in mic) {
                    emit(chunk)
                    if (finish.getAndSet(false)) return@flow
                }
            }
            backend.recognize(utterance, language).collect { event ->
                when (event) {
                    is AsrEvent.Partial -> send(VoiceInput.Partial(event.text))
                    is AsrEvent.Final -> send(VoiceInput.Utterance(event.text))
                }
            }
            if (mic.isClosedForReceive) throw AsrException("The microphone stopped.")
        }
    }

    override fun finishUtterance() = finish.set(true)

    companion object {
        /** About ten seconds of 100 ms chunks. */
        const val MIC_BUFFER_CHUNKS = 100
    }
}

/**
 * The ears voice mode uses for [settings]: the live (streaming) recognizer when speech to text is on this device and
 * its model is set up, otherwise one utterance at a time with the chosen speech to text option.
 */
suspend fun chooseVoiceEars(
    settings: SpeechSettings,
    live: SpeechRecognitionBackend?,
    microphone: () -> Flow<FloatArray>,
    utterances: () -> VoiceEars,
): VoiceEars =
    if (settings.input == SpeechBackend.ON_DEVICE && live != null && live.unavailableReason() == null) {
        StreamingEars(live, microphone)
    } else utterances()

/**
 * True when [heard] is most likely the assistant's own voice coming back through the microphone: at least
 * [ECHO_SHARE] of its words are words of [spoken]. Echo cancellation removes most of it; this catches the rest.
 */
fun isLikelyEcho(heard: String, spoken: String): Boolean {
    val words = echoWords(heard)
    if (words.isEmpty()) return false
    val said = echoWords(spoken).toHashSet()
    if (said.isEmpty()) return false
    return words.count { it in said } >= words.size * ECHO_SHARE
}

private fun echoWords(text: String): List<String> =
    text.lowercase().split(NOT_WORD).map { it.trim('\'') }.filter { it.isNotEmpty() }

private val NOT_WORD = Regex("[^\\p{L}\\p{N}']+")
private const val ECHO_SHARE = 0.75
