package app.stillwater.ui.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.StepState
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ai.agent.TaskStep
import app.stillwater.ai.speech.VoicePhase
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.delay

/**
 * How much of a live task a place shows (#93). The full-screen chat has room for every step and what it returned; the
 * companion chat beside a file shows one line until tapped; in a voice call the owner is listening, not reading, so it
 * is one line without results. Approvals always show in full (they need a tap) whatever the density.
 */
enum class TaskDensity(val expandedByDefault: Boolean, val showsResults: Boolean) {
    FULL(expandedByDefault = true, showsResults = true),
    COMPACT(expandedByDefault = false, showsResults = true),
    VOICE(expandedByDefault = false, showsResults = false),
}

/** The density for a chat: a voice call wins, then full screen (the chat home or a focused chat) over the companion. */
internal fun taskDensity(fullScreen: Boolean, inVoiceCall: Boolean): TaskDensity = when {
    inVoiceCall -> TaskDensity.VOICE
    fullScreen -> TaskDensity.FULL
    else -> TaskDensity.COMPACT
}

/** Whether a chat shows its task card: while the reply runs, and after a failure until dismissed or the next message. */
internal fun LiveTask.showsCard(): Boolean = active || phase == TaskPhase.FAILED || recoverable

/** Elapsed time as a clock reads: `0:07`, `12:03`, `1:02:03`. */
internal fun formatElapsed(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

/** What the assistant is doing, in a few words. */
internal fun taskHeadline(task: LiveTask): String {
    if (task.active && task.phase != TaskPhase.WAITING_FOR_APPROVAL) {
        if (task.paused) return "Paused"
        if (task.pauseRequested) return "Pausing after this step"
    }
    return taskPhaseHeadline(task)
}

private fun taskPhaseHeadline(task: LiveTask): String = when (task.phase) {
    TaskPhase.THINKING -> "Thinking"
    TaskPhase.WRITING -> "Writing the reply"
    TaskPhase.RUNNING -> task.running?.let { "Running ${it.label}" } ?: "Running"
    TaskPhase.WAITING_FOR_APPROVAL -> task.approval?.let { "Needs your approval: ${LiveTask.labelFor(it.action.id)}" }
        ?: TaskPhase.WAITING_FOR_APPROVAL.label
    TaskPhase.FAILED -> "Couldn't finish"
    TaskPhase.DONE -> "Done"
    TaskPhase.STOPPED -> if (task.pausedAfterRounds != null) "Paused at the step limit" else "Stopped"
}

/** #147: why a reply paused at the step limit, under its card's header. */
internal fun stepLimitNote(rounds: Int): String =
    "Paused after $rounds rounds of actions so a long task doesn’t run on unchecked. " +
        "Continue lets it carry on from where it stopped."


/** One line for the card's header and the shell's strip: headline, steps so far and elapsed time. */
internal fun taskSummary(task: LiveTask, elapsedMs: Long): String = buildList {
    add(taskHeadline(task))
    when (val count = task.steps.size) {
        0 -> Unit
        1 -> add("1 step")
        else -> add("$count steps")
    }
    if (task.active) add(formatElapsed(elapsedMs))
}.joinToString(" · ")

/** The call strip's line: `Voice call · Listening · 1:23`. */
internal fun callSummary(phase: VoicePhase, elapsedMs: Long): String = buildList {
    add("Voice call")
    phase.label.trimEnd('…').takeIf(String::isNotBlank)?.let(::add)
    add(formatElapsed(elapsedMs))
}.joinToString(" · ")

/** Milliseconds since [startedAt], ticking every second while [ticking]. */
@Composable
internal fun rememberElapsed(startedAt: Long, ticking: Boolean): Long {
    var now by remember(startedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAt, ticking) {
        while (ticking) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now - startedAt
}

/**
 * A reply's live status (#93): one line (what it is doing, steps, time) that expands to the steps it ran, how each
 * ended and, at [TaskDensity.showsResults], the first line each returned. A failed reply shows why, with Retry.
 */
@Composable
internal fun LiveTaskCard(
    task: LiveTask,
    density: TaskDensity,
    onRetry: (() -> Unit)?,
    onDismiss: () -> Unit,
    onTogglePause: (() -> Unit)? = null,
) {
    var expanded by rememberSaveable(task.startedAt, density) { mutableStateOf(density.expandedByDefault) }
    val elapsed = rememberElapsed(task.startedAt, task.active)
    val failed = task.phase == TaskPhase.FAILED
    Surface(
        color = Sw.Sidebar, contentColor = Sw.Text, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = task.steps.isNotEmpty(), role = Role.Button) { expanded = !expanded }
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        if (task.steps.isNotEmpty()) stateDescription = if (expanded) "Expanded" else "Collapsed"
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    failed -> Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(16.dp), tint = Sw.Danger)
                    task.phase == TaskPhase.WAITING_FOR_APPROVAL -> Icon(Icons.Rounded.Block, null, Modifier.size(16.dp), tint = Sw.Warning)
                    task.pausedAfterRounds != null -> Icon(Icons.Rounded.Pause, null, Modifier.size(16.dp), tint = Sw.TextDim)
                    else -> CircularProgressIndicator(Modifier.size(14.dp), color = Sw.Accent, trackColor = Sw.Hairline, strokeWidth = 2.dp)
                }
                Text(
                    taskSummary(task, elapsed), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        failed -> Sw.Danger
                        task.phase == TaskPhase.WAITING_FOR_APPROVAL -> Sw.Warning
                        else -> Sw.TextDim
                    },
                )
                if (task.steps.isNotEmpty()) {
                    Icon(
                        if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        if (expanded) "Hide steps" else "Show steps", Modifier.size(18.dp), tint = Sw.TextDim,
                    )
                }
                if (failed || task.recoverable) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Close, "Dismiss", Modifier.size(16.dp), tint = Sw.TextDim)
                    }
                }
            }
            if (task.active && task.approval == null && onTogglePause != null) {
                TextButton(onClick = onTogglePause) { Text(if (task.pauseRequested) "Resume" else "Pause") }
            }
            if (expanded && task.steps.isNotEmpty()) {
                Column(
                    Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    task.steps.forEach { TaskStepRow(it, density.showsResults) }
                }
            }
            if (task.recoverable) {
                Text(
                    task.pausedAfterRounds?.let(::stepLimitNote) ?: "Wave Pool closed before this reply finished.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (onRetry != null) TextButton(onClick = onRetry) { Text("Continue") }
            }
            if (failed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(task.error.orEmpty(), Modifier.weight(1f), color = Sw.Danger, style = MaterialTheme.typography.bodyMedium)
                    if (onRetry != null) TextButton(onClick = onRetry) { Text("Retry") }
                }
            }
        }
    }
}

@Composable
private fun TaskStepRow(step: TaskStep, showResult: Boolean) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(16.dp).padding(top = 2.dp), contentAlignment = Alignment.Center) {
            when (step.state) {
                StepState.RUNNING -> CircularProgressIndicator(Modifier.size(12.dp), color = Sw.Accent, trackColor = Sw.Hairline, strokeWidth = 2.dp)
                else -> Icon(stepIcon(step.state), null, Modifier.size(14.dp), tint = stepTint(step.state))
            }
        }
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { stateDescription = step.state.label }) {
            Text(step.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val result = step.result?.takeIf { showResult && it.isNotBlank() }
                ?: step.state.takeIf { it != StepState.DONE && it != StepState.RUNNING }?.label
            result?.let {
                Text(it, color = Sw.TextDim, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun stepIcon(state: StepState): ImageVector = when (state) {
    StepState.DONE -> Icons.Rounded.Check
    StepState.DENIED, StepState.REFUSED -> Icons.Rounded.Block
    StepState.FAILED -> Icons.Rounded.ErrorOutline
    StepState.STOPPED, StepState.RUNNING -> Icons.Rounded.Close
}

@Composable
private fun stepTint(state: StepState) = when (state) {
    StepState.DONE -> Sw.Accent
    StepState.FAILED -> Sw.Danger
    StepState.DENIED, StepState.REFUSED -> Sw.Warning
    StepState.STOPPED, StepState.RUNNING -> Sw.TextMuted
}

/**
 * The persistent voice-call strip (#93): a thin line that the call is on, what it is doing and for how long. In the
 * call's own chat it is status only (voice mode's controls are below); elsewhere it offers [onOpen] and [onEnd].
 */
@Composable
internal fun VoiceCallStrip(
    phase: VoicePhase,
    startedAt: Long,
    modifier: Modifier = Modifier,
    onOpen: (() -> Unit)? = null,
    onEnd: (() -> Unit)? = null,
) {
    val elapsed = rememberElapsed(startedAt, ticking = true)
    Surface(color = Sw.Sidebar, contentColor = Sw.Text, modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 12.dp).heightIn(min = 36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.GraphicEq, null, Modifier.size(16.dp), tint = Sw.Accent)
            Text(
                callSummary(phase, elapsed), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (phase == VoicePhase.WAITING_FOR_APPROVAL) Sw.Warning else Sw.TextDim,
            )
            if (onOpen != null) TextButton(onClick = onOpen) { Text("Open chat") }
            if (onEnd != null) TextButton(onClick = onEnd) { Text("End", color = Sw.Danger) }
        }
    }
}
