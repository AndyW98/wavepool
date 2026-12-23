package app.stillwater.ai.optimize

import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable
import java.io.File

/** A model to test on this device for [job]. [file] is its installed or staged file ([app.stillwater.ai.models.ModelStore.candidateFile]). */
data class ModelTestRequest(
    val job: OptimizerJob,
    val spec: ModelSpec,
    val file: File,
    /** Processor threads; null uses the engine's default. */
    val threads: Int? = null,
    /** Reading aloud: a Whisper model that checks every word was spoken; null skips that check. */
    val listener: File? = null,
    /** Only enough work to learn how fast this device is (#173's speed check), not a verdict on the model. */
    val quick: Boolean = false,
)

/** What a test measured. Times are milliseconds; null where a job has no such figure or it couldn't be read. */
@Serializable
data class ModelMetrics(
    /** The wait a person notices: first audible sound, first words of a reply, or text after they stop speaking. */
    val waitMs: Long? = null,
    val worstWaitMs: Long? = null,
    /** Time for the test's whole fixed work, for comparing models of one job. */
    val totalMs: Long? = null,
    /** Work time divided by audio length, without silence; below 1 keeps ahead of playback. */
    val realTimeFactor: Double? = null,
    /** Chat: tokens written per second. */
    val tokensPerSecond: Double? = null,
    /** 0 is perfect. */
    val wordErrorRate: Double? = null,
    /** Reading aloud: every sentence reached its last words in every run. */
    val spokenInFull: Boolean? = null,
    val tasksCorrect: Int? = null,
    val tasksTotal: Int? = null,
    val peakMemoryBytes: Long? = null,
    /** Chat: short questions with known answers, apart from the tool tasks in [tasksCorrect]. */
    val answersCorrect: Int? = null,
    val answersTotal: Int? = null,
)

sealed interface ModelTestResult {
    data class Measured(val metrics: ModelMetrics) : ModelTestResult

    /** The model didn't load, gave an error, ran out of time, or took its process down with it ([crashed]). */
    data class Failed(val reason: String, val crashed: Boolean = false) : ModelTestResult
}

/** Tests models on this device, away from the app's own process (#172). One test at a time. */
interface ModelTester {
    /** True while a test waits for the device to cool before it starts. */
    val cooling: Flow<Boolean> get() = flowOf(false)

    suspend fun test(request: ModelTestRequest): ModelTestResult

    /** Listening, thinking and speaking at once, as in voice mode: one result per request, in order. */
    suspend fun testTogether(requests: List<ModelTestRequest>): List<ModelTestResult>
}
