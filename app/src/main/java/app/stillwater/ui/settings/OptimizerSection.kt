package app.stillwater.ui.settings

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.formatModelSize
import app.stillwater.ai.optimize.JobOutcome
import app.stillwater.ai.optimize.JobVerdict
import app.stillwater.ai.optimize.Optimizer
import app.stillwater.ai.optimize.OptimizerPlan
import app.stillwater.ai.optimize.OptimizerState
import app.stillwater.ai.optimize.OptimizerSummary
import app.stillwater.ai.speech.OnDeviceVoice
import app.stillwater.ai.speech.OnDeviceVoices
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import app.stillwater.ai.speech.VOICE_SAMPLE
import app.stillwater.ai.speech.clampSpeechRate
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.theme.Sw
import app.stillwater.ui.theme.SwBorder
import app.stillwater.ui.theme.SwRadius
import app.stillwater.ui.theme.SwSize
import app.stillwater.ui.theme.SwSpace
import kotlin.math.roundToInt

/** The app's optimizer; null hides its card. The one place to connect #173: `appContainer().optimizer`. */
@Composable
internal fun appOptimizer(): Optimizer? = null

/** [OptimizerSection] with the app's voice settings and preview behind "Hear another". */
@Composable
internal fun OptimizerSection(optimizer: Optimizer, onTryIt: () -> Unit) {
    val c = appContainer()
    val speech by c.aiSettings.speech.collectAsStateWithLifecycle()
    OptimizerSection(
        optimizer, speech, onSpeech = c.aiSettings::setSpeech,
        preview = { settings, onPlaying ->
            c.localReadAloud.stopCurrent()
            c.localReadAloud.speak(VOICE_SAMPLE, settings.onDeviceVoice, clampSpeechRate(settings.speechRate), onPlaying = onPlaying)
        },
        onTryIt = onTryIt,
    )
}

/**
 * "Optimize my AI" (#174), the first thing in Settings → AI: the large card, its confirmation, the run's progress and
 * its results. After a run it's a small card until the app has better models.
 */
@Composable
internal fun OptimizerSection(
    optimizer: Optimizer,
    speech: SpeechSettings,
    onSpeech: (SpeechSettings) -> Unit,
    preview: suspend (SpeechSettings, onPlaying: () -> Unit) -> Unit,
    onTryIt: () -> Unit,
) {
    val vm = viewModel { OptimizerViewModel(optimizer) }
    val state by vm.state.collectAsStateWithLifecycle()
    val plan by vm.plan.collectAsStateWithLifecycle()
    val undo by vm.undo.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxWidth().padding(top = SwSpace.md), verticalArrangement = Arrangement.spacedBy(SwSpace.sm)) {
        when (val s = state) {
            is OptimizerState.Idle -> {
                val last = s.last
                if (last == null || s.betterModels) {
                    StartCard(last, plan == PlanState.Loading, enabled = undo != UndoState.Working, onStart = vm::prepare)
                } else {
                    LastRunCard(last, plan == PlanState.Loading, undo, speech, onSpeech, preview, onUndo = vm::undo, onCancelUndo = vm::cancelUndo, onRunAgain = vm::prepare)
                }
            }
            is OptimizerState.Running -> RunningCards(s, onStop = vm::stop)
            is OptimizerState.Finished -> FinishedCards(
                s.summary, undo, speech, onSpeech, preview,
                onTryIt = { vm.dismiss(); onTryIt() }, onUndo = vm::undo, onCancelUndo = vm::cancelUndo, onDone = vm::dismiss,
            )
            is OptimizerState.Failed -> FailedCard(s.message, plan == PlanState.Loading, onRetry = vm::prepare, onClose = vm::dismiss)
        }
        when {
            plan == PlanState.Failed -> Note("Couldn't check your device. Try again.", Sw.Danger)
            undo == UndoState.Done -> Note("Undone. Your AI is set up as it was before.", Sw.TextDim)
            undo == UndoState.Failed -> Note("Couldn't put your earlier setup back. Check your connection and try Undo again.", Sw.Danger)
        }
    }
    (plan as? PlanState.Ready)?.let { ConfirmDialog(it.plan, onStart = vm::start, onDismiss = vm::closePlan) }
    (undo as? UndoState.NeedsDownload)?.let { UndoDownloadDialog(it.missing, onDownload = { vm.undo(downloadMissing = true) }, onDismiss = vm::cancelUndo) }
}

/** The accent card that stands out from the settings below it. */
@Composable
private fun HeroCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = Sw.AccentDeep, contentColor = Sw.Text, shape = SwRadius.card, border = BorderStroke(SwBorder.width, Sw.Accent), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(SwSpace.xl), verticalArrangement = Arrangement.spacedBy(SwSpace.sm)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
private fun BigButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    Button(
        onClick, Modifier.fillMaxWidth().padding(top = SwSpace.sm).heightIn(min = 64.dp),
        enabled = enabled, shape = MaterialTheme.shapes.medium,
    ) { Text(label, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center) }
}

/** An outlined action whose edge stays visible on every palette. */
@Composable
private fun PlainButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick, modifier.heightIn(min = 56.dp), shape = MaterialTheme.shapes.medium, border = BorderStroke(SwBorder.width, Sw.BorderStrong),
    ) { Text(label, color = Sw.Text) }
}

/** Opens the confirmation, which first has to look at the device. */
@Composable
private fun PlanButton(label: String, loading: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    if (loading) {
        ProgressButton(label, {}, Modifier.fillMaxWidth().padding(top = SwSpace.sm).heightIn(min = 64.dp), running = true, runningLabel = "Checking your device…")
    } else BigButton(label, onClick, enabled)
}

@Composable
private fun Note(text: String, color: Color) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium, color = color,
        modifier = Modifier.padding(horizontal = SwSpace.md).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun StartCard(last: OptimizerSummary?, loading: Boolean, enabled: Boolean, onStart: () -> Unit) = HeroCard("Optimize my AI") {
    Text(
        if (last == null) "Finds the best AI for this device and sets it all up. Everything runs on your device."
        else "There's newer AI to try since ${runDate(last)}. Run it again to see if it's better on this device.",
        style = MaterialTheme.typography.bodyLarge,
    )
    PlanButton("Optimize", loading, enabled, onStart)
}

@Composable
private fun runDate(summary: OptimizerSummary): String =
    DateUtils.formatDateTime(LocalContext.current, summary.finishedAt, DateUtils.FORMAT_SHOW_DATE)

/** The confirmation: everything the person decides before a run, in one dialog. */
@Composable
private fun ConfirmDialog(plan: OptimizerPlan, onStart: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    var accepted by remember { mutableStateOf(emptySet<String>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Optimize your AI?", Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SwSpace.md)) {
                Text("Downloads up to ${formatModelSize(plan.maxDownloadBytes)}, usually less: it stops at the first one that suits each job.")
                if (plan.hasRoom) {
                    Text("Needs ${formatModelSize(plan.freeSpaceNeededBytes)} of free space. You have ${formatModelSize(plan.freeSpaceBytes)}.")
                } else {
                    Text(
                        "Not enough room. It needs ${formatModelSize(plan.freeSpaceNeededBytes)} of free space and you have " +
                            "${formatModelSize(plan.freeSpaceBytes)}. Free up at least ${roomShortage(plan)} more, then try again.",
                        color = Sw.Danger,
                    )
                }
                Text(
                    if (plan.wifiOnly) "Plug your device in and stay on Wi-Fi. It only downloads on Wi-Fi."
                    else "Plug your device in and stay on Wi-Fi. Mobile data is allowed in your settings, so without Wi-Fi this could cost you.",
                )
                if (plan.keptCustom.isNotEmpty()) {
                    Text("You added your own model for ${jobList(plan.keptCustom)}. It stays as it is.")
                }
                plan.needsAcceptance.forEach { spec ->
                    Terms(spec, spec.id in accepted) { on -> accepted = if (on) accepted + spec.id else accepted - spec.id }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onStart(accepted) }, enabled = plan.hasRoom) { Text("Start") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
        containerColor = Sw.Sidebar,
    )
}

/** Terms the person has to accept before this model may be downloaded; leaving the box empty skips it. */
@Composable
private fun Terms(spec: ModelSpec, accepted: Boolean, onAccept: (Boolean) -> Unit) {
    val uris = LocalUriHandler.current
    HorizontalDivider(color = Sw.Hairline)
    Text(
        "Optional: one choice for ${jobFor(spec)} has its own terms", style = MaterialTheme.typography.titleSmall,
        color = Sw.Text, modifier = Modifier.semantics { heading() },
    )
    Text("It's only tried if you accept them. Leave the box empty to go ahead without it.")
    termsSummary(spec)?.let { Text(it) }
    TextButton(onClick = { runCatching { uris.openUri(spec.licence.url) } }) { Text("Read the full terms (${spec.licence.name}) ›") }
    Row(
        Modifier.fillMaxWidth().heightIn(min = SwSize.minTouch).toggleable(accepted, role = Role.Checkbox, onValueChange = onAccept),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SwSpace.md),
    ) {
        Checkbox(accepted, onCheckedChange = null)
        Text("I accept these terms", color = Sw.Text)
    }
}

@Composable
private fun UndoDownloadDialog(missing: List<ModelSpec>, onDownload: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Download your earlier setup again?") },
    text = {
        Text(
            "Part of it was removed to make room. Putting it back downloads ${formatModelSize(missing.sumOf { it.downloadBytes })}. " +
                "Until then, your AI stays as it is now.",
        )
    },
    confirmButton = { TextButton(onClick = onDownload) { Text("Download") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    containerColor = Sw.Sidebar,
)

@Composable
private fun RunningCards(running: OptimizerState.Running, onStop: () -> Unit) {
    var askStop by remember { mutableStateOf(false) }
    SettingsCard {
        // Announced when the step changes. The percentage and time left aren't, or TalkBack would never stop.
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; heading() }) {
            Text(headline(running), style = MaterialTheme.typography.headlineSmall, color = Sw.Text)
            Text(activity(running), style = MaterialTheme.typography.bodyMedium, color = if (running.pause == null) Sw.TextDim else Sw.Warning)
        }
        ProgressButton(
            "Optimizing", {}, Modifier.fillMaxWidth().padding(vertical = SwSpace.sm).heightIn(min = 56.dp),
            running = true, progress = running.progress, runningLabel = "${(running.progress.coerceIn(0f, 1f) * 100).roundToInt()}% done",
        )
        if (running.pause == null) Text(remainingLabel(running.remainingMs), style = MaterialTheme.typography.bodyMedium, color = Sw.Text)
        Text("You can leave this screen. Plugged in and on Wi-Fi is best.", style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim)
    }
    SettingsCard {
        steps(running).forEachIndexed { i, (label, step) ->
            if (i > 0) HorizontalDivider(color = Sw.Hairline)
            StepRow(label, step)
        }
    }
    PlainButton("Stop", Modifier.fillMaxWidth()) { askStop = true }
    Text(
        "Your current setup stays until this finishes.", Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim, textAlign = TextAlign.Center,
    )
    if (askStop) {
        AlertDialog(
            onDismissRequest = { askStop = false },
            title = { Text("Stop optimizing?") },
            text = { Text("Your AI stays set up as it was before.") },
            confirmButton = { TextButton(onClick = { askStop = false; onStop() }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { askStop = false }) { Text("Keep going") } },
            containerColor = Sw.Sidebar,
        )
    }
}

/** An icon as tall as the row's first line, so it stays beside it at any text size. */
@Composable
private fun rowIcon(): Dp = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }

@Composable
private fun StepRow(label: String, step: StepState) = Row(
    Modifier.fillMaxWidth().heightIn(min = SwSize.minTouch).semantics(mergeDescendants = true) { stateDescription = step.label },
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SwSpace.md),
) {
    Box(Modifier.size(rowIcon())) {
        when (step) {
            StepState.DONE -> Icon(Icons.Rounded.Check, null, Modifier.fillMaxSize(), tint = Sw.Accent)
            StepState.CURRENT -> Icon(Icons.Rounded.RadioButtonChecked, null, Modifier.fillMaxSize(), tint = Sw.Accent)
            StepState.WAITING -> Unit
        }
    }
    Text(
        label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (step == StepState.CURRENT) FontWeight.SemiBold else null,
        color = if (step == StepState.WAITING) Sw.TextMuted else Sw.Text,
    )
}

@Composable
private fun FinishedCards(
    summary: OptimizerSummary, undo: UndoState, speech: SpeechSettings, onSpeech: (SpeechSettings) -> Unit,
    preview: suspend (SpeechSettings, () -> Unit) -> Unit,
    onTryIt: () -> Unit, onUndo: () -> Unit, onCancelUndo: () -> Unit, onDone: () -> Unit,
) {
    val (title, text) = finishedText(summary)
    HeroCard(title) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        // It opens the chat, so there has to be one.
        if (summary.outcomes.any { it.job == OptimizerJob.CHAT && it.verdict != JobVerdict.OFF }) BigButton("Try it", onTryIt)
    }
    Results(summary, undo, speech, onSpeech, preview, onUndo, onCancelUndo)
    TextButton(onClick = onDone, Modifier.fillMaxWidth().heightIn(min = SwSize.minTouch)) { Text("Done") }
}

/** One line per job, then Undo and Details. */
@Composable
private fun Results(
    summary: OptimizerSummary, undo: UndoState, speech: SpeechSettings, onSpeech: (SpeechSettings) -> Unit,
    preview: suspend (SpeechSettings, () -> Unit) -> Unit, onUndo: () -> Unit, onCancelUndo: () -> Unit,
) {
    var details by rememberSaveable { mutableStateOf(false) }
    SettingsCard {
        summary.outcomes.forEachIndexed { i, outcome ->
            if (i > 0) HorizontalDivider(color = Sw.Hairline)
            OutcomeRow(outcome) {
                if (outcome.job == OptimizerJob.READ_ALOUD && (outcome.verdict == JobVerdict.WORKS || outcome.verdict == JobVerdict.SLOW)) {
                    HearAnother(speech, onSpeech, preview)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SwSpace.md), verticalAlignment = Alignment.CenterVertically) {
        val button = Modifier.weight(1f).heightIn(min = 56.dp)
        if (undo == UndoState.Working) {
            ProgressButton("Undo", {}, button, running = true, runningLabel = "Undoing…", onCancel = onCancelUndo)
        } else if (summary.canUndo) {
            PlainButton("Undo", button, onUndo)
        }
        PlainButton("Details", button.semantics { stateDescription = if (details) "Expanded" else "Collapsed" }) { details = !details }
    }
    if (details) SettingsCard {
        summary.outcomes.forEachIndexed { i, outcome ->
            if (i > 0) HorizontalDivider(color = Sw.Hairline, modifier = Modifier.padding(vertical = SwSpace.xs))
            OutcomeDetails(outcome)
        }
    }
}

@Composable
private fun OutcomeRow(outcome: JobOutcome, action: @Composable ColumnScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = SwSize.minTouch).padding(vertical = SwSpace.sm),
    horizontalArrangement = Arrangement.spacedBy(SwSpace.md),
) {
    val (icon: ImageVector, tint) = when (outcome.verdict) {
        JobVerdict.WORKS, JobVerdict.KEPT_CUSTOM -> Icons.Rounded.Check to Sw.Accent
        JobVerdict.SLOW -> Icons.Rounded.HourglassBottom to Sw.Warning
        JobVerdict.OFF -> Icons.Rounded.Block to Sw.TextMuted
    }
    Icon(icon, null, Modifier.size(rowIcon()), tint = tint)
    Column(Modifier.weight(1f)) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
            Text(outcome.job.title, style = MaterialTheme.typography.bodyLarge, color = Sw.Text)
            Text(outcomeLine(outcome), style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim)
        }
        action()
    }
}

/** The next speaker of the voice model in use, or null when there's no other one or something else reads aloud. */
internal fun nextVoice(speech: SpeechSettings): SpeechSettings? {
    if (speech.output != SpeechBackend.ON_DEVICE) return null
    val current = OnDeviceVoice.parse(speech.onDeviceVoice)
    val voices = OnDeviceVoices.of(current.model).choices()
    if (voices.size < 2) return null
    val next = voices[(voices.indexOfFirst { it.id == current.voice } + 1) % voices.size]
    return speech.copy(onDeviceVoice = OnDeviceVoice(current.model, next.id).key)
}

/** Switches to the next speaker and reads the sample in it; the choice is the one in the speech settings. */
@Composable
private fun HearAnother(speech: SpeechSettings, onSpeech: (SpeechSettings) -> Unit, preview: suspend (SpeechSettings, () -> Unit) -> Unit) {
    val next = nextVoice(speech) ?: return
    val current = OnDeviceVoice.parse(speech.onDeviceVoice)
    Text("Now: ${OnDeviceVoices.of(current.model).labelOf(current.voice)}", style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim)
    VoiceTestButton("Hear another", Modifier.padding(top = SwSpace.xs).heightIn(min = SwSize.minTouch)) { onPlaying ->
        onSpeech(next)
        preview(next, onPlaying)
    }
}

@Composable
private fun OutcomeDetails(outcome: JobOutcome) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SwSpace.xs)) {
    Text(outcome.job.title, style = MaterialTheme.typography.titleSmall, color = Sw.Text, modifier = Modifier.semantics { heading() })
    Text(outcome.model?.let { "Using $it" } ?: "Using nothing", style = MaterialTheme.typography.bodyMedium, color = Sw.Text)
    val metrics = outcome.metrics
    if (outcome.tried.isEmpty() && metrics != null) DetailLine(figures(outcome.job, metrics))
    outcome.tried.forEach { DetailLine("${it.name}: ${triedLine(outcome.job, it)}") }
}

@Composable
private fun DetailLine(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)

@Composable
private fun FailedCard(message: String, loading: Boolean, onRetry: () -> Unit, onClose: () -> Unit) = SettingsCard {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; heading() }) {
        Text("That didn't work", style = MaterialTheme.typography.headlineSmall, color = Sw.Text)
        Text(message, style = MaterialTheme.typography.bodyLarge, color = Sw.Text)
        Text("Nothing changed: your AI is set up as it was before.", style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim)
    }
    PlanButton("Try again", loading, onClick = onRetry)
    TextButton(onClick = onClose, Modifier.fillMaxWidth().heightIn(min = SwSize.minTouch)) { Text("Close") }
}

/** After a run: when it was, Run again, and the results on request, so trying it first doesn't lose Undo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LastRunCard(
    last: OptimizerSummary, loading: Boolean, undo: UndoState, speech: SpeechSettings, onSpeech: (SpeechSettings) -> Unit,
    preview: suspend (SpeechSettings, () -> Unit) -> Unit, onUndo: () -> Unit, onCancelUndo: () -> Unit, onRunAgain: () -> Unit,
) {
    var results by rememberSaveable { mutableStateOf(false) }
    SettingsCard {
        Text("Optimized on ${runDate(last)}", style = MaterialTheme.typography.titleMedium, color = Sw.Text, modifier = Modifier.semantics { heading() })
        FlowRow(Modifier.padding(top = SwSpace.xs), horizontalArrangement = Arrangement.spacedBy(SwSpace.sm), itemVerticalAlignment = Alignment.CenterVertically) {
            ProgressButton(
                "Run again", onRunAgain, Modifier.heightIn(min = SwSize.minTouch), running = loading,
                runningLabel = "Checking your device…", enabled = undo != UndoState.Working,
            )
            TextButton(onClick = { results = !results }, Modifier.heightIn(min = SwSize.minTouch)) { Text(if (results) "Hide results" else "See results") }
        }
    }
    if (results) Results(last, undo, speech, onSpeech, preview, onUndo, onCancelUndo)
}
