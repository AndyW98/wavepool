package app.stillwater.ai.speech

import app.stillwater.ai.provider.AiProviderException
import app.stillwater.ai.models.DeviceProbe
import app.stillwater.ai.models.DeviceSample
import app.stillwater.ai.models.JobPriority
import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.UseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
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
 * never falls back to another one. One engine at a time: the last one stays loaded for [graceMs] after a read, so
 * the next read of the same model starts without loading it again (#169). It is closed first for another model or
 * changed files, when the grace period ends, and by [releaseNow]. An engine that was stopped or failed while
 * synthesizing is never reused. A read is voice work for [scheduler] (#95): background model jobs step aside while
 * it reads, and synthesis runs on its raised-priority threads so it keeps ahead of playback while the chat model
 * writes.
 */
internal class OnDeviceReadAloud(
    private val open: (UseCase) -> TextToSpeechEngine,
    private val play: suspend (SpeechAudio) -> Unit = ::playSpeechPcm,
    private val scheduler: OnDeviceScheduler = OnDeviceScheduler(),
    /**
     * Asked before every read: throws if the model can't be used now, and otherwise names the files it would load,
     * so a kept engine is only reused for the same ones.
     */
    private val files: (UseCase) -> String = { "" },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val graceMs: Long = RELEASE_GRACE_MS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Loaded(val model: UseCase, val files: String, val engine: TextToSpeechEngine) {
        /** Stopping is sticky in both engines, and a failed one may be in any state. */
        @Volatile var spoiled = false
    }

    private val session = Mutex()
    private val stopRequest = AtomicReference<CompletableDeferred<Unit>?>(null)

    // Only touched while holding [session].
    private var loaded: Loaded? = null
    private var pendingRelease: Job? = null

    /** The model of the read in progress, and how often it was asked not to keep its engine. */
    @Volatile private var reading: UseCase? = null
    private val releases = AtomicInteger()

    /**
     * Frees the kept engine (of [model], or any) before returning and reports whether there was one. A read in
     * progress isn't interrupted: its engine is closed when it ends.
     */
    fun releaseNow(model: UseCase? = null): Boolean {
        if (!session.tryLock()) {
            if (model == null || reading == model) releases.incrementAndGet()
            return false
        }
        try {
            val kept = loaded?.takeIf { model == null || it.model == model } ?: return false
            loaded = null
            kept.engine.close()
            return true
        } finally {
            session.unlock()
        }
    }

    /** Ends the read in progress, whoever started it: it fails with [STOPPED]. For switching or testing voice models. */
    fun stopCurrent() {
        stopRequest.get()?.complete(Unit)
    }

    suspend fun voices(model: UseCase = UseCase.READ_ALOUD): List<String> = useEngine(model) { it.engine.voices().sorted() }

    /** [onPlaying] is called once, when the first audio is about to play (loading and synthesis are done). */
    suspend fun speak(text: String, voice: String, speed: Float = 1f, onPlaying: () -> Unit = {}) {
        val chunks = withContext(Dispatchers.Default) { speechChunks(text, sentenceLimit = 180) }
        if (chunks.isEmpty()) return
        val chosen = OnDeviceVoice.parse(voice)
        useEngine(chosen.model) { loaded ->
            val selected = selectVoice(loaded.engine, chosen)
            var started = false
            for (chunk in chunks) {
                val samples = synthesizeCancellable(loaded, chunk, selected, speed)
                if (samples.isNotEmpty()) {
                    if (!started) { started = true; onPlaying() }
                    play(SpeechAudio(samples, loaded.engine.sampleRate))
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
        useEngine(chosen.model) { loaded ->
            val selected = selectVoice(loaded.engine, chosen)
            speakPipelined(
                chunks,
                synthesize = { chunk -> synthesizeCancellable(loaded, chunk, selected, speed) },
                play = { samples -> if (samples.isNotEmpty()) play(SpeechAudio(samples, loaded.engine.sampleRate)) },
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
        useEngine(chosen.model) { loaded ->
            val selected = selectVoice(loaded.engine, chosen)
            block(object : SentenceSpeaker {
                override suspend fun synthesize(text: String, speed: Float) = synthesizeCancellable(loaded, text, selected, speed)
                override suspend fun play(samples: FloatArray) {
                    if (samples.isNotEmpty()) this@OnDeviceReadAloud.play(SpeechAudio(samples, loaded.engine.sampleRate))
                }
            })
        }
    }

    /**
     * Times [voice] making [VOICE_SAMPLE] (nothing is played): loading, the first sentence cold and warm, and the whole
     * sample warm, while [probe] is read every [sampleEveryMs] for memory and CPU (#163). The load is always a cold
     * one, and the engine isn't kept afterwards.
     */
    suspend fun measure(voice: OnDeviceVoice, probe: DeviceProbe, clock: () -> Long, sampleEveryMs: Long = 250): VoiceMeasurement {
        val chunks = speechChunks(VOICE_SAMPLE, sentenceLimit = 180)
        val readings = mutableListOf<DeviceSample>()
        suspend fun read() { readings += withContext(Dispatchers.IO) { probe.sample() } }
        return scheduler.hold(JobPriority.VOICE) {
            var started = 0L
            useEngineNow(voice.model, keep = false, opening = { read(); started = clock() }) { loaded ->
                val engine = loaded.engine
                val loadMs = clock() - started
                coroutineScope {
                    val sampler = launch { while (true) { delay(sampleEveryMs); read() } }
                    val selected = selectVoice(engine, voice)
                    suspend fun make(chunk: String): Pair<Long, Int> {
                        val from = clock()
                        val made = synthesizeCancellable(loaded, chunk, selected, 1f).size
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
        val voices = withContext(io) { engine.voices() }
        return chosen.voice.takeIf { it in voices } ?: OnDeviceVoices.of(chosen.model).defaultVoice.takeIf { it in voices }
            ?: voices.minOrNull() ?: throw AiProviderException("The speech model has no voices.")
    }

    private suspend fun synthesizeCancellable(loaded: Loaded, chunk: String, voice: String, speed: Float) =
        coroutineScope {
            val work = async(scheduler.voiceDispatcher) { loaded.engine.synthesize(chunk, voice, speed) }
            try {
                work.await()
            } catch (e: Throwable) {
                loaded.spoiled = true
                if (e is CancellationException) loaded.engine.stop()
                throw e
            }
        }

    private suspend fun <T> useEngine(model: UseCase, block: suspend (Loaded) -> T): T =
        scheduler.hold(JobPriority.VOICE) { useEngineNow(model, block = block) }

    /** Runs [block] with [model] loaded. Without [keep] it is loaded afresh and closed afterwards. */
    private suspend fun <T> useEngineNow(
        model: UseCase,
        keep: Boolean = true,
        opening: suspend () -> Unit = {},
        block: suspend (Loaded) -> T,
    ): T {
        session.lock()
        pendingRelease?.cancel()
        val asked = releases.get()
        reading = model
        val stop = CompletableDeferred<Unit>()
        stopRequest.set(stop)
        try {
            return coroutineScope {
                // Failing this child cancels the read below and becomes the read's result.
                val watcher = launch { stop.await(); throw AiProviderException(STOPPED) }
                block(load(model, keep, opening)).also { watcher.cancel() }
            }
        } catch (e: IOException) {
            throw AiProviderException(e.message ?: "Couldn't read aloud on this device.")
        } finally {
            stopRequest.compareAndSet(stop, null)
            reading = null
            try {
                if (!keep || loaded?.spoiled == true || releases.get() != asked) unload() else releaseLater()
            } finally {
                session.unlock()
            }
        }
    }

    /** The kept engine if it is [model] with the same files (and [reuse]), otherwise a new one in its place. */
    private suspend fun load(model: UseCase, reuse: Boolean, opening: suspend () -> Unit): Loaded {
        val now = try {
            withContext(io) { files(model) }
        } catch (e: Throwable) {
            unload()
            throw e
        }
        loaded?.takeIf { reuse && it.model == model && it.files == now }?.let { return it }
        unload()
        opening()
        // Assigned inside, so an engine opened while the read is cancelled is still closed or kept.
        withContext(io) { loaded = Loaded(model, now, open(model)) }
        return checkNotNull(loaded)
    }

    private fun releaseLater() {
        if (loaded == null) return
        pendingRelease = scope.launch {
            delay(graceMs)
            session.withLock { unload() }
        }
    }

    private suspend fun unload() {
        val current = loaded ?: return
        loaded = null
        withContext(NonCancellable + io) { current.engine.close() }
    }

    companion object {
        const val STOPPED = "Reading stopped because a voice was changed or tested."

        /**
         * Long enough to cover a turn of a conversation (hearing the reply, asking the next thing, the model writing),
         * short because a loaded voice can hold over a gigabyte. Loading again takes 0.5 to 2 seconds.
         */
        const val RELEASE_GRACE_MS = 60_000L
    }
}
