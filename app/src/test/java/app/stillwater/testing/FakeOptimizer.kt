package app.stillwater.testing

import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.optimize.JobOutcome
import app.stillwater.ai.optimize.JobVerdict
import app.stillwater.ai.optimize.ModelMetrics
import app.stillwater.ai.optimize.ModelTestResult
import app.stillwater.ai.optimize.Optimizer
import app.stillwater.ai.optimize.OptimizerPlan
import app.stillwater.ai.optimize.OptimizerState
import app.stillwater.ai.optimize.OptimizerSummary
import app.stillwater.ai.optimize.TriedModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/** An optimizer that only does what a test tells it to, for the settings screens and their renders. */
class FakeOptimizer(initial: OptimizerState = OptimizerState.Idle()) : Optimizer {
    override val state = MutableStateFlow(initial)
    var plan: () -> OptimizerPlan = { optimizerPlan() }
    /** What an undo still has to download; it fails when [undoFails]. */
    var missing: List<ModelSpec> = emptyList()
    var undoFails = false
    /** When set, an undo that downloads waits for it. */
    var undoGate: CompletableDeferred<Unit>? = null

    val started = mutableListOf<Set<String>>()
    val undos = mutableListOf<Boolean>()
    var stops = 0
    var dismissals = 0

    override suspend fun plan() = plan.invoke()
    override fun start(accepted: Set<String>) { started += accepted }
    override fun stop() { stops++ }
    override suspend fun undo(downloadMissing: Boolean): List<ModelSpec> {
        undos += downloadMissing
        if (undoFails) error("no network")
        if (!downloadMissing) return missing
        undoGate?.await()
        return emptyList()
    }
    override fun dismiss() {
        dismissals++
        state.value = OptimizerState.Idle((state.value as? OptimizerState.Finished)?.summary)
    }
}

fun optimizerPlan(
    free: Long = 41_000_000_000L, wifiOnly: Boolean = true,
    needsAcceptance: List<ModelSpec> = listOf(ModelRegistry.supertonic), keptCustom: List<OptimizerJob> = emptyList(),
) = OptimizerPlan(5_900_000_000L, 7_400_000_000L, free, wifiOnly, needsAcceptance, keptCustom)

private fun tried(name: String, passed: Boolean, metrics: ModelMetrics) = TriedModel(name, ModelTestResult.Measured(metrics), passed)

/** A run with every verdict: chat works, isolating is off, recordings are slow and listening keeps the person's model. */
fun optimizerSummary(mixed: Boolean = false, canUndo: Boolean = true): OptimizerSummary {
    val voice = ModelMetrics(waitMs = 830, worstWaitMs = 1_100, totalMs = 1_400, realTimeFactor = 0.2, wordErrorRate = 0.03, spokenInFull = true, peakMemoryBytes = 243_000_000)
    val chat = ModelMetrics(waitMs = 1_900, tokensPerSecond = 11.4, tasksCorrect = 11, tasksTotal = 13, peakMemoryBytes = 3_600_000_000)
    return OptimizerSummary(
        finishedAt = 1_766_400_000_000L, // 22 December 2025
        canUndo = canUndo,
        outcomes = listOf(
            JobOutcome(OptimizerJob.CHAT, JobVerdict.WORKS, "Gemma 4 E2B", chat, listOf(tried("Gemma 4 E2B", true, chat))),
            JobOutcome(
                OptimizerJob.READ_ALOUD, JobVerdict.WORKS, "Kokoro 82M", voice,
                listOf(
                    TriedModel("Pocket TTS", ModelTestResult.Failed("ran out of time", crashed = false), false),
                    tried("Kokoro 82M", true, voice),
                ),
            ),
            if (mixed) JobOutcome(OptimizerJob.SPEAK_TO_ASSISTANT, JobVerdict.KEPT_CUSTOM, "my-whisper.bin")
            else JobOutcome(OptimizerJob.SPEAK_TO_ASSISTANT, JobVerdict.WORKS, "Whisper base", ModelMetrics(waitMs = 900, wordErrorRate = 0.06)),
            JobOutcome(
                OptimizerJob.TRANSCRIBE_RECORDINGS, if (mixed) JobVerdict.SLOW else JobVerdict.WORKS, "Whisper small",
                ModelMetrics(realTimeFactor = if (mixed) 1.4 else 0.4, wordErrorRate = 0.05),
            ),
            if (mixed) JobOutcome(
                OptimizerJob.ISOLATE_PART, JobVerdict.OFF, null,
                tried = listOf(TriedModel("MVSep Mega 53 Stems", ModelTestResult.Failed("ran out of memory", crashed = true), false)),
            ) else JobOutcome(OptimizerJob.ISOLATE_PART, JobVerdict.WORKS, "MVSep Mega 53 Stems", ModelMetrics(realTimeFactor = 1.4)),
        ),
    )
}
