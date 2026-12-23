package app.stillwater.ui.settings

import android.content.ClipData
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.models.AndroidDeviceProbe
import app.stillwater.ai.models.ModelState
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.models.deviceName
import app.stillwater.ai.models.formatModelSize
import app.stillwater.ai.models.sizeLine
import app.stillwater.ai.speech.OnDeviceVoice
import app.stillwater.ai.speech.OnDeviceVoiceModel
import app.stillwater.ai.speech.OnDeviceVoices
import app.stillwater.ai.speech.SpeechSettings
import app.stillwater.ai.speech.VOICE_SAMPLE
import app.stillwater.ai.speech.VoiceMeasurement
import app.stillwater.ai.speech.clampSpeechRate
import app.stillwater.ai.speech.withOnDeviceModel
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.ModelSetupButton
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Reading aloud on this phone (#163): the voice model (each downloaded only when set up here), its voice, a Test
 * button and a comparison of the downloaded models.
 */
@Composable
internal fun OnDeviceVoiceSettings(speech: SpeechSettings, enabled: Boolean, onChange: (SpeechSettings) -> Unit) {
    val c = appContainer()
    val store = c.modelStore
    val states = OnDeviceVoices.all.associate { it.useCase to store.state(it.useCase).collectAsStateWithLifecycle().value }
    val chosen = OnDeviceVoice.parse(speech.onDeviceVoice)
    val model = OnDeviceVoices.of(chosen.model)
    VoiceModelPicker(chosen.model, states, enabled) {
        if (it != chosen.model) {
            c.localReadAloud.stopCurrent()
            onChange(speech.withOnDeviceModel(it))
        }
    }
    VoiceModelAbout(model)
    key(chosen.model) {
        OnDeviceVoicePicker(
            chosen = chosen,
            enabled = enabled,
            state = states.getValue(chosen.model),
            loadVoices = { c.localReadAloud.voices(chosen.model) },
            speak = { text, voice, onPlaying ->
                c.localReadAloud.stopCurrent()
                c.localReadAloud.speak(text, voice, clampSpeechRate(speech.speechRate), onPlaying = onPlaying)
            },
            onSetUp = {
                if (!store.termsAccepted(model.spec)) store.acceptTerms(model.spec) // the picker asked
                store.setUp(chosen.model)
            },
            termsAccepted = { store.termsAccepted(model.spec) },
            onCancelSetup = { store.cancelSetup(chosen.model) },
            onDelete = { c.localReadAloud.stopCurrent(); store.delete(chosen.model) },
            onSelect = { onChange(speech.copy(onDeviceVoice = it)) },
        )
    }
    val context = LocalContext.current.applicationContext
    val probe = remember { AndroidDeviceProbe(context) }
    VoiceComparison(
        voices = OnDeviceVoices.all.filter { states[it.useCase] is ModelState.Ready }.map {
            OnDeviceVoice.parse(speech.withOnDeviceModel(it.useCase).onDeviceVoice)
        },
        enabled = enabled,
        play = { voice, onPlaying ->
            c.localReadAloud.stopCurrent()
            c.localReadAloud.speak(VOICE_SAMPLE, voice.key, onPlaying = onPlaying)
        },
        measure = { voice ->
            c.localReadAloud.stopCurrent()
            c.localReadAloud.measure(voice, probe, SystemClock::elapsedRealtime)
        },
    )
}

@Composable
private fun VoiceModelPicker(selected: UseCase, states: Map<UseCase, ModelState>, enabled: Boolean, onSelect: (UseCase) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    SwSelect(OnDeviceVoices.of(selected).name, expanded, { expanded = it }, label = "Voice model", enabled = enabled) {
        VoiceModelMenuItems(selected, states) { expanded = false; onSelect(it) }
    }
}

/** One row per voice model: its name and whether it's on this phone or how much it downloads. */
@Composable
internal fun VoiceModelMenuItems(selected: UseCase, states: Map<UseCase, ModelState>, onPick: (UseCase) -> Unit) {
    OnDeviceVoices.all.forEach { model ->
        SwMenuItem(
            model.name, selected = model.useCase == selected, onClick = { onPick(model.useCase) },
            supporting = voiceModelStatus(model, states[model.useCase] ?: ModelState.Missing),
        )
    }
}

internal fun voiceModelStatus(model: OnDeviceVoiceModel, state: ModelState): String = when (state) {
    is ModelState.Ready -> "On this phone"
    is ModelState.Downloading, is ModelState.Preparing -> "Setting up"
    is ModelState.Failed, ModelState.Missing -> "${formatModelSize(model.spec.downloadBytes)} download"
}

@Composable
private fun VoiceModelAbout(model: OnDeviceVoiceModel) {
    val uris = LocalUriHandler.current
    Text(
        "${model.about} English, read on this phone.", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = { uris.openUri(model.spec.licence.url) }) { Text("Licence: ${model.spec.licence.name} ›") }
}

/**
 * The voice drop-down (readable names) and a Test button that reads [VOICE_SAMPLE]. Until the model is set up the
 * button offers Set up instead, and Kokoro lists its known voices.
 */
@Composable
internal fun OnDeviceVoicePicker(
    chosen: OnDeviceVoice,
    enabled: Boolean,
    state: ModelState,
    loadVoices: suspend () -> List<String>,
    speak: suspend (text: String, voice: String, onPlaying: () -> Unit) -> Unit,
    onSetUp: () -> Unit,
    onCancelSetup: () -> Unit,
    onDelete: () -> Unit,
    onSelect: (String) -> Unit,
    /** False when the model has terms the person must accept before it is set up. */
    termsAccepted: () -> Boolean = { true },
) {
    val model = OnDeviceVoices.of(chosen.model)
    var askTerms by remember { mutableStateOf(false) }
    val ready = state is ModelState.Ready
    var modelVoices by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(ready) {
        // Only Kokoro has to be asked; asking loads the model.
        modelVoices = if (ready && model.voices == null) {
            try {
                loadVoices()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null // keep the known list
            }
        } else null
    }
    var expanded by remember { mutableStateOf(false) }
    SwSelect(model.labelOf(chosen.voice), expanded, { expanded = it }, label = "Voice", enabled = enabled) {
        VoiceMenuItems(model, modelVoices) { expanded = false; onSelect(it) }
    }
    if (ready) {
        VoiceTestButton { onPlaying -> speak(VOICE_SAMPLE, chosen.key, onPlaying) }
        DeleteVoiceModel(model, enabled, onDelete)
    } else {
        Text("Needs a download: ${sizeLine(model.spec)}.", color = Sw.Warning, style = MaterialTheme.typography.bodySmall)
        if (state is ModelState.Failed) Text(state.message, color = Sw.Danger, style = MaterialTheme.typography.bodySmall)
        ModelSetupButton(
            state, { if (termsAccepted()) onSetUp() else askTerms = true }, label = "Set up ${model.name}", onCancel = onCancelSetup,
        )
        if (askTerms) AcceptTermsDialog(model.spec, onAccept = { askTerms = false; onSetUp() }, onDismiss = { askTerms = false })
    }
}

/** One row per voice, by its readable name; picking one reports its [OnDeviceVoice.key]. */
@Composable
internal fun VoiceMenuItems(model: OnDeviceVoiceModel, modelVoices: List<String>?, onPick: (String) -> Unit) {
    model.choices(modelVoices).forEach { option ->
        SwMenuItem(option.label, onClick = { onPick(OnDeviceVoice(model.useCase, option.id).key) })
    }
}

@Composable
private fun DeleteVoiceModel(model: OnDeviceVoiceModel, enabled: Boolean, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }, enabled = enabled) { Text("Delete ${model.name}", color = Sw.Danger) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete ${model.name}?") },
            text = {
                Text(
                    "It frees about ${formatModelSize(model.spec.installedBytes)}. Setting it up again downloads " +
                        "${formatModelSize(model.spec.downloadBytes)}. Read aloud on this device won't work until you set it up again or choose another voice model.",
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; onDelete() }) { Text("Delete", color = Sw.Danger) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

private enum class CompareStep(val label: String) { Loading("Loading…"), Speaking("Speaking…"), Measuring("Measuring…") }

/**
 * "Compare voices": every downloaded model reads the same sentence, one at a time, and can be measured on this phone.
 * The results stay on the screen until it's left; Copy results puts them on the clipboard as a table.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceComparison(
    voices: List<OnDeviceVoice>,
    enabled: Boolean,
    play: suspend (OnDeviceVoice, onPlaying: () -> Unit) -> Unit,
    measure: suspend (OnDeviceVoice) -> VoiceMeasurement,
) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) { Text(if (open) "Hide comparison" else "Compare voices ›") }
    if (!open) return

    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    var job by remember { mutableStateOf<Job?>(null) }
    var running by remember { mutableStateOf<Pair<UseCase, CompareStep>?>(null) }
    var results by remember { mutableStateOf(mapOf<UseCase, VoiceMeasurement>()) }
    var errors by remember { mutableStateOf(mapOf<UseCase, String>()) }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    fun start(targets: List<OnDeviceVoice>, step: CompareStep, action: suspend (OnDeviceVoice) -> Unit) {
        job = scope.launch {
            try {
                for (voice in targets) {
                    running = voice.model to step
                    errors = errors - voice.model
                    try {
                        action(voice)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors = errors + (voice.model to (e.message ?: "That didn't work."))
                    }
                }
            } finally {
                running = null
            }
        }
    }
    val measureOne: suspend (OnDeviceVoice) -> Unit = { voice -> results = results + (voice.model to measure(voice)) }

    Text(
        "Each voice model on this phone reads the same sentence at normal speed: “$VOICE_SAMPLE” Measure times it " +
            "without sound. Set up another model above to add it here.",
        color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall,
    )
    if (voices.isEmpty()) {
        Text("No voice model is on this phone yet.", style = MaterialTheme.typography.bodySmall)
        return
    }
    voices.forEach { voice ->
        val model = OnDeviceVoices.of(voice.model)
        val step = running?.takeIf { it.first == voice.model }?.second
        val free = enabled && running == null
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${model.name}: ${model.labelOf(voice.voice)}", style = MaterialTheme.typography.bodyMedium)
            if (step != null) {
                ProgressButton(step.label, {}, running = true, onCancel = { job?.cancel() })
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProgressButton("Play ${model.name}", enabled = free, onClick = {
                        start(listOf(voice), CompareStep.Loading) { play(it) { running = it.model to CompareStep.Speaking } }
                    })
                    TextButton(onClick = { start(listOf(voice), CompareStep.Measuring, measureOne) }, enabled = free) { Text("Measure") }
                }
            }
            results[voice.model]?.let { Text(it.summary, color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall) }
            errors[voice.model]?.let { Text(it, color = Sw.Danger, style = MaterialTheme.typography.bodySmall) }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (voices.size > 1) {
            TextButton(onClick = { start(voices, CompareStep.Measuring, measureOne) }, enabled = enabled && running == null) { Text("Measure all") }
        }
        if (results.isNotEmpty()) {
            TextButton(onClick = {
                val report = VoiceMeasurement.report(OnDeviceVoices.all.mapNotNull { results[it.useCase] }, deviceName())
                scope.launch { clipboard.setClipEntry(ClipData.newPlainText("Voice comparison", report).toClipEntry()) }
            }) { Text("Copy results") }
        }
    }
}
