package app.stillwater.ai.speech

import app.stillwater.ai.provider.AiProviderException
import app.stillwater.ai.models.JobPriority
import app.stillwater.ai.models.OnDeviceScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import java.io.IOException

internal interface TextToSpeechEngine : AutoCloseable {
    fun stop()
    fun voices(): List<String>
    fun synthesize(text: String, voice: String, speed: Float): FloatArray
}

/** Speaks text one sentence at a time: [synthesize] can run for the next sentence while [play] plays this one. */
internal interface SentenceSpeaker {
    suspend fun synthesize(text: String, speed: Float): FloatArray
    suspend fun play(samples: FloatArray)
}

/** Runs [block] with a speaker that holds the speech engine open until [block] returns or is cancelled. */
internal fun interface SpeakerSource {
    suspend fun run(voice: String, block: suspend (SentenceSpeaker) -> Unit)
}

internal const val DEFAULT_KOKORO_VOICE = "af_heart"
internal const val KOKORO_SAMPLE_RATE = 24_000

/**
 * The engine belongs to one read session and is always closed, even if cancelled during load. A session is voice
 * work for [scheduler] (#95): background model jobs step aside while it reads, and synthesis runs on its
 * raised-priority threads so it keeps ahead of playback while the chat model writes.
 */
internal class OnDeviceReadAloud(
    private val open: () -> TextToSpeechEngine,
    private val play: suspend (FloatArray) -> Unit = ::playKokoroPcm,
    private val scheduler: OnDeviceScheduler = OnDeviceScheduler(),
) {
    private val session = Mutex()

    suspend fun voices(): List<String> = useEngine { it.voices().sorted() }

    /** [onPlaying] is called once, when the first audio is about to play (loading and synthesis are done). */
    suspend fun speak(text: String, voice: String, speed: Float = 1f, onPlaying: () -> Unit = {}) {
        val chunks = withContext(Dispatchers.Default) { speechChunks(text, sentenceLimit = 180) }
        if (chunks.isEmpty()) return
        useEngine { engine ->
            val selected = selectVoice(engine, voice)
            var started = false
            for (chunk in chunks) {
                val samples = synthesizeCancellable(engine, chunk, selected, speed)
                if (samples.isNotEmpty()) {
                    if (!started) { started = true; onPlaying() }
                    play(samples)
                }
            }
        }
    }

    /**
     * Reads [chunks] as they arrive (a streamed reply) with one engine for the whole read and one synthesis ahead
     * of playback ([speakPipelined]).
     */
    suspend fun speakStream(chunks: Flow<String>, voice: String, speed: Float = 1f, onPlaying: () -> Unit = {}) {
        useEngine { engine ->
            val selected = selectVoice(engine, voice)
            speakPipelined(
                chunks,
                synthesize = { chunk -> synthesizeCancellable(engine, chunk, selected, speed) },
                play = { samples -> if (samples.isNotEmpty()) play(samples) },
                onPlaying = onPlaying,
            )
        }
    }

    /**
     * One engine kept open while [block] reads (a long, pausable read such as a book): it calls [SentenceSpeaker]
     * for each sentence and decides itself when to wait. Not used concurrently with another read.
     */
    suspend fun withSpeaker(voice: String, block: suspend (SentenceSpeaker) -> Unit) {
        useEngine { engine ->
            val selected = selectVoice(engine, voice)
            block(object : SentenceSpeaker {
                override suspend fun synthesize(text: String, speed: Float) = synthesizeCancellable(engine, text, selected, speed)
                override suspend fun play(samples: FloatArray) { if (samples.isNotEmpty()) this@OnDeviceReadAloud.play(samples) }
            })
        }
    }

    private suspend fun selectVoice(engine: TextToSpeechEngine, voice: String): String {
        val voices = withContext(Dispatchers.IO) { engine.voices() }
        return voice.takeIf { it in voices } ?: DEFAULT_KOKORO_VOICE.takeIf { it in voices }
            ?: voices.minOrNull() ?: throw AiProviderException("The speech model has no voices.")
    }

    private suspend fun synthesizeCancellable(engine: TextToSpeechEngine, chunk: String, voice: String, speed: Float) =
        coroutineScope {
            val work = async(scheduler.voiceDispatcher) { engine.synthesize(chunk, voice, speed) }
            try {
                work.await()
            } catch (e: CancellationException) {
                engine.stop()
                throw e
            }
        }

    private suspend fun <T> useEngine(block: suspend (TextToSpeechEngine) -> T): T =
        scheduler.hold(JobPriority.VOICE) { useEngineNow(block) }

    private suspend fun <T> useEngineNow(block: suspend (TextToSpeechEngine) -> T): T {
        session.lock()
        var opened: TextToSpeechEngine? = null
        try {
            withContext(Dispatchers.IO) { opened = open() }
            return block(checkNotNull(opened))
        } catch (e: IOException) {
            throw AiProviderException(e.message ?: "Couldn't read aloud on this device.")
        } finally {
            try {
                opened?.let { engine -> withContext(NonCancellable + Dispatchers.IO) { engine.close() } }
            } finally {
                session.unlock()
            }
        }
    }
}
