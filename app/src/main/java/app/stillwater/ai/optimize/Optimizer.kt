package app.stillwater.ai.optimize

import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import kotlinx.coroutines.flow.StateFlow

/** What a run would do, for the one confirmation before it starts. */
data class OptimizerPlan(
    /** The most it may download; it usually needs less because it stops at the first model that suits a job. */
    val maxDownloadBytes: Long,
    val freeSpaceNeededBytes: Long,
    val freeSpaceBytes: Long,
    val wifiOnly: Boolean,
    /** Models with terms a person has to accept before they may be tested. */
    val needsAcceptance: List<ModelSpec>,
    /** Jobs with a model the person added, which are left alone. */
    val keptCustom: List<OptimizerJob>,
) {
    val hasRoom: Boolean get() = freeSpaceBytes >= freeSpaceNeededBytes
}

enum class OptimizerStage { CHECKING, DOWNLOADING, TESTING, TOGETHER, SWITCHING }

/** Why a run is waiting; it carries on by itself. */
enum class OptimizerPause { WIFI, COOLING, APP_CLOSED, BUSY }

enum class JobVerdict {
    /** Meets every comfort limit. */
    WORKS,

    /** The fastest that works correctly, but slower than the limits. */
    SLOW,

    /** Nothing runs on this device. */
    OFF,

    /** The person's own model was left alone. */
    KEPT_CUSTOM,

    /** Reading aloud: no voice of the app's suits this device, so Android's own voice, already in use, was left on. */
    KEPT_ANDROID,
}

/** One model that was tried, for Details. */
data class TriedModel(val name: String, val result: ModelTestResult, val passed: Boolean)

data class JobOutcome(
    val job: OptimizerJob,
    val verdict: JobVerdict,
    /** The chosen model's name; null when [verdict] is [JobVerdict.OFF]. */
    val model: String?,
    val metrics: ModelMetrics? = null,
    val tried: List<TriedModel> = emptyList(),
)

data class OptimizerSummary(val finishedAt: Long, val outcomes: List<JobOutcome>, val canUndo: Boolean)

sealed interface OptimizerState {
    /** [last] is the latest finished run; [betterModels] when the app has new candidates since then. */
    data class Idle(val last: OptimizerSummary? = null, val betterModels: Boolean = false) : OptimizerState

    data class Running(
        val stage: OptimizerStage,
        /** Null for stages that aren't about one job. */
        val job: OptimizerJob? = null,
        /** Which model of [job] this is, from 1, and how many there may be. */
        val model: Int = 0,
        val models: Int = 0,
        /** 0 to 1 for the whole run. */
        val progress: Float = 0f,
        val done: Set<OptimizerJob> = emptySet(),
        /** From this device's own speed; null until known. */
        val remainingMs: Long? = null,
        val pause: OptimizerPause? = null,
    ) : OptimizerState

    /** Shown once after a run; [Optimizer.dismiss] goes back to [Idle]. */
    data class Finished(val summary: OptimizerSummary) : OptimizerState

    /** The run ended early and changed nothing. */
    data class Failed(val message: String) : OptimizerState
}

/** Finds and sets up the best models for the device it runs on (#173). */
interface Optimizer {
    val state: StateFlow<OptimizerState>

    suspend fun plan(): OptimizerPlan

    /** Starts a run in the background. [accepted] are the [ModelSpec.id]s whose terms the person accepted. */
    fun start(accepted: Set<String> = emptySet())

    /** Stops the run; the setup stays as it was before it. */
    fun stop()

    /** Puts back the setup from before the last run. Returns what must be downloaded again first, or empty when done. */
    suspend fun undo(downloadMissing: Boolean = false): List<ModelSpec>

    fun dismiss()
}
