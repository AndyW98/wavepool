package app.stillwater.ai.speech.asr

import app.stillwater.ai.models.ModelNotReadyException
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.speech.SpeechEngines
import app.stillwater.ai.speech.joinSegments
import app.stillwater.ai.speech.transcribeCancellable
import app.stillwater.ai.speech.withEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException

/**
 * whisper.cpp behind [SpeechRecognitionBackend]. Whisper isn't a streaming model: it waits for the whole utterance,
 * then transcribes it in one go, so there are no partial results and the latency is all after the speaker stops.
 * The engine is loaded per utterance and freed afterwards, as the chat's "On this device" speech does.
 */
class WhisperBackend(
    private val engines: SpeechEngines,
    /** Whether [useCase]'s model is ready; the reason it isn't otherwise. */
    private val ready: () -> Boolean,
    private val useCase: UseCase = UseCase.SPEAK_TO_ASSISTANT,
) : SpeechRecognitionBackend {
    override val id = AsrBackendId.WHISPER
    override val capabilities = AsrCapabilities(partialResults = false, offline = true)

    override suspend fun unavailableReason(): String? =
        if (ready()) null else "Set up ${useCase.title} in Settings → AI first"

    override fun recognize(audio: Flow<FloatArray>, language: String?): Flow<AsrEvent> = flow {
        val chunks = mutableListOf<FloatArray>()
        audio.collect { chunks += it }
        val pcm = FloatArray(chunks.sumOf { it.size })
        var at = 0
        for (chunk in chunks) {
            chunk.copyInto(pcm, at)
            at += chunk.size
        }
        if (pcm.isEmpty()) return@flow
        val text = try {
            engines.withEngine(useCase) { engine -> joinSegments(transcribeCancellable(engine, pcm, language)) }
        } catch (e: ModelNotReadyException) {
            throw AsrException(e.message ?: "Set up ${useCase.title} in Settings → AI first", e)
        } catch (e: IOException) {
            throw e as? AsrException ?: AsrException(e.message ?: "Whisper couldn't recognise the speech", e)
        }
        if (text.isNotBlank()) emit(AsrEvent.Final(text))
    }
}
