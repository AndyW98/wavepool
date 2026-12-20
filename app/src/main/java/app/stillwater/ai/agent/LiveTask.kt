package app.stillwater.ai.agent

import app.stillwater.ai.sandbox.ActivityOutcome

/**
 * What a chat's assistant is doing right now (#93): the reply under way, the actions it has run in this reply, and an
 * approval it is waiting on. Built from the [AgentEvent]s of one reply by [on]; a pure value, so the task card, the
 * shell's strip and the tests all read the same state.
 */
data class LiveTask(
    val chatId: String,
    val startedAt: Long,
    val phase: TaskPhase = TaskPhase.THINKING,
    val steps: List<TaskStep> = emptyList(),
    /** The action the assistant is waiting for the owner to allow or deny; null when it isn't waiting. */
    val approval: PendingApproval? = null,
    /** Why the reply failed, once [phase] is [TaskPhase.FAILED]. */
    val error: String? = null,
    val pauseRequested: Boolean = false,
    val paused: Boolean = false,
    /** Can be continued with the owner's **Continue**: an interrupted reply, or one paused at the step limit. */
    val recoverable: Boolean = false,
    /** #147: the reply paused after this many tool rounds (the per-reply limit); null when it didn't. */
    val pausedAfterRounds: Int? = null,
) {
    /** Still replying: thinking, writing, running an action or waiting for an approval. */
    val active: Boolean get() = phase in ACTIVE

    /** The step running now, if any. */
    val running: TaskStep? get() = steps.lastOrNull { it.state == StepState.RUNNING }

    /** One reply's events, folded in order. Unknown events change nothing. */
    fun on(event: AgentEvent): LiveTask = when (event) {
        is AgentEvent.Text -> if (event.delta.isBlank() || !active) this else copy(phase = TaskPhase.WRITING)
        is AgentEvent.NeedsApproval -> copy(phase = TaskPhase.WAITING_FOR_APPROVAL, approval = event.approval)
        is AgentEvent.ActionStarted -> copy(
            phase = TaskPhase.RUNNING, approval = null,
            steps = steps + TaskStep(event.id, labelFor(event.id), StepState.RUNNING),
        )
        is AgentEvent.ActionResult -> {
            // A plugin's steps are nested: the result belongs to the latest running step with this id.
            val index = steps.indexOfLast { it.id == event.id && it.state == StepState.RUNNING }
            if (index < 0) this else copy(
                phase = if (steps.count { it.state == StepState.RUNNING } > 1) TaskPhase.RUNNING else TaskPhase.THINKING,
                steps = steps.toMutableList().also {
                    it[index] = it[index].copy(state = stateOf(event.text), result = preview(event.text))
                },
            )
        }
        is AgentEvent.ToolRound -> copy(phase = TaskPhase.THINKING, approval = null)
        is AgentEvent.Failed -> failed(event.message)
        AgentEvent.Done -> copy(phase = TaskPhase.DONE, approval = null)
        // Not a failure: the reply stopped between rounds, so it ends as stopped and can be continued.
        is AgentEvent.Paused -> copy(
            phase = TaskPhase.STOPPED, approval = null, steps = endRunning(), recoverable = true,
            pausedAfterRounds = event.rounds,
        )
        is AgentEvent.Context, is AgentEvent.ContextFitted -> this
    }

    /**
     * The owner answered the approval card. A denial ends that step before it starts, so it is recorded as a step of
     * its own; an allowed action shows up when it starts.
     */
    fun decided(decision: Decision): LiveTask {
        val asked = approval ?: return this
        return if (decision == Decision.DENY) copy(
            phase = TaskPhase.THINKING, approval = null,
            steps = steps + TaskStep(asked.action.id, labelFor(asked.action.id), StepState.DENIED, "Denied"),
        ) else copy(phase = TaskPhase.THINKING, approval = null)
    }

    fun failed(message: String): LiveTask = copy(phase = TaskPhase.FAILED, error = message, approval = null, steps = endRunning())

    fun stopped(): LiveTask = if (active) copy(phase = TaskPhase.STOPPED, approval = null, steps = endRunning()) else this

    /** The reply ended without a [AgentEvent.Done] or failure (e.g. no connection): an error if there is one. */
    fun ended(error: String?): LiveTask = when {
        !active -> this
        error != null -> failed(error)
        else -> copy(phase = TaskPhase.DONE, approval = null, steps = endRunning())
    }

    private fun endRunning() = steps.map { if (it.state == StepState.RUNNING) it.copy(state = StepState.STOPPED) else it }

    companion object {
        private val ACTIVE = setOf(TaskPhase.THINKING, TaskPhase.WRITING, TaskPhase.RUNNING, TaskPhase.WAITING_FOR_APPROVAL)

        /**
         * A tool id as people read it: `search_library` → "search library". #86: a screen read says so plainly, so the
         * task card shows "Reading your screen" while it runs.
         */
        fun labelFor(id: String): String = LABELS[id] ?: id.replace('_', ' ')

        private val LABELS = mapOf(
            "phone_read_screen" to "Read your screen",
            // #87: acting on the phone shows on the task card in plain words.
            "phone_open_app" to "Open an app on your phone",
            "phone_open_link" to "Open a link on your phone",
            "phone_tap" to "Tap on your phone",
            "phone_type" to "Type on your phone",
            "phone_scroll" to "Scroll on your phone",
            "phone_navigate" to "Navigate on your phone",
        )

        /** The first line of a result, short enough for a row. */
        fun preview(result: String, max: Int = 140): String {
            val line = result.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
            return if (line.length <= max) line else line.take(max - 1).trimEnd() + "…"
        }

        private fun stateOf(result: String): StepState = when (actionOutcome(result)) {
            ActivityOutcome.DONE -> StepState.DONE
            ActivityOutcome.DENIED -> StepState.DENIED
            ActivityOutcome.REFUSED -> StepState.REFUSED
            ActivityOutcome.FAILED -> StepState.FAILED
        }
    }
}

enum class TaskPhase(val label: String) {
    THINKING("Thinking"),
    WRITING("Writing"),
    RUNNING("Running"),
    WAITING_FOR_APPROVAL("Needs your approval"),
    DONE("Done"),
    FAILED("Failed"),
    STOPPED("Stopped"),
}

enum class StepState(val label: String) {
    RUNNING("Running"),
    DONE("Done"),
    FAILED("Failed"),
    DENIED("Denied"),
    /** The sandbox refused it. */
    REFUSED("Not in this sandbox"),
    /** The reply was stopped or failed while it ran. */
    STOPPED("Stopped"),
}

/** One action of a reply: [id] is the tool's id, [result] the first line of what it returned. */
data class TaskStep(val id: String, val label: String, val state: StepState, val result: String? = null)
