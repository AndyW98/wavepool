package app.stillwater.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import app.stillwater.ai.speech.ElevenLabsUsage
import app.stillwater.ai.speech.KokoroVoice
import app.stillwater.ai.speech.elevenLabsSpeed
import app.stillwater.ai.speech.SPEECH_RATES
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.TtsVoice
import app.stillwater.ai.speech.clampSpeechRate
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
                    speak = { text, voice, onPlaying ->
                        c.localReadAloud.speak(text, voice, clampSpeechRate(speech.speechRate), onPlaying = onPlaying)
                    },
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
        if (speech.output == SpeechBackend.ANDROID) {
            val c = appContainer()
            AndroidVoicePicker(
                voice = speech.androidVoice,
                enabled = !working,
                loadVoices = { c.aiSpeech.voices(SpeechBackend.ANDROID, speech, null) },
                speak = { text, onPlaying -> c.aiSpeech.speak(text, speech, null, onPlaying = onPlaying) },
                onSelect = { vm.setSpeech(speech.copy(androidVoice = it)) },
            )
        }
        if (speech.output == SpeechBackend.ELEVENLABS) {
            ElevenLabsSettings(vm, working)
        }
        if (speech.output != SpeechBackend.OFF) {
            SwSelect(
                SPEECH_RATES, SPEECH_RATES.minBy { kotlin.math.abs(it - speech.speechRate) },
                { vm.setSpeech(speech.copy(speechRate = it)) }, optionLabel = ::speechRateLabel,
                label = "Speaking speed", enabled = !working,
            )
        }
        if (speech.input != SpeechBackend.OFF && speech.output != SpeechBackend.OFF) {
            ToggleRow(
                "Spoken progress in voice mode",
                "Short updates while the assistant runs actions, such as an approval it needs or a step that takes long",
                speech.progressUpdates,
            ) { vm.setSpeech(speech.copy(progressUpdates = it)) }
        }
        if (speech.input == SpeechBackend.ANDROID || speech.output == SpeechBackend.ANDROID) {
            Text("Android uses your device's selected speech services, which may send text or audio to their provider.", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * ElevenLabs cloud voices (#103): the owner's own API key (encrypted on this phone), a voice from their account,
 * the model, this period's character use and a Test button. Replies are only sent there while it's chosen here.
 */
@Composable
private fun ElevenLabsSettings(vm: AiSettingsViewModel, working: Boolean) {
    val c = appContainer()
    val speech by vm.speech.collectAsStateWithLifecycle()
    val saved by c.elevenLabsKey.saved.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var keyInput by remember { mutableStateOf("") }
    var keyError by remember { mutableStateOf<String?>(null) }
    Text(
        "Replies are sent to ElevenLabs to be spoken and use your ElevenLabs credits. Read aloud never switches " +
            "to ElevenLabs on its own, and chats in an on-device-only sandbox can't use it.",
        color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall,
    )
    if (!saved) {
        OutlinedTextField(
            keyInput, { keyInput = it; keyError = null }, Modifier.fillMaxWidth(), enabled = !working, singleLine = true,
            label = { Text("ElevenLabs API key") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        TextButton(
            onClick = {
                val typed = keyInput
                scope.launch {
                    keyError = try {
                        withContext(Dispatchers.IO) { c.elevenLabsKey.save(typed) }
                        keyInput = ""
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e.message ?: "Couldn't save the key."
                    }
                }
            },
            enabled = !working && keyInput.isNotBlank(),
        ) { Text("Save key") }
        Text("Create a key in your ElevenLabs account settings.", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
        keyError?.let { Text(it, color = Sw.Danger, style = MaterialTheme.typography.bodySmall) }
        return
    }
    Text("ElevenLabs API key saved on this phone.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { c.elevenLabsKey.clear() }, enabled = !working) { Text("Remove key") }

    var voices by remember { mutableStateOf<List<TtsVoice>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var usage by remember { mutableStateOf<ElevenLabsUsage?>(null) }
    LaunchedEffect(saved) {
        try {
            voices = c.aiSpeech.voices(SpeechBackend.ELEVENLABS, speech, null)
            loadError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Couldn't list your ElevenLabs voices."
        }
        usage = try {
            c.elevenLabs.usage()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // a key without permission to read the account still speaks
        }
    }
    var expanded by remember { mutableStateOf(false) }
    val current = speech.elevenLabsVoice?.let { id -> voices?.firstOrNull { it.id == id }?.label ?: id } ?: "Choose a voice"
    SwSelect(current, expanded, { expanded = it }, label = "Voice", enabled = !working && !voices.isNullOrEmpty()) {
        voices.orEmpty().forEach { option ->
            SwMenuItem(option.label, selected = option.id == speech.elevenLabsVoice, onClick = {
                expanded = false
                vm.setSpeech(speech.copy(elevenLabsVoice = option.id))
            })
        }
    }
    loadError?.let { Text(it, color = Sw.Warning, style = MaterialTheme.typography.bodySmall) }
    OutlinedTextField(
        speech.elevenLabsModel, { vm.setSpeech(speech.copy(elevenLabsModel = it)) }, Modifier.fillMaxWidth(),
        enabled = !working, singleLine = true, label = { Text("Model") },
    )
    usage?.let { Text(elevenLabsUsageLine(it), color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall) }
    if (elevenLabsSpeed(speech.speechRate) != clampSpeechRate(speech.speechRate)) {
        Text("ElevenLabs speaks between 0.7× and 1.2×, so it uses the nearest of those.", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
    }
    if (speech.elevenLabsVoice != null) {
        VoiceTestButton { onPlaying -> c.aiSpeech.speak("Hello. This is how I sound.", speech, null, onPlaying = onPlaying) }
    }
}

/** "1,234 of 10,000 characters used this billing period." */
internal fun elevenLabsUsageLine(usage: ElevenLabsUsage): String {
    val format = java.text.NumberFormat.getIntegerInstance(java.util.Locale.getDefault())
    return "${format.format(usage.used)} of ${format.format(usage.limit)} ElevenLabs characters used this billing period."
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
    SwSelect(parseKokoroVoice(voice).label, expanded, { expanded = it }, label = "Voice", enabled = enabled) {
        VoiceMenuItems(voiceChoices(modelVoices)) { expanded = false; onSelect(it) }
    }
    if (ready) {
        VoiceTestButton { onPlaying -> speak(voiceTestSample(voice), voice, onPlaying) }
    } else {
        ModelSetupButton(state, onSetUp, label = "Set up Read aloud", onCancel = onCancelSetup)
    }
}

/** "1×", "1.25×". */
internal fun speechRateLabel(rate: Float): String = "${"%.2f".format(java.util.Locale.ROOT, rate).trimEnd('0').trimEnd('.')}×"

/**
 * The Android voice drop-down (the engine's installed voices, the phone's language first) and a Test button.
 * "System default" leaves the choice to Android's text-to-speech settings.
 */
@Composable
private fun AndroidVoicePicker(
    voice: String?,
    enabled: Boolean,
    loadVoices: suspend () -> List<TtsVoice>,
    speak: suspend (text: String, onPlaying: () -> Unit) -> Unit,
    onSelect: (String?) -> Unit,
) {
    var voices by remember { mutableStateOf<List<TtsVoice>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            voices = loadVoices()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Couldn't list Android's voices."
        }
    }
    var expanded by remember { mutableStateOf(false) }
    val current = voice?.let { name -> voices?.firstOrNull { it.id == name }?.label ?: name } ?: "System default"
    SwSelect(current, expanded, { expanded = it }, label = "Voice", enabled = enabled && voices != null) {
        SwMenuItem("System default", selected = voice == null, onClick = { expanded = false; onSelect(null) })
        voices.orEmpty().forEach { option ->
            SwMenuItem(option.label, selected = option.id == voice, onClick = { expanded = false; onSelect(option.id) })
        }
    }
    loadError?.let { Text(it, color = Sw.Warning, style = MaterialTheme.typography.bodySmall) }
    VoiceTestButton { onPlaying -> speak("Hello. This is how I sound.", onPlaying) }
}

/** Speaks a short sample; the button shows Loading until audio starts, then Speaking, and can be cancelled. */
@Composable
private fun VoiceTestButton(speak: suspend (onPlaying: () -> Unit) -> Unit) {
    var test by remember { mutableStateOf(VoiceTest.Idle) }
    var testError by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { job?.cancel() } }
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
                    speak { test = VoiceTest.Speaking }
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
