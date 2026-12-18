package app.stillwater.ai.speech.asr

import kotlinx.coroutines.flow.Flow
import java.io.IOException

/** The speech recognition engines Wave Pool can compare (#72). */
enum class AsrBackendId(val id: String, val label: String) {
    /** Android's default recognition service; it may send audio to a server. */
    ANDROID("android", "Android speech services"),

    /** Android's on-device recognizer (Android 12+), asked for with `createOnDeviceSpeechRecognizer`. */
    ANDROID_ON_DEVICE("android-on-device", "Android on-device recognition"),

    /** whisper.cpp with the "Speak to the assistant" model: whole utterances, no partial results. */
    WHISPER("whisper", "Whisper (whisper.cpp)"),

    /** sherpa-onnx with a streaming Zipformer transducer: partial results while you speak. */
    SHERPA_STREAMING("sherpa", "sherpa-onnx streaming"),
    ;

    companion object {
        fun fromId(id: String): AsrBackendId? = entries.firstOrNull { it.id == id.trim().lowercase() }
    }
}

/**
 * What a backend says about itself. [offline] is true only when the backend itself keeps the audio on the phone
 * (our own engines, or Android's on-device recognizer). Android's default service is never assumed to be offline
 * or to keep listening without breaks: it may use the network and ends a session after a pause.
 */
data class AsrCapabilities(
    /** Emits [AsrEvent.Partial] while audio is still arriving. */
    val partialResults: Boolean,
    val offline: Boolean,
    /** Takes any 16 kHz audio we give it (a file as well as the microphone), so all backends hear the same clip. */
    val acceptsAudio: Boolean = true,
)

sealed interface AsrEvent {
    /** The best guess so far for the utterance in progress (replaces the previous partial). */
    data class Partial(val text: String) : AsrEvent

    /** A finished utterance; a stream with endpoints may emit several. */
    data class Final(val text: String) : AsrEvent
}

/** A backend that failed (not cancellation, and not "heard nothing", which is an empty result). */
class AsrException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * One interface over every speech recognition engine (#72): Android's recognition services, whisper.cpp and
 * sherpa-onnx streaming. Callers (the benchmark now, voice mode later) pick a backend by [id] and don't branch
 * on engines.
 */
interface SpeechRecognitionBackend {
    val id: AsrBackendId
    val capabilities: AsrCapabilities

    /** Why this backend can't run here now (no model set up, Android too old, …), or null when it can. */
    suspend fun unavailableReason(): String?

    /**
     * Recognises [audio]: 16 kHz mono chunks in [-1, 1], completing when the speaker stops (a recording ends or
     * push to talk is released). Emits partial results (if [AsrCapabilities.partialResults]) and one or more
     * finals, then completes. Hearing nothing completes with no final. Fails with [AsrException].
     */
    fun recognize(audio: Flow<FloatArray>, language: String? = null): Flow<AsrEvent>
}

/** All finals of a recognition, joined: what a caller that doesn't stream would use as the transcript. */
fun List<AsrEvent>.transcript(): String =
    filterIsInstance<AsrEvent.Final>().joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()

/** [pcm] as [chunkSamples]-sized chunks (the last may be shorter). */
fun chunked(pcm: FloatArray, chunkSamples: Int): List<FloatArray> {
    require(chunkSamples > 0)
    return (pcm.indices step chunkSamples).map { pcm.copyOfRange(it, minOf(pcm.size, it + chunkSamples)) }
}

const val ASR_SAMPLE_RATE = 16_000
