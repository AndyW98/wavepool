package app.stillwater.ai.optimize

import app.stillwater.ai.data.AiRole
import app.stillwater.ai.models.DeviceBenchmark
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiMessage
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.AiToolSpec
import app.stillwater.ai.provider.LocalTextEngine
import app.stillwater.ai.provider.LocalToolSchemas
import app.stillwater.ai.provider.ToolCallBenchmark
import app.stillwater.ai.speech.OnDeviceVoices
import app.stillwater.ai.speech.RecordingTranscriber
import app.stillwater.ai.speech.SpeechToText
import app.stillwater.ai.speech.TextToSpeechEngine
import app.stillwater.ai.speech.VOICE_SAMPLE
import app.stillwater.ai.speech.asr.ASR_SAMPLE_RATE
import app.stillwater.ai.speech.asr.BenchmarkClip
import app.stillwater.ai.speech.asr.wordErrorRate
import app.stillwater.ai.speech.joinSegments
import app.stillwater.ai.speech.speechChunks
import app.stillwater.ai.speech.transcriptionChunks
import app.stillwater.audio.Resampler
import app.stillwater.isolation.GgufStemSeparator
import app.stillwater.isolation.MvsepStems
import app.stillwater.isolation.PartQuery
import app.stillwater.isolation.StemModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** One model to test, as sent to the test process. */
@Serializable
internal data class TestJob(
    val job: OptimizerJob,
    val file: String,
    val threads: Int? = null,
    val listener: String? = null,
    val quick: Boolean = false,
    /** Reading aloud: which voice model [file] is. */
    val voice: UseCase? = null,
)

@Serializable
internal data class TestTool(val name: String, val description: String, val schema: String)

@Serializable
internal data class TestCommand(val jobs: List<TestJob>, val together: Boolean = false, val tools: List<TestTool> = emptyList())

/** Opens the real engines; fakes in tests. Null threads mean the engine's default. */
internal interface TestEngines {
    fun chat(file: File, threads: Int?): LocalTextEngine
    fun speech(file: File, threads: Int?): SpeechToText
    fun voice(model: UseCase, file: File, threads: Int?): TextToSpeechEngine
    fun stems(file: File, threads: Int?, stem: Int): StemModel
}

/** Three fixed sentences, so every voice makes the same text. */
internal const val VOICE_TEST_TEXT = "$VOICE_SAMPLE Tomorrow looks dry, with a light wind in the afternoon."

/** Short questions and the answers that count as right. */
internal val CHAT_QUESTIONS = listOf(
    "What is 7 plus 5? Answer with the number only." to listOf("12", "twelve"),
    "Which planet do we live on? Answer in one word." to listOf("Earth"),
    "How many days are there in a week? Answer with the number only." to listOf("7", "seven"),
    "What is the opposite of hot? Answer in one word." to listOf("cold"),
    "Which color do you get when you mix blue and yellow? Answer in one word." to listOf("green"),
)

/** Long enough to measure writing speed; its answer isn't checked. */
internal const val CHAT_SPEED_PROMPT = "Explain in three sentences how a bicycle gear works."

/**
 * Runs a [TestCommand] with the real engines, inside the test process ([ModelTestService]). Everything here blocks and
 * nothing can be cancelled: ending the process is how a test is stopped.
 */
internal class ModelTestRunner(
    private val engines: TestEngines,
    private val clips: SpeechClips,
    /** The most memory this process has used so far. */
    private val peakMemory: () -> Long?,
    private val clock: () -> Long,
    /** Called whenever a piece of work is done, so the app can tell slow from stuck. */
    private val step: () -> Unit = {},
    /** Called on the thread a voice job runs on: the app gives those a higher priority. */
    private val voiceThread: () -> Unit = {},
) {
    fun run(command: TestCommand): List<ModelTestResult> {
        val tools = command.tools.map { AiToolSpec(it.name, it.description, it.schema) }
        val tests = command.jobs.map { attempt { test(it, tools) } }
        return if (command.together) together(tests) else tests.map { made -> made.then { alone(it) } }
    }

    private fun test(job: TestJob, tools: List<AiToolSpec>): JobTest = when (job.job) {
        OptimizerJob.READ_ALOUD -> VoiceTest(job)
        OptimizerJob.SPEAK_TO_ASSISTANT -> SpeakTest(job)
        OptimizerJob.TRANSCRIBE_RECORDINGS -> TranscribeTest(job)
        OptimizerJob.CHAT -> ChatTest(job, tools)
        OptimizerJob.ISOLATE_PART -> IsolateTest(job)
    }

    private fun alone(test: JobTest): ModelMetrics = onThread(test) {
        test.use {
            it.load()
            step()
            repeat(it.rounds) { _ -> it.round(); step() }
            it.finish()
        }
    }.getOrThrow()

    /**
     * Loads every model, then repeats each one's work until all have done [TOGETHER_ROUNDS] rounds, so that none is measured
     * after the others have finished.
     */
    private fun together(tests: List<Result<JobTest>>): List<ModelTestResult> {
        val loaded = tests.map { made -> made.mapCatching { test -> onThread(test) { test.load(); step(); test }.getOrThrow() } }
        val behind = AtomicInteger(loaded.count { it.isSuccess })
        val outcomes = arrayOfNulls<Result<Unit>>(tests.size)
        loaded.mapIndexedNotNull { i, made ->
            made.getOrNull()?.let { test ->
                start(test) {
                    var done = 0
                    outcomes[i] = attempt {
                        while (done < TOGETHER_ROUNDS || behind.get() > 0) {
                            test.round()
                            step()
                            if (++done == TOGETHER_ROUNDS) behind.decrementAndGet()
                        }
                    }
                    if (done < TOGETHER_ROUNDS) behind.decrementAndGet()
                }
            }
        }.forEach(Thread::join)
        val results = loaded.mapIndexed { i, made ->
            made.then { test ->
                checkNotNull(outcomes[i]).getOrThrow()
                test.metrics().copy(peakMemoryBytes = peakMemory())
            }
        }
        tests.forEach { made -> made.getOrNull()?.let { runCatching { it.close() } } }
        return results
    }

    private fun start(test: JobTest, block: () -> Unit): Thread = thread(name = "model-test") {
        if (test.voiceWork) voiceThread()
        block()
    }

    private fun <T> onThread(test: JobTest, block: () -> T): Result<T> {
        var result: Result<T>? = null
        start(test) { result = attempt(block) }.join()
        return checkNotNull(result)
    }

    /** Also catches running out of Java memory and missing native libraries. */
    private fun <T> attempt(block: () -> T): Result<T> = runCatching(block)

    private fun <T> Result<T>.then(block: (T) -> ModelMetrics): ModelTestResult =
        mapCatching(block).fold({ ModelTestResult.Measured(it) }, { ModelTestResult.Failed(reason(it)) })

    private fun reason(e: Throwable) = when (e) {
        is OutOfMemoryError -> "It ran out of memory."
        else -> e.message ?: e.javaClass.simpleName
    }

    private abstract inner class JobTest(val job: TestJob, val voiceWork: Boolean) : AutoCloseable {
        /** How many times [round] runs when the model is tested alone. */
        abstract val rounds: Int
        abstract fun load()
        abstract fun round()

        /** What the rounds so far measured. */
        abstract fun metrics(): ModelMetrics

        /** After the last round of a model tested alone: checks that would disturb the measurements. */
        open fun finish(): ModelMetrics = metrics().copy(peakMemoryBytes = peakMemory())

        fun <T> timed(block: () -> T): Pair<T, Long> {
            val from = clock()
            val made = block()
            return made to clock() - from
        }
    }

    private inner class VoiceTest(job: TestJob) : JobTest(job, voiceWork = true) {
        override val rounds = if (job.quick) 1 else VOICE_RUNS
        private val sentences = speechChunks(VOICE_TEST_TEXT, sentenceLimit = 180)
        private var engine: TextToSpeechEngine? = null
        private var voice = ""
        private var rate = 0
        private val waits = mutableListOf<Long>()
        private val totals = mutableListOf<Long>()
        private val factors = mutableListOf<Double>()
        private val spoken = mutableListOf<Pair<String, FloatArray>>()

        override fun load() {
            val model = job.voice ?: throw IOException("The app can't run this voice.")
            val opened = engines.voice(model, File(job.file), job.threads).also { engine = it }
            rate = opened.sampleRate
            val voices = opened.voices()
            voice = OnDeviceVoices.of(model).defaultVoice.takeIf { it in voices } ?: voices.minOrNull()
                ?: throw IOException("The speech model has no voices.")
            // The app keeps a voice loaded between replies, so the first, slower sentence doesn't count.
            opened.synthesize(sentences.first(), voice, 1f)
        }

        override fun round() {
            val made = sentences.map { sentence -> timed { checkNotNull(engine).synthesize(sentence, voice, 1f) }.also { step() } }
            val (first, firstMs) = made.first()
            waits += firstMs + (leadingSilenceMs(first, rate) ?: throw IOException("The voice made no sound."))
            totals += made.sumOf { it.second }
            factors += made.sumOf { it.second }.toDouble() / made.sumOf { audibleMs(it.first, rate) }
            if (job.listener != null && !job.quick) sentences.zip(made) { sentence, (audio, _) -> spoken += sentence to audio }
        }

        override fun metrics() = ModelMetrics(
            waitMs = median(waits), worstWaitMs = waits.max(), totalMs = median(totals), realTimeFactor = factors.sorted()[factors.size / 2],
        )

        override fun finish(): ModelMetrics {
            val measured = super.finish()
            val listener = job.listener?.takeIf { spoken.isNotEmpty() } ?: return measured
            close() // the listener's memory isn't the voice's
            val heard = try {
                engines.speech(File(listener), null).use { ears ->
                    spoken.all { (sentence, audio) ->
                        step()
                        // Whisper needs a second of audio, so short sentences get silence after them.
                        val pcm = Resampler.linear(audio, rate, ASR_SAMPLE_RATE).let { it.copyOf(it.size + ASR_SAMPLE_RATE) }
                        reachedLastWords(sentence, joinSegments(ears.transcribe(pcm, "en")))
                    }
                }
            } catch (_: IOException) {
                null // the listener failed, not the voice
            }
            return measured.copy(spokenInFull = heard)
        }

        override fun close() {
            engine?.close()
            engine = null
        }
    }

    /** Short utterances, with the model loaded for each one as the app does ([app.stillwater.ai.speech.OnDeviceSpeech]). */
    private inner class SpeakTest(job: TestJob) : JobTest(job, voiceWork = true) {
        override val rounds = if (job.quick) 1 else SPEAK_CLIPS
        private var utterances = emptyList<BenchmarkClip>()
        private val waits = mutableListOf<Long>()
        private val heard = mutableListOf<Pair<String, String>>()

        override fun load() {
            utterances = clips.load().sortedBy { it.durationMs }.take(SPEAK_CLIPS)
            if (utterances.isEmpty()) throw IOException("There are no recordings to test speech recognition with.")
        }

        override fun round() {
            val clip = utterances[waits.size % utterances.size]
            val (text, ms) = timed {
                engines.speech(File(job.file), job.threads).use { joinSegments(it.transcribe(clip.pcm)) }
            }
            waits += ms
            heard += clip.reference.orEmpty() to text
        }

        override fun metrics() = ModelMetrics(
            waitMs = median(waits), worstWaitMs = waits.max(), totalMs = waits.sum(), wordErrorRate = errorRate(heard),
        )

        override fun close() = Unit
    }

    /** One recording in Whisper's 30-second pieces, as the app transcribes it. */
    private inner class TranscribeTest(job: TestJob) : JobTest(job, voiceWork = false) {
        private var pieces = emptyList<FloatArray>()
        private var words = ""
        private var engine: SpeechToText? = null
        private val times = mutableListOf<Long>()
        private var audioMs = 0L
        private val heard = mutableListOf<String>()
        override val rounds get() = if (job.quick) 1 else pieces.size

        override fun load() {
            val all = clips.load()
            if (all.isEmpty()) throw IOException("There are no recordings to test speech recognition with.")
            val recording = FloatArray(all.sumOf { it.pcm.size })
            all.fold(0) { at, clip -> clip.pcm.copyInto(recording, at); at + clip.pcm.size }
            words = all.joinToString(" ") { it.reference.orEmpty() }
            val piece = RecordingTranscriber.CHUNK_SECONDS * ASR_SAMPLE_RATE.toLong()
            pieces = transcriptionChunks(recording.size.toLong(), piece, RecordingTranscriber.MIN_LAST_SECONDS * ASR_SAMPLE_RATE.toLong())
                .map { recording.copyOfRange(it.first.toInt(), it.last.toInt() + 1) }
            engine = engines.speech(File(job.file), job.threads)
        }

        override fun round() {
            val piece = pieces[times.size % pieces.size]
            val (text, ms) = timed { joinSegments(checkNotNull(engine).transcribe(piece)) }
            times += ms
            audioMs += piece.size * 1_000L / ASR_SAMPLE_RATE
            heard += text
        }

        override fun metrics() = ModelMetrics(
            totalMs = times.sum(),
            realTimeFactor = times.sum().toDouble() / audioMs,
            // The words are known for the whole recording only.
            wordErrorRate = if (heard.size >= pieces.size) wordErrorRate(words, heard.take(pieces.size).joinToString(" ")) else null,
        )

        override fun close() { engine?.close() }
    }

    /** Questions as the chat sends them, with its instruction and tools, then the tool tasks. */
    private inner class ChatTest(job: TestJob, private val tools: List<AiToolSpec>) : JobTest(job, voiceWork = false) {
        private val prompts = listOf(CHAT_SPEED_PROMPT to null) + CHAT_QUESTIONS
        override val rounds = if (job.quick) 1 else prompts.size
        private val fitted = LocalToolSchemas.fit(tools)
        private var engine: LocalTextEngine? = null
        private val waits = mutableListOf<Long>()
        private val replies = mutableListOf<ReplyTiming>()
        private val answers = mutableListOf<Boolean>()
        private var workMs = 0L

        override fun load() {
            engine = engines.chat(File(job.file), job.threads).also { it.load() }
        }

        override fun round() {
            val (question, accepted) = prompts[waits.size % prompts.size]
            val text = StringBuilder()
            var first: Long? = null
            var last = 0L
            var pieces = 0
            val from = clock()
            val request = AiRequest(
                "test", listOf(AiMessage(AiRole.SYSTEM, ToolCallBenchmark.SYSTEM_PROMPT), AiMessage(AiRole.USER, question)), fitted,
            )
            checkNotNull(engine).generate(request) { event ->
                step()
                if (event is AiEvent.Text) {
                    last = clock()
                    if (first == null) first = last
                    pieces++
                    text.append(event.delta)
                }
            }
            val took = clock() - from
            workMs += took
            // A reply that is only a tool call has no first words: the person waits for all of it.
            waits += first?.let { it - from } ?: took
            first?.let { replies += ReplyTiming(it, last, pieces) }
            if (accepted != null) answers += answersWith(text.toString(), accepted)
        }

        override fun metrics() = ModelMetrics(
            waitMs = median(waits), worstWaitMs = waits.max(), totalMs = workMs, tokensPerSecond = tokensPerSecond(replies),
            answersCorrect = answers.count { it }.takeIf { answers.isNotEmpty() }, answersTotal = answers.size.takeIf { it > 0 },
        )

        override fun finish(): ModelMetrics {
            if (job.quick) return super.finish()
            val engine = checkNotNull(engine)
            val stepping = object : LocalTextEngine by engine {
                override fun generate(request: AiRequest, emit: (AiEvent) -> Unit) = engine.generate(request) { step(); emit(it) }
            }
            val (tasks, ms) = timed { ToolCallBenchmark(clock = clock).run("test", stepping, tools) }
            workMs += ms
            return super.finish().copy(tasksCorrect = tasks.correct, tasksTotal = tasks.results.size)
        }

        override fun close() { engine?.close() }
    }

    private inner class IsolateTest(job: TestJob) : JobTest(job, voiceWork = false) {
        override val rounds = 1
        private val separator = GgufStemSeparator(File(job.file)) { file, _, stem -> engines.stems(file, job.threads, stem) }
        // A song is worked on in windows this long that move on by chunkSeconds.
        private val window = generatedNotes(separator.chunkSeconds + separator.overlapSeconds, separator.sampleRate)
        private val times = mutableListOf<Long>()

        override fun load() = runBlocking { separator.prepare(PartQuery.Instrument(MvsepStems.suggestions.first())) }

        override fun round() {
            val (part, ms) = timed { runBlocking { separator.separate(window) } }
            if (part.any { !it.isFinite() }) throw IOException("The separated part is damaged.")
            times += ms
        }

        override fun metrics() = median(times).let { ModelMetrics(totalMs = it, realTimeFactor = it / (separator.chunkSeconds * 1_000.0)) }

        override fun close() = separator.close()
    }

    private fun median(values: List<Long>): Long = checkNotNull(DeviceBenchmark.percentile(values, 50))

    /** Over all words, so a slip in a short utterance doesn't weigh more than one in a long one. */
    private fun errorRate(heard: List<Pair<String, String>>) =
        wordErrorRate(heard.joinToString(" ") { it.first }, heard.joinToString(" ") { it.second })

    companion object {
        const val VOICE_RUNS = 5
        const val SPEAK_CLIPS = 10
        const val TOGETHER_ROUNDS = 5
    }
}
