package app.stillwater.ai.speech.asr

import app.stillwater.ai.models.JobPriority
import app.stillwater.ai.models.OnDeviceScheduler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A streaming recognizer session (a port: [SherpaOnnxDecoder] in the app, fakes in tests). Not thread-safe:
 * one caller feeds it in order.
 */
interface StreamingDecoder : AutoCloseable {
    /** Adds 16 kHz mono samples in [-1, 1]. */
    fun accept(samples: FloatArray)

    /** No more audio: lets the decoder flush what it holds. */
    fun inputFinished()

    /** Decodes everything the accepted audio allows so far. Blocking. */
    fun decode()

    /** The text of the utterance in progress (since the last [reset]). */
    fun text(): String

    /** The speaker paused long enough to end the utterance. */
    fun isEndpoint(): Boolean

    /** Starts a new utterance after an endpoint. */
    fun reset()
}

/** Opens a [StreamingDecoder] for the live-speech model; blocking; fails when the model isn't set up. */
fun interface StreamingDecoders {
    @Throws(IOException::class)
    fun open(): StreamingDecoder
}

/**
 * sherpa-onnx streaming behind [SpeechRecognitionBackend]: each chunk is decoded as it arrives, so partial results
 * appear while the person is still speaking, and an endpoint (a pause) finishes an utterance without waiting for
 * the audio to end. Nothing leaves the phone. Recognition is voice work for [scheduler] (#95): it decodes on the
 * scheduler's raised-priority voice threads and background model jobs step aside while it listens.
 */
class SherpaStreamingBackend(
    private val decoders: StreamingDecoders,
    private val ready: () -> Boolean,
    private val setUpHint: String,
    private val scheduler: OnDeviceScheduler = OnDeviceScheduler(),
) : SpeechRecognitionBackend {
    override val id = AsrBackendId.SHERPA_STREAMING
    override val capabilities = AsrCapabilities(partialResults = true, offline = true)

    override suspend fun unavailableReason(): String? = if (ready()) null else setUpHint

    override fun recognize(audio: Flow<FloatArray>, language: String?): Flow<AsrEvent> = flow {
        scheduler.hold(JobPriority.VOICE) { decode(audio) }
    }.flowOn(scheduler.voiceDispatcher)

    private suspend fun FlowCollector<AsrEvent>.decode(audio: Flow<FloatArray>) {
        val decoder = try {
            decoders.open()
        } catch (e: IOException) {
            throw e as? AsrException ?: AsrException(e.message ?: "sherpa-onnx couldn't load the model", e)
        }
        try {
            var shown = ""
            suspend fun step(final: Boolean) {
                decoder.decode()
                val text = decoder.text().trim()
                if (final || decoder.isEndpoint()) {
                    if (text.isNotEmpty()) emit(AsrEvent.Final(text))
                    decoder.reset()
                    shown = ""
                } else if (text != shown && text.isNotEmpty()) {
                    shown = text
                    emit(AsrEvent.Partial(text))
                }
            }
            audio.collect { chunk ->
                decoder.accept(chunk)
                step(final = false)
            }
            // Trailing silence lets the model emit the last words, as sherpa-onnx's own examples do.
            decoder.accept(FloatArray(TAIL_PADDING_SAMPLES))
            decoder.inputFinished()
            step(final = true)
        } finally {
            withContext(NonCancellable) { decoder.close() }
        }
    }

    companion object {
        /** 0.3 s of silence after the audio. */
        const val TAIL_PADDING_SAMPLES = ASR_SAMPLE_RATE * 3 / 10
    }
}
