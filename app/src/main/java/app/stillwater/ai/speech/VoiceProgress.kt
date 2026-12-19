package app.stillwater.ai.speech

import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.StepState
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ai.agent.TaskStep

/**
 * Spoken progress in voice mode (#69). While the assistant runs tools the conversation keeps listening; this says,
 * in a sentence, what the reply under way is doing: on request ([describe]) and, now and then, on its own ([next]).
 *
 * Proactive updates are few and only about something you'd want to know with the phone in your pocket:
 * - an action that needs your approval (the microphone is off until you answer the card);
 * - an action still running after [LONG_STEP_MS], again after twice as long each time;
 * - the assistant still working out the next step [LONG_THINKING_MS] after its last action finished, once.
 *
 * Nothing is said while the reply is being written (the reply itself is spoken), and two updates are at least
 * [MIN_GAP_MS] apart (an approval is said at once). A pure value holder: the caller passes the time.
 */
class ProgressNarrator {
    private var stepIndex = -1
    private var stepSince = 0L
    private var stepNextAt = Long.MAX_VALUE
    private var stepGap = 0L
    private var thinkingSince: Long? = null
    private var thinkingSaid = false
    private var approvalSaid: Any? = null
    private var lastSaidAt: Long? = null

    /** When the step running now started, as this narrator saw it; null when none runs. */
    fun runningSince(task: LiveTask?): Long? =
        if (task?.running != null && task.steps.lastIndexOf(task.running) == stepIndex) stepSince else null

    /**
     * Follows [task] at [now] (call it on every change and on a regular tick) and returns the update to say now, if
     * any. With [canSpeak] false it only keeps track. Call [said] when a line (this or [describe]'s) is spoken.
     */
    fun next(task: LiveTask?, now: Long, canSpeak: Boolean = true): String? {
        track(task, now)
        // Kept for later (not used up) while nothing can be said: speech is busy or was stopped.
        if (task == null || !task.active || !canSpeak) return null
        val approval = task.approval
        if (task.phase == TaskPhase.WAITING_FOR_APPROVAL && approval != null) {
            if (approvalSaid === approval) return null
            approvalSaid = approval
            return "I need your approval to ${label(approval.action.id)}. It's in the chat."
        }
        val quiet = lastSaidAt?.let { now - it < MIN_GAP_MS } == true
        val running = task.running
        if (task.phase == TaskPhase.RUNNING && running != null && now >= stepNextAt) {
            if (quiet) return null
            val first = stepGap == 0L
            stepGap = if (first) LONG_STEP_MS * 2 else stepGap * 2
            stepNextAt = now + stepGap
            return if (first) "Still working: ${running.label}."
            else "Still working: ${running.label}, ${duration(now - stepSince)} so far."
        }
        val since = thinkingSince
        if (task.phase == TaskPhase.THINKING && since != null && !thinkingSaid && now - since >= LONG_THINKING_MS) {
            if (quiet) return null
            thinkingSaid = true
            return "Still working on it. ${doneSoFar(task.steps)}".trim()
        }
        return null
    }

    /** A line was spoken at [now]; the next proactive update waits at least [MIN_GAP_MS]. */
    fun said(now: Long) { lastSaidAt = now }

    private fun track(task: LiveTask?, now: Long) {
        val running = task?.running
        val index = if (running == null) -1 else task.steps.lastIndexOf(running)
        if (index != stepIndex) {
            stepIndex = index
            stepSince = now
            stepGap = 0L
            stepNextAt = if (index < 0) Long.MAX_VALUE else now + LONG_STEP_MS
        }
        val thinkingAfterSteps = task != null && task.phase == TaskPhase.THINKING && task.steps.any { it.state != StepState.RUNNING }
        if (!thinkingAfterSteps) {
            thinkingSince = null
            thinkingSaid = false
        } else if (thinkingSince == null) thinkingSince = now
        if (task?.approval == null) approvalSaid = null
    }

    companion object {
        /** How long an action runs before it is mentioned. */
        const val LONG_STEP_MS = 10_000L

        /** How long the assistant thinks after its last action before it is mentioned. */
        const val LONG_THINKING_MS = 15_000L

        /** The least time between two proactive updates. */
        const val MIN_GAP_MS = 8_000L

        /**
         * What the reply under way is doing, in a sentence or two, for when you ask ("what's happening?").
         * [runningSince] is when the running action started, if known; [now] is the time.
         */
        fun describe(task: LiveTask?, now: Long, runningSince: Long? = null): String {
            if (task == null) return "Nothing is running right now."
            val done = doneSoFar(task.steps)
            val running = task.running
            val line = when (task.phase) {
                TaskPhase.WAITING_FOR_APPROVAL ->
                    "I'm waiting for your approval to ${task.approval?.let { label(it.action.id) } ?: "go on"}. It's in the chat."
                TaskPhase.RUNNING -> if (running == null) "I'm running an action." else {
                    val time = runningSince?.let { ", for ${duration(now - it)}" }.orEmpty()
                    "I'm working on: ${running.label}$time."
                }
                TaskPhase.THINKING -> if (task.steps.isEmpty()) "I'm thinking about it." else "I'm working out the next step."
                TaskPhase.WRITING -> "I'm writing the reply."
                TaskPhase.DONE -> return "That's done."
                TaskPhase.FAILED -> return "That didn't work${task.error?.let { ": $it" }.orEmpty().trimEnd('.')}."
                TaskPhase.STOPPED -> return "That was stopped."
            }
            return "$line $done".trim()
        }

        /** "Done so far: list files and search library." with how many didn't work; empty with no finished steps. */
        internal fun doneSoFar(steps: List<TaskStep>): String {
            val finished = steps.filter { it.state != StepState.RUNNING }
            if (finished.isEmpty()) return ""
            val labels = finished.map { it.label }.distinct()
            val named = if (labels.size <= 3) joinWords(labels) else joinWords(labels.take(2) + "${labels.size - 2} more")
            val failed = finished.count { it.state != StepState.DONE }
            val problems = when (failed) {
                0 -> ""
                1 -> if (finished.size == 1) " It didn't work." else " One didn't work."
                else -> " $failed didn't work."
            }
            return "Done so far: $named.$problems"
        }

        private fun joinWords(words: List<String>): String = when (words.size) {
            0 -> ""
            1 -> words[0]
            else -> words.dropLast(1).joinToString(", ") + " and " + words.last()
        }

        private fun label(toolId: String) = LiveTask.labelFor(toolId)

        /** "12 seconds", "about a minute", "about 3 minutes". */
        internal fun duration(ms: Long): String {
            val seconds = (ms / 1000).coerceAtLeast(1)
            return when {
                seconds == 1L -> "1 second"
                seconds < 60 -> "$seconds seconds"
                seconds < 90 -> "about a minute"
                else -> "about ${(seconds + 30) / 60} minutes"
            }
        }
    }
}

/**
 * Whether [text] only asks how the work is going ("what's happening?", "status", "are you done yet?"). While a reply
 * is under way such a question is answered at once from the live task, not sent to the model.
 */
fun isProgressQuestion(text: String): Boolean {
    val words = progressWords(text).filterNot { it in PROGRESS_FILLER }
    return words.isNotEmpty() && words.joinToString(" ") in PROGRESS_PHRASES
}

/** Lower-case words with apostrophes dropped, so "what's" and "whats" (as engines write it) match alike. */
private fun progressWords(text: String): List<String> =
    text.lowercase().replace("’", "").replace("'", "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

private val PROGRESS_FILLER = setOf("ok", "okay", "please", "hey", "um", "uh", "so", "just", "alright", "assistant", "now", "and")

private val PROGRESS_PHRASES = setOf(
    "status", "whats the status", "status update", "update", "any update", "any updates", "give me an update",
    "progress", "any progress", "whats the progress", "progress update",
    "hows it going", "how is it going", "hows it coming", "how is it coming along", "hows it coming along",
    "what are you doing", "what are you working on", "whats happening", "what is happening",
    "whats going on", "what is going on", "where are you at", "where are we at",
    "are you done", "are you done yet", "are you finished", "is it done", "is it done yet", "done yet",
    "how long", "how much longer", "how long will it take", "are you still working", "still working",
    "are you still there", "you still there",
)
