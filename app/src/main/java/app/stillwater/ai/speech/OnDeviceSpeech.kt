package app.stillwater.ai.speech

import app.stillwater.ai.models.JobPriority
import app.stillwater.ai.models.ModelNotReadyException
import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Opens the speech engine for [UseCase]'s ready model; throws [ModelNotReadyException] when there is none. */
fun interface SpeechEngines {
    @Throws(IOException::class)
    fun open(useCase: UseCase): SpeechToText
}

/** Retain ownership even if cancellation races with a blocking model load. */
internal suspend fun <T> SpeechEngines.withEngine(useCase: UseCase, block: suspend (SpeechToText) -> T): T {
    var opened: SpeechToText? = null
    try {
        withContext(Dispatchers.IO) { opened = open(useCase) }
        return block(checkNotNull(opened))
    } finally {
        opened?.let { engine -> withContext(NonCancellable + Dispatchers.IO) { engine.close() } }
    }
}

/**
 * Speech to text in the chat without a server ([SpeechBackend.ON_DEVICE]): the recorded WAV goes to whisper.cpp
 * with the [UseCase.SPEAK_TO_ASSISTANT] model. Nothing leaves the phone. The engine is loaded for each question
 * and freed afterwards, so the model only takes memory while it listens. It is voice work for [scheduler] (#95):
 * background model jobs step aside meanwhile, and recognition runs on its raised-priority threads.
 */
class OnDeviceSpeech(
    private val scheduler: OnDeviceScheduler = OnDeviceScheduler(),
    private val engines: SpeechEngines,
) {

    /** The words in [wav] (16 kHz mono 16-bit, as `recordSpeech` writes it), or "" when nothing was recognised. */
    suspend fun transcribeWav(wav: ByteArray): String {
        val pcm = wavToFloats(wav)
        return try {
            scheduler.hold(JobPriority.VOICE) {
                engines.withEngine(UseCase.SPEAK_TO_ASSISTANT) { engine ->
                    joinSegments(transcribeCancellable(engine, pcm, dispatcher = scheduler.voiceDispatcher))
                }
            }
        } catch (e: ModelNotReadyException) {
            throw AiProviderException(e.message ?: "Set up ${UseCase.SPEAK_TO_ASSISTANT.title} in Settings → AI first")
        } catch (e: IOException) {
            throw AiProviderException(e.message ?: "Speech recognition failed")
        }
    }
}

/**
 * Runs [SpeechToText.transcribe] off the main thread; cancelling the caller cancels the engine (which then
 * returns early) instead of waiting for a long transcription to finish.
 */
suspend fun transcribeCancellable(
    engine: SpeechToText,
    pcm16kMono: FloatArray,
    language: String? = null,
    prompt: String? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): List<TranscriptSegment> = coroutineScope {
    val work = async(dispatcher) {
        try {
            engine.transcribe(pcm16kMono, language, prompt)
        } catch (e: TranscriptionCancelledException) {
            // The engine stopping because we cancelled it is a cancellation, not a failure that would replace it.
            throw CancellationException("Transcription cancelled").apply { initCause(e) }
        }
    }
    try {
        work.await()
    } catch (e: CancellationException) {
        engine.cancel()
        throw e
    }
}

/** The segments' text as one line ("Hello there. How are you?"). */
fun joinSegments(segments: List<TranscriptSegment>): String =
    segments.joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()

/**
 * 16-bit PCM samples of a canonical WAV (44-byte header, as `encodeSpeechWav` writes) as floats in [-1, 1].
 * Bytes without a RIFF header are read as raw little-endian PCM.
 */
fun wavToFloats(wav: ByteArray): FloatArray {
    val start = if (wav.size >= 44 && wav.copyOfRange(0, 4).decodeToString() == "RIFF") 44 else 0
    val buffer = ByteBuffer.wrap(wav, start, wav.size - start).order(ByteOrder.LITTLE_ENDIAN)
    return FloatArray((wav.size - start) / 2) { buffer.short / 32768f }
}
