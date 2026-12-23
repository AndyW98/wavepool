package app.stillwater.ui.settings

import app.stillwater.ai.models.ModelPool
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.formatModelSize
import app.stillwater.ai.optimize.JobOutcome
import app.stillwater.ai.optimize.JobVerdict
import app.stillwater.ai.optimize.ModelMetrics
import app.stillwater.ai.optimize.ModelTestResult
import app.stillwater.ai.optimize.OptimizerPause
import app.stillwater.ai.optimize.OptimizerPlan
import app.stillwater.ai.optimize.OptimizerStage
import app.stillwater.ai.optimize.OptimizerState
import app.stillwater.ai.optimize.OptimizerSummary
import app.stillwater.ai.optimize.TriedModel
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/*
 * What the optimizer's screens say (#174). Plain words only: model names, memory and speed belong to
 * [figures] and [triedLine], which only Details shows.
 */

/** The jobs in the order the progress list shows them. */
internal val shownJobs = listOf(
    OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.READ_ALOUD, OptimizerJob.CHAT,
    OptimizerJob.TRANSCRIBE_RECORDINGS, OptimizerJob.ISOLATE_PART,
)

internal val OptimizerJob.title: String
    get() = when (this) {
        OptimizerJob.CHAT -> "Chat"
        OptimizerJob.SPEAK_TO_ASSISTANT -> "Listening"
        OptimizerJob.TRANSCRIBE_RECORDINGS -> "Transcribing recordings"
        OptimizerJob.READ_ALOUD -> "Reading aloud"
        OptimizerJob.ISOLATE_PART -> "Isolating a part"
    }

internal fun headline(running: OptimizerState.Running): String = when (running.stage) {
    OptimizerStage.CHECKING -> "Checking your device"
    OptimizerStage.TOGETHER -> "Trying everything together"
    OptimizerStage.SWITCHING -> "Setting everything up"
    OptimizerStage.DOWNLOADING, OptimizerStage.TESTING -> when (running.job) {
        OptimizerJob.CHAT -> "Finding the best chat"
        OptimizerJob.SPEAK_TO_ASSISTANT -> "Finding the best way to hear you"
        OptimizerJob.TRANSCRIBE_RECORDINGS -> "Finding the best way to write out recordings"
        OptimizerJob.READ_ALOUD -> "Finding your best voice"
        OptimizerJob.ISOLATE_PART -> "Trying to isolate a part"
        null -> "Finding your best AI"
    }
}

/** The line under [headline]: what it's doing, or why it's waiting. */
internal fun activity(running: OptimizerState.Running): String {
    running.pause?.let {
        return when (it) {
            OptimizerPause.WIFI -> "Waiting for Wi-Fi. It carries on by itself."
            OptimizerPause.COOLING -> "Letting your device cool down. It carries on by itself."
            OptimizerPause.APP_CLOSED -> "Paused while Wave Pool is closed. It carries on while the app is open."
            OptimizerPause.BUSY -> "Waiting for something else to finish. It carries on by itself."
        }
    }
    val count = if (running.model > 0 && running.models > 1) " ${running.model} of up to ${running.models}" else ""
    return when (running.stage) {
        OptimizerStage.CHECKING -> "Seeing what it can run"
        OptimizerStage.DOWNLOADING -> "Downloading$count"
        OptimizerStage.TESTING -> "Testing$count"
        OptimizerStage.TOGETHER -> "Listening, thinking and speaking at once"
        OptimizerStage.SWITCHING -> "Almost done"
    }
}

/** Rounded so it doesn't jump about: whole minutes, then steps of five, then hours. */
internal fun remainingLabel(remainingMs: Long?): String {
    if (remainingMs == null) return "Working out how long this takes"
    val minutes = ceil(remainingMs / 60_000.0).toInt()
    val shown = if (minutes > 10) (minutes / 5.0).roundToInt() * 5 else minutes
    return when {
        remainingMs < 60_000 -> "Less than a minute left"
        shown < 60 -> "About $shown minutes left"
        minutes < 90 -> "About an hour left"
        else -> "About ${(minutes / 60.0).roundToInt()} hours left"
    }
}

internal enum class StepState(val label: String) { DONE("Done"), CURRENT("In progress"), WAITING("Not started") }

/** The checklist under the progress: the device check, one row per job, then everything together. */
internal fun steps(running: OptimizerState.Running): List<Pair<String, StepState>> = buildList {
    add("Checking your device" to if (running.stage == OptimizerStage.CHECKING) StepState.CURRENT else StepState.DONE)
    shownJobs.forEach { job ->
        add(
            job.title to when {
                running.stage >= OptimizerStage.TOGETHER -> StepState.DONE
                running.job == job -> StepState.CURRENT
                job in running.done -> StepState.DONE
                else -> StepState.WAITING
            },
        )
    }
    add(
        "Everything together" to when {
            running.stage == OptimizerStage.SWITCHING -> StepState.DONE
            running.stage == OptimizerStage.TOGETHER -> StepState.CURRENT
            else -> StepState.WAITING
        },
    )
}

/** Title and text of the finished card, which mustn't promise more than the run found. */
internal fun finishedText(summary: OptimizerSummary): Pair<String, String> {
    val verdicts = summary.outcomes.map { it.verdict }
    return when {
        verdicts.all { it == JobVerdict.OFF || it == JobVerdict.KEPT_ANDROID } ->
            "No AI fits this device" to "Nothing we tried runs here on its own."
        verdicts.any { it == JobVerdict.OFF } ->
            "All set" to "Your AI now runs on this device, except for what's marked as off."
        verdicts.any { it == JobVerdict.KEPT_ANDROID } ->
            "All set" to "Your AI now runs on this device. Android's own voice still reads aloud."
        verdicts.any { it == JobVerdict.SLOW } ->
            "All set" to "Your AI now runs entirely on this device. Some of it is slow here."
        else -> "All set" to "Your AI now runs entirely on this device."
    }
}

internal fun outcomeLine(outcome: JobOutcome): String = when (outcome.verdict) {
    JobVerdict.WORKS -> when (outcome.job) {
        OptimizerJob.CHAT -> "Answers without the internet"
        OptimizerJob.SPEAK_TO_ASSISTANT -> "Understands your voice"
        OptimizerJob.TRANSCRIBE_RECORDINGS -> "Turns recordings into text"
        OptimizerJob.READ_ALOUD ->
            if ((outcome.metrics?.waitMs ?: Long.MAX_VALUE) < 1_000) "Starts speaking in under a second" else "Reads to you without pauses"
        OptimizerJob.ISOLATE_PART -> "Picks one part out of a recording" + songTime(outcome.metrics)
    }
    JobVerdict.SLOW -> "Works, but slowly on this device" + if (outcome.job == OptimizerJob.ISOLATE_PART) songTime(outcome.metrics) else ""
    JobVerdict.OFF -> when {
        // Voices are also left out because of the language, so Details says why each one was.
        outcome.job == OptimizerJob.READ_ALOUD || outcome.tried.isEmpty() -> "Off. Nothing suits this device or its language yet."
        else -> "Off. It doesn't run well enough on this device."
    }
    JobVerdict.KEPT_CUSTOM -> "Still uses the model you added"
    JobVerdict.KEPT_ANDROID -> "Still uses Android's own voice, because none of ours suits this device or its language. It may use the internet."
}

/** ". A 4-minute song takes about 6 minutes.", from this device's own speed; empty when it wasn't measured. */
private fun songTime(metrics: ModelMetrics?): String {
    val factor = metrics?.realTimeFactor ?: return ""
    val minutes = ceil(factor * 4).toInt().coerceAtLeast(1)
    return ". A 4-minute song takes about ${if (minutes == 1) "a minute" else "$minutes minutes"}."
}

/** "chat and reading aloud". */
internal fun jobList(jobs: List<OptimizerJob>): String {
    val names = jobs.map { it.title.lowercase(Locale.ROOT) }
    return if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()
}

/** How much to free up before a run fits, rounded up so that freeing it is enough. */
internal fun roomShortage(plan: OptimizerPlan): String {
    val missing = plan.freeSpaceNeededBytes - plan.freeSpaceBytes
    val step = if (missing > 900_000_000L) 100_000_000L else 10_000_000L
    return formatModelSize((missing + step - 1) / step * step)
}

/** What a model with terms of its own is for, e.g. "reading aloud". */
internal fun jobFor(spec: ModelSpec): String =
    OptimizerJob.entries.firstOrNull { job -> ModelPool.candidates(job).any { it.spec.id == spec.id } }?.title?.lowercase(Locale.ROOT) ?: "your AI"

/** A few of the limits in plain words (docs/developer/model-licences.md); null for terms nobody has summarised. */
internal fun termsSummary(spec: ModelSpec): String? = when (spec.id) {
    ModelRegistry.supertonic.id ->
        "In short: if you publish something it made, say that a machine made it. Don't imitate a real person without their " +
            "consent, and don't use it for medical advice. There are more limits. The full terms are what counts, not this summary."
    else -> null
}

/** Details only: the figures a test measured. */
internal fun figures(job: OptimizerJob, m: ModelMetrics): String = listOfNotNull(
    m.waitMs?.let {
        val what = when (job) {
            OptimizerJob.CHAT -> "first words"
            OptimizerJob.READ_ALOUD -> "first sound"
            else -> "result"
        }
        "$what in ${seconds(it)}" + (m.worstWaitMs?.let { worst -> " (${seconds(worst)} at worst)" } ?: "")
    },
    m.totalMs?.let { "whole test in ${seconds(it)}" },
    m.realTimeFactor?.let { "${number(it, 2)} s of work per second of audio" },
    m.tokensPerSecond?.let { "${number(it, 1)} tokens a second" },
    m.wordErrorRate?.let { "${(it * 100).roundToInt()}% of words wrong" },
    if (m.spokenInFull == false) "left words out" else null,
    m.tasksCorrect?.let { right -> m.tasksTotal?.let { "$right of $it tasks right" } },
    m.peakMemoryBytes?.let { "${formatModelSize(it)} of memory" },
).joinToString(" · ")

internal fun triedLine(job: OptimizerJob, tried: TriedModel): String = when (val result = tried.result) {
    is ModelTestResult.Measured -> listOf(if (tried.passed) "Passed" else "Didn't pass", figures(job, result.metrics))
        .filter(String::isNotEmpty).joinToString(" · ")
    is ModelTestResult.Failed -> (if (result.crashed) "Crashed" else "Didn't work") + ": ${result.reason}"
}

private fun seconds(ms: Long) = "${number(ms / 1000.0, 1)} s"
private fun number(value: Double, digits: Int) = "%.${digits}f".format(Locale.getDefault(), value)
