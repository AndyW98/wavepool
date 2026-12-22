package app.stillwater.ai.speech

import app.stillwater.ai.provider.AiProviderException
import app.stillwater.ai.models.DeviceProbe
import app.stillwater.ai.models.DeviceSample
import app.stillwater.ai.models.JobPriority
import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.UseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

internal interface TextToSpeechEngine : AutoCloseable {
    fun stop()
    fun voices(): List<String>
    fun synthesize(text: String, voice: String, speed: Float): FloatArray

    /** Samples per second of what [synthesize] returns. */
    val sampleRate: Int get() = KOKORO_SAMPLE_RATE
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
 * Reads aloud with the voice model the voice names ([OnDeviceVoice], #163). A model that isn't set up is an error; it
 * never falls back to another one. The engine belongs to one read session and is always closed, even if cancelled
 * during load, so at most one voice model is loaded. A session is voice
 * work for [scheduler] (#95): background model jobs step aside while it reads, and synthesis runs on its
 * raised-priority threads so it keeps ahead of playback while the chat model writes.
 */
internal class OnDeviceReadAloud(
    private val open: (UseCase) -> TextToSpeechEngine,
    private val play: suspend (SpeechAudio) -> Unit = ::playSpeechPcm,
    private val scheduler: OnDeviceScheduler = OnDeviceScheduler(),
) {
    private val session = Mutex()
    private val stopRequest = AtomicReference<CompletableDeferred<Unit>?>(null)

    /** Ends the read in progress, whoever started it: it fails with [STOPPED]. For switching or testing voice models. */
    fun stopCurrent() {
        stopRequest.get()?.complete(Unit)
    }

    suspend fun voices(model: UseCase = UseCase.READ_ALOUD): List<String> = useEngine(model) { it.voices().sorted() }

    /** [onPlaying] is called once, when the first audio is about to play (loading and synthesis are done). */
    suspend fun speak(text: String, voice: String, speed: Float = 1f, onPlaying: () -> Unit = {}) {
        val chunks = withContext(Dispatchers.Default) { speechChunks(text, sentenceLimit = 180) }
        if (chunks.isEmpty()) return
        val chosen = OnDeviceVoice.parse(voice)
        useEngine(chosen.model) { engine ->
            val selected = selectVoice(engine, chosen)
            var started = false
            for (chunk in chunks) {
                val samples = synthesizeCancellable(engine, chunk, selected, speed)
                if (samples.isNotEmpty()) {
                    if (!started) { started = true; onPlaying() }
                    play(SpeechAudio(samples, engine.sampleRate))
                }
            }
        }
    }

    /**
     * Reads [chunks] as they arrive (a streamed reply) with one engine for the whole read and one synthesis ahead
     * of playback ([speakPipelined]).
     */
    suspend fun speakStream(chunks: Flow<String>, voice: String, speed: Float = 1f, onPlaying: () -> Unit = {}) {
        val chosen = OnDeviceVoice.parse(voice)
        useEngine(chosen.model) { engine ->
            val selected = selectVoice(engine, chosen)
            speakPipelined(
                chunks,
                synthesize = { chunk -> synthesizeCancellable(engine, chunk, selected, speed) },
                play = { samples -> if (samples.isNotEmpty()) play(SpeechAudio(samples, engine.sampleRate)) },
                onPlaying = onPlaying,
            )
        }
    }

    /**
     * One engine kept open while [block] reads (a long, pausable read such as a book): it calls [SentenceSpeaker]
     * for each sentence and decides itself when to wait. Not used concurrently with another read.
     */
    suspend fun withSpeaker(voice: String, block: suspend (SentenceSpeaker) -> Unit) {
        val chosen = OnDeviceVoice.parse(voice)
        useEngine(chosen.model) { engine ->
            val selected = selectVoice(engine, chosen)
            block(object : SentenceSpeaker {
                override suspend fun synthesize(text: String, speed: Float) = synthesizeCancellable(engine, text, selected, speed)
                override suspend fun play(samples: FloatArray) {
                    if (samples.isNotEmpty()) this@OnDeviceReadAloud.play(SpeechAudio(samples, engine.sampleRate))
                }
            })
        }
    }

    /**
     * Times [voice] making [VOICE_SAMPLE] (nothing is played): loading, the first sentence cold and warm, and the whole
     * sample warm, while [probe] is read every [sampleEveryMs] for memory and CPU (#163).
     */
    suspend fun measure(voice: OnDeviceVoice, probe: DeviceProbe, clock: () -> Long, sampleEveryMs: Long = 250): VoiceMeasurement {
        val chunks = speechChunks(VOICE_SAMPLE, sentenceLimit = 180)
        val readings = mutableListOf<DeviceSample>()
        suspend fun read() { readings += withContext(Dispatchers.IO) { probe.sample() } }
        return scheduler.hold(JobPriority.VOICE) {
            read()
            var started = 0L
            useEngineNow(voice.model, opening = { started = clock() }) { engine ->
                val loadMs = clock() - started
                coroutineScope {
                    val sampler = launch { while (true) { delay(sampleEveryMs); read() } }
                    val selected = selectVoice(engine, voice)
                    suspend fun make(chunk: String): Pair<Long, Int> {
                        val from = clock()
                        val made = synthesizeCancellable(engine, chunk, selected, 1f).size
                        return clock() - from to made
                    }
                    val (coldMs, _) = make(chunks.first())
                    val warm = chunks.map { make(it) }
                    sampler.cancelAndJoin()
                    read()
                    VoiceMeasurement(
                        voice.copy(voice = selected), loadMs, coldMs, warm.first().first, warm.sumOf { it.first },
                        audioMs = warm.sumOf { it.second.toLong() } * 1_000 / engine.sampleRate, samples = readings.toList(),
                    )
                }
            }
        }
    }

    private suspend fun selectVoice(engine: TextToSpeechEngine, chosen: OnDeviceVoice): String {
        val voices = withContext(Dispatchers.IO) { engine.voices() }
        return chosen.voice.takeIf { it in voices } ?: OnDeviceVoices.of(chosen.model).defaultVoice.takeIf { it in voices }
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

    private suspend fun <T> useEngine(model: UseCase, block: suspend (TextToSpeechEngine) -> T): T =
        scheduler.hold(JobPriority.VOICE) { useEngineNow(model, block = block) }

    private suspend fun <T> useEngineNow(model: UseCase, opening: () -> Unit = {}, block: suspend (TextToSpeechEngine) -> T): T {
        session.lock()
        var opened: TextToSpeechEngine? = null
        val stop = CompletableDeferred<Unit>()
        stopRequest.set(stop)
        try {
            opening()
            return coroutineScope {
                // Failing this child cancels the read below and becomes the read's result.
                val watcher = launch { stop.await(); throw AiProviderException(STOPPED) }
                withContext(Dispatchers.IO) { opened = open(model) }
                block(checkNotNull(opened)).also { watcher.cancel() }
            }
        } catch (e: IOException) {
            throw AiProviderException(e.message ?: "Couldn't read aloud on this device.")
        } finally {
            stopRequest.compareAndSet(stop, null)
            try {
                opened?.let { engine -> withContext(NonCancellable + Dispatchers.IO) { engine.close() } }
            } finally {
                session.unlock()
            }
        }
    }

    companion object {
        const val STOPPED = "Reading stopped because a voice was changed or tested."
    }
}
