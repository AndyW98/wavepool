package app.stillwater.ai.optimize

import app.stillwater.ai.models.OptimizerJob

/**
 * What a person notices, so the same on every device: which device meets them with which model is measured there.
 * Starting proposals from the optimizer plan (#177); change them only for what feels responsive, never to suit a device.
 *
 * With [lenient] a figure that wasn't measured counts as fine. That's for the test of several models at once, which may
 * not repeat the checks each model already passed alone.
 */
internal object ComfortLimits {
    const val SPEECH_WAIT_MS = 1_500L
    const val CHAT_WAIT_MS = 3_000L
    const val CHAT_TOKENS_PER_SECOND = 8.0
    const val READ_ALOUD_REAL_TIME = 0.5
    const val TRANSCRIBE_REAL_TIME = 1.0
    const val WORD_ERRORS = 0.10

    /** At least 10 of the 13 tasks, or the same share of another number. */
    const val CHAT_TASKS = 10.0 / 13.0

    /** The short questions a chat model must answer. */
    const val CHAT_ANSWERS = 0.8

    /** The middle run counts against the limit; the slowest one may take this many times as long. */
    const val WORST_RUN = 2

    /** The model does its job properly, however long it takes. */
    fun correct(job: OptimizerJob, m: ModelMetrics, lenient: Boolean = false): Boolean = when (job) {
        // Null when no speech model was there to listen; the missing check isn't held against the voice.
        OptimizerJob.READ_ALOUD -> m.spokenInFull != false
        OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.TRANSCRIBE_RECORDINGS -> m.wordErrorRate.check(lenient) { it <= WORD_ERRORS }
        OptimizerJob.CHAT -> m.tasksCorrect.check(lenient) { it >= CHAT_TASKS * (m.tasksTotal ?: 13) - 1e-9 } &&
            m.answersCorrect.check(true) { it >= CHAT_ANSWERS * (m.answersTotal ?: it) - 1e-9 }
        OptimizerJob.ISOLATE_PART -> true
    }

    fun comfortable(job: OptimizerJob, m: ModelMetrics, lenient: Boolean = false): Boolean = correct(job, m, lenient) && when (job) {
        OptimizerJob.READ_ALOUD -> waits(m, SPEECH_WAIT_MS, lenient) && m.realTimeFactor.check(lenient) { it <= READ_ALOUD_REAL_TIME }
        OptimizerJob.SPEAK_TO_ASSISTANT -> waits(m, SPEECH_WAIT_MS, lenient)
        OptimizerJob.TRANSCRIBE_RECORDINGS -> m.realTimeFactor.check(lenient) { it < TRANSCRIBE_REAL_TIME }
        OptimizerJob.CHAT -> waits(m, CHAT_WAIT_MS, lenient) && m.tokensPerSecond.check(lenient) { it >= CHAT_TOKENS_PER_SECOND }
        OptimizerJob.ISOLATE_PART -> true
    }

    /**
     * How many times over its limit a model [sizeRatio] times as large as the one [small] was measured on would be, if
     * its speed fell in step with its size. Null when nothing useful was measured.
     */
    fun estimatedOver(job: OptimizerJob, small: ModelMetrics, sizeRatio: Double): Double? = when (job) {
        OptimizerJob.SPEAK_TO_ASSISTANT -> small.waitMs?.let { it.toDouble() / SPEECH_WAIT_MS }
        OptimizerJob.TRANSCRIBE_RECORDINGS -> small.realTimeFactor?.let { it / TRANSCRIBE_REAL_TIME }
        OptimizerJob.CHAT -> small.tokensPerSecond?.takeIf { it > 0 }?.let { CHAT_TOKENS_PER_SECOND / it }
        // Voices differ too much in design for their size to say how fast they are, and they're small downloads.
        OptimizerJob.READ_ALOUD, OptimizerJob.ISOLATE_PART -> null
    }?.let { it * sizeRatio }

    private fun waits(m: ModelMetrics, limit: Long, lenient: Boolean) =
        m.waitMs.check(lenient) { it <= limit } && m.worstWaitMs.check(true) { it <= limit * WORST_RUN }

    private fun <T : Any> T?.check(ifMissing: Boolean, within: (T) -> Boolean) = if (this == null) ifMissing else within(this)
}
