package app.stillwater.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.ModelState
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.models.sizeLine
import app.stillwater.ai.speech.KokoroVoice
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.parseKokoroVoice
import app.stillwater.ai.speech.voiceChoices
import app.stillwater.ai.speech.voiceTestSample
import app.stillwater.ui.components.ModelSetupButton
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.appContainer
import app.stillwater.ui.theme.Sw

@Composable
internal fun AiSpeechSettings(vm: AiSettingsViewModel, connections: List<AiConnectionEntity>, working: Boolean) {
    val speech by vm.speech.collectAsStateWithLifecycle()
    val serverInput = speech.input == SpeechBackend.SERVER
    val serverOutput = speech.output == SpeechBackend.SERVER
    SettingsCard {
        Text("Speech", style = MaterialTheme.typography.titleSmall)
        SpeechChoice("Speech to text", speech.input, SpeechBackend.entries.filter { it.listens }, !working) {
            vm.setSpeech(speech.copy(input = it))
        }
        SpeechChoice("Text to speech", speech.output, SpeechBackend.entries.filter { it.speaks }, !working) {
            vm.setSpeech(speech.copy(output = it))
        }
        if (speech.input == SpeechBackend.ON_DEVICE) OnDeviceSpeechNote(UseCase.SPEAK_TO_ASSISTANT)
        if (speech.output == SpeechBackend.ON_DEVICE) {
            val c = appContainer()
            OnDeviceSpeechNote(UseCase.READ_ALOUD) { state ->
                OnDeviceVoicePicker(
                    voice = speech.onDeviceVoice,
                    enabled = !working,
                    state = state,
                    loadVoices = { c.localReadAloud.voices() },
                    speak = { text, voice, onPlaying -> c.localReadAloud.speak(text, voice, onPlaying = onPlaying) },
                    onSetUp = { c.modelStore.setUp(UseCase.READ_ALOUD) },
                    onCancelSetup = { c.modelStore.cancelSetup(UseCase.READ_ALOUD) },
                    onSelect = { vm.setSpeech(speech.copy(onDeviceVoice = it)) },
                )
            }
        }
        if (serverInput) {
            SpeechConnection("Transcription connection", speech.inputConnectionId, connections, !working) {
                vm.setSpeech(speech.copy(inputConnectionId = it))
            }
            OutlinedTextField(
                speech.transcriptionModel, { vm.setSpeech(speech.copy(transcriptionModel = it)) }, Modifier.fillMaxWidth(),
                enabled = !working, singleLine = true, label = { Text("Transcription model") },
            )
        }
        if (serverOutput) {
            SpeechConnection("Speech connection", speech.outputConnectionId, connections, !working) {
                vm.setSpeech(speech.copy(outputConnectionId = it))
            }
            OutlinedTextField(
                speech.speechModel, { vm.setSpeech(speech.copy(speechModel = it)) }, Modifier.fillMaxWidth(),
                enabled = !working, singleLine = true, label = { Text("Speech model") },
            )
            OutlinedTextField(
                speech.voice, { vm.setSpeech(speech.copy(voice = it)) }, Modifier.fillMaxWidth(),
                enabled = !working, singleLine = true, label = { Text("Voice") },
            )
        }
        if (speech.input == SpeechBackend.ANDROID || speech.output == SpeechBackend.ANDROID) {
            Text("Android uses your device's selected speech services.", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SpeechChoice(
    label: String, selected: SpeechBackend, options: List<SpeechBackend>, enabled: Boolean, onChange: (SpeechBackend) -> Unit,
) {
    SwSelect(options, selected, onChange, optionLabel = { it.label }, label = label, enabled = enabled)
}

/**
 * Shows the local model's state. With [action] (the voice picker), the action owns the set-up button and
 * progress; otherwise a plain Set up button is shown.
 */
@Composable
private fun OnDeviceSpeechNote(useCase: UseCase, action: (@Composable (ModelState) -> Unit)? = null) {
    val store = appContainer().modelStore
    val state by store.state(useCase).collectAsStateWithLifecycle()
    val setUpLabel = if (useCase == UseCase.READ_ALOUD) "Set up Read aloud" else "Set up speech model"
    when (val s = state) {
        is ModelState.Ready -> {
            val message = if (useCase == UseCase.READ_ALOUD) "Reads English aloud on this phone."
                else "Transcribed on this phone."
            Text(message, color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
            action?.invoke(s)
        }
        is ModelState.Downloading, is ModelState.Preparing -> {
            if (action != null) action(s) else ModelSetupButton(s, { store.setUp(useCase) }, label = setUpLabel, onCancel = { store.cancelSetup(useCase) })
        }
        is ModelState.Failed, ModelState.Missing -> {
            Text(
                "Needs the ${useCase.title} model (${sizeLine(ModelRegistry.defaultFor(useCase))}).",
                color = Sw.Warning, style = MaterialTheme.typography.bodySmall,
            )
            if (action != null) action(s) else ModelSetupButton(s, { store.setUp(useCase) }, label = setUpLabel)
        }
    }
}

/** One row per voice, by its readable name. */
@Composable
internal fun VoiceMenuItems(choices: List<KokoroVoice>, onPick: (String) -> Unit) {
    choices.forEach { option -> SwMenuItem(option.label, onClick = { onPick(option.id) }) }
}

private enum class VoiceTest { Idle, Loading, Speaking }

/**
 * The on-device voice drop-down (readable names) and a Test button that speaks a short sample. Until the
 * model is set up it lists Kokoro's known voices and the button offers Set up instead.
 */
@Composable
internal fun OnDeviceVoicePicker(
    voice: String,
    enabled: Boolean,
    state: ModelState,
    loadVoices: suspend () -> List<String>,
    speak: suspend (text: String, voice: String, onPlaying: () -> Unit) -> Unit,
    onSetUp: () -> Unit,
    onCancelSetup: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val ready = state is ModelState.Ready
    var modelVoices by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(ready) {
        modelVoices = if (ready) {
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
    var test by remember { mutableStateOf(VoiceTest.Idle) }
    var testError by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    SwSelect(parseKokoroVoice(voice).label, expanded, { expanded = it }, label = "Voice", enabled = enabled) {
        VoiceMenuItems(voiceChoices(modelVoices)) { expanded = false; onSelect(it) }
    }
    if (ready) {
        ProgressButton(
            label = "Test",
            running = test != VoiceTest.Idle,
            runningLabel = if (test == VoiceTest.Loading) "Loading…" else "Speaking…",
            onCancel = { job?.cancel() },
            onClick = {
                testError = null
                test = VoiceTest.Loading
                job = scope.launch {
                    try {
                        speak(voiceTestSample(voice), voice) { test = VoiceTest.Speaking }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        testError = e.message ?: "Couldn't play the sample."
                    } finally {
                        test = VoiceTest.Idle
                    }
                }
            },
        )
        testError?.let { Text(it, color = Sw.Danger, style = MaterialTheme.typography.bodySmall) }
    } else {
        ModelSetupButton(state, onSetUp, label = "Set up Read aloud", onCancel = onCancelSetup)
    }
}

@Composable
private fun SpeechConnection(
    label: String, selectedId: String?, connections: List<AiConnectionEntity>, enabled: Boolean, onChange: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val name = if (selectedId == null) "Chat connection"
        else connections.firstOrNull { it.id == selectedId }?.name ?: "Connection unavailable"
    SwSelect(name, expanded, { expanded = it }, label = label, enabled = enabled) {
        SwMenuItem("Use chat connection", selected = selectedId == null, onClick = { onChange(null); expanded = false })
        connections.filter { it.providerType == AiProviderType.OPENAI_COMPATIBLE }.forEach { option ->
            SwMenuItem(option.name, selected = option.id == selectedId, onClick = { onChange(option.id); expanded = false })
        }
    }
}
