package app.stillwater.ui.ai

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.AiKeyException
import app.stillwater.ai.agent.ChatSession
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.provider.AiProviderException
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.UtteranceEars
import app.stillwater.ai.speech.VoiceCallService
import app.stillwater.ai.speech.VoiceConversation
import app.stillwater.ai.speech.VoiceEars
import app.stillwater.ai.speech.asr.AsrBackendId
import app.stillwater.ai.speech.asr.AsrException
import app.stillwater.ai.speech.chooseVoiceEars
import app.stillwater.ai.speech.microphoneAudio
import app.stillwater.ai.speech.VoicePhase
import app.stillwater.ai.speech.hasMicrophonePermission
import app.stillwater.ai.speech.listenTimeoutMs
import app.stillwater.ai.speech.liveReplyText
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private enum class SpeechAction { DICTATE, VOICE, READ }

@Composable
internal fun ChatSpeechControls(
    session: ChatSession,
    busy: Boolean,
    connection: AiConnectionEntity?,
    connections: List<AiConnectionEntity>,
    reply: String?,
    lastPromptId: String?,
    onDictated: (String) -> Unit,
    sendVoiceTurn: (String) -> Job,
    stopTurn: () -> Unit,
    onActiveChanged: (Boolean) -> Unit,
    composer: @Composable (voiceActions: @Composable RowScope.() -> Unit) -> Unit,
) {
    val c = appContainer()
    val speech by c.aiSettings.speech.collectAsStateWithLifecycle()
    if (speech.input == SpeechBackend.OFF && speech.output == SpeechBackend.OFF) {
        composer {}
        return
    }
    val inputConnection = speech.inputConnectionId?.let { id -> connections.firstOrNull { it.id == id } }
        ?: connection.takeIf { speech.inputConnectionId == null }
    val outputConnection = speech.outputConnectionId?.let { id -> connections.firstOrNull { it.id == id } }
        ?: connection.takeIf { speech.outputConnectionId == null }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var currentJob by remember { mutableStateOf<Job?>(null) }
    var currentAction by remember { mutableStateOf<SpeechAction?>(null) }
    var voice by remember { mutableStateOf<VoiceConversation?>(null) }
    var pending by remember { mutableStateOf<SpeechAction?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val send by rememberUpdatedState(sendVoiceTurn)
    val stop by rememberUpdatedState(stopTurn)
    val dictated by rememberUpdatedState(onDictated)
    // #93: a voice call runs in the app's scope, not this screen's, so it carries on while another screen is open.
    val call by c.voiceCalls.active.collectAsStateWithLifecycle()

    fun conversation(ears: VoiceEars): VoiceConversation {
        val requestedStatus = MutableStateFlow("")
        return VoiceConversation(
            ears = ears,
            ask = { words ->
                requestedStatus.value = ""
                val previous = session.messages.first().lastOrNull()?.id
                val previousTask = session.task.value?.startedAt
                val turn = send(words)
                val progress = combine(session.task, requestedStatus) { task, status ->
                    if (status.isNotBlank()) status
                    else if (task != null && task.startedAt != previousTask && task.phase == TaskPhase.RUNNING) {
                        "I’m working on an action."
                    } else ""
                }
                liveReplyText(session.messages, previous, progress) {
                    turn.join()
                    session.error.first()?.let { throw AiProviderException(it) }
                }
            },
            speak = { text, onPlaying -> c.aiSpeech.speakStream(text, speech, outputConnection, session.onDeviceOnly(), onPlaying) },
            stopReply = { stop() },
            steerReply = session::steer,
            requestTaskStatus = {
                session.task.value?.takeIf { it.active }?.let { requestedStatus.value = "${taskHeadline(it)}." }
            },
            aiEnabled = c.aiSettings.enabled,
            approvalPending = session.pendingApproval.map { it != null },
        )
    }

    /** Live (streaming) ears when speech to text is on this device and its model is set up, else one utterance at a time. */
    @android.annotation.SuppressLint("MissingPermission") // Voice mode starts only after microphone access is granted.
    suspend fun ears(): VoiceEars = chooseVoiceEars(
        speech,
        live = c.asrBackends.firstOrNull { it.id == AsrBackendId.SHERPA_STREAMING },
        microphone = { microphoneAudio(c.aiSpeech.levels::input) },
    ) {
        UtteranceEars(
            listen = { onTranscribing ->
                withTimeoutOrNull(listenTimeoutMs(speech)) { c.aiSpeech.listen(speech, inputConnection, session.onDeviceOnly(), onTranscribing) }.orEmpty()
            },
            finish = c.aiSpeech::finishListening,
        )
    }

    fun start(action: SpeechAction) {
        if (currentJob?.isCompleted == false) return
        error = null
        status = when (action) {
            SpeechAction.DICTATE, SpeechAction.VOICE -> "Listening…"
            SpeechAction.READ -> "Preparing speech…"
        }
        currentAction = action
        val streaming = busy
        currentJob = (if (action == SpeechAction.VOICE) c.voiceCalls.scope else scope).launch {
            val callJob = coroutineContext[Job]
            var talking: VoiceConversation? = null
            try {
                c.aiClient.request {
                    when (action) {
                        SpeechAction.READ -> if (streaming) {
                            // Follow the reply that is streaming in now, reading each sentence as it arrives.
                            val prompt = session.messages.first().lastOrNull { it.role == AiRole.USER }?.id
                            val live = liveReplyText(session.messages, prompt) { session.busy.first { !it } }
                            c.aiSpeech.speakStream(live, speech, outputConnection, onDeviceOnly = session.onDeviceOnly()) { status = "Speaking…" }
                        } else if (reply != null) {
                            c.aiSpeech.speak(reply, speech, outputConnection, onDeviceOnly = session.onDeviceOnly()) { status = "Speaking…" }
                        }
                        SpeechAction.DICTATE -> {
                            val words = withTimeoutOrNull(listenTimeoutMs(speech)) {
                                c.aiSpeech.listen(speech, inputConnection, session.onDeviceOnly()) { status = "Transcribing…" }
                            }.orEmpty().trim()
                            if (words.isEmpty()) error = "No speech detected." else dictated(words)
                        }
                        SpeechAction.VOICE -> conversation(ears()).also {
                            talking = it
                            voice = it
                            c.voiceCalls.begin(session.chatId, it, callJob)
                        }.run()
                    }
                }
            } catch (e: CancellationException) {
                if (action == SpeechAction.VOICE && e !is app.stillwater.ai.speech.VoiceBackgrounded) stop()
                throw e
            } catch (e: AiProviderException) {
                if (action == SpeechAction.VOICE) stop()
                error = e.message
            } catch (e: AiKeyException) {
                error = e.message
            } catch (e: AsrException) {
                if (action == SpeechAction.VOICE) stop()
                error = e.message
            } catch (_: Exception) {
                error = "Speech couldn't finish. Check your audio settings."
            } finally {
                talking?.let(c.voiceCalls::finished)
                status = null
                currentAction = null
                voice = null
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        pending = null
        if (granted && action != null) start(action)
        else error = "Allow microphone access to use speech input."
    }
    fun request(action: SpeechAction) {
        if (context.hasMicrophonePermission()) start(action)
        else {
            pending = action
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val active = currentJob
    val activeChanged by rememberUpdatedState(onActiveChanged)
    // This chat's call, also one started before this screen was (re)opened (#93).
    val talk = voice ?: call?.takeIf { it.chatId == session.chatId }?.conversation
    // Reading aloud leaves the composer free: sending a new message stops the read.
    val blocksComposer = (status != null && currentAction != SpeechAction.READ) || talk != null
    LaunchedEffect(blocksComposer) { activeChanged(blocksComposer) }
    LaunchedEffect(lastPromptId) {
        if (currentAction == SpeechAction.READ && currentJob?.isActive == true) currentJob?.cancel()
    }
    DisposableEffect(Unit) { onDispose { activeChanged(false) } }
    DisposableEffect(lifecycle, active, currentAction) {
        val action = currentAction
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && action != SpeechAction.VOICE) active?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val inputLevel by c.aiSpeech.levels.input.collectAsStateWithLifecycle()
    val outputLevel by c.aiSpeech.levels.output.collectAsStateWithLifecycle()
    if (talk != null) {
        val phase by talk.phase.collectAsStateWithLifecycle()
        val heard by talk.heard.collectAsStateWithLifecycle()
        val queued by talk.queued.collectAsStateWithLifecycle()
        val speechStopped by talk.speechStopped.collectAsStateWithLifecycle()
        val task by session.task.collectAsStateWithLifecycle()
        VoiceModeBar(
            phase = phase,
            taskStartedAt = task?.startedAt,
            heard = heard,
            queued = queued,
            speechStopped = speechStopped,
            inputLevel = inputLevel,
            outputLevel = outputLevel,
            onFinishTalking = talk::finishTalking,
            onStopSpeaking = talk::stopSpeaking,
            onStopTask = talk::stopTask,
            onEnd = { currentJob?.cancel(); c.voiceCalls.end() },
        )
        val activeCall = call?.takeIf { it.conversation === talk }
        if (activeCall != null) {
            val runningInBackground by activeCall.foregroundService.collectAsStateWithLifecycle()
            if (runningInBackground) {
                Text("Voice can continue in the background.", color = Sw.TextDim)
            } else {
                TextButton(onClick = {
                    if (!VoiceCallService.start(context, activeCall)) {
                        error = "Background voice needs notifications and an active Wave Pool window."
                    }
                }) { Text("Keep voice on in background") }
            }
        }
    } else if (status != null) {
        SpeechStatusRow(
            status = status.orEmpty(),
            listening = currentAction == SpeechAction.DICTATE && status == "Listening…",
            level = if (status == "Speaking…") outputLevel else inputLevel,
            onFinishTalking = c.aiSpeech::finishListening,
            onStop = { currentJob?.cancel() },
        )
    }
    error?.let { Text(it, color = Sw.Danger) }

    val dictating = currentAction == SpeechAction.DICTATE && status != null
    val reading = currentAction == SpeechAction.READ && status != null
    composer {
        if (speech.input != SpeechBackend.OFF) {
            SpeechButton(
                if (dictating) Icons.Rounded.Mic else Icons.Outlined.Mic,
                if (dictating) "Stop dictation" else "Dictate",
                enabled = dictating || (!busy && status == null && talk == null),
                active = dictating,
            ) {
                if (dictating) currentJob?.cancel() else request(SpeechAction.DICTATE)
            }
        }
        if (speech.output != SpeechBackend.OFF) {
            SpeechButton(
                if (reading) Icons.Rounded.Stop else Icons.AutoMirrored.Outlined.VolumeUp,
                if (reading) "Stop reading aloud" else "Read aloud",
                enabled = reading || (!reply.isNullOrBlank() && status == null && talk == null),
                active = reading,
            ) {
                if (reading) currentJob?.cancel() else start(SpeechAction.READ)
            }
        }
        if (speech.input != SpeechBackend.OFF && speech.output != SpeechBackend.OFF) {
            SpeechButton(
                if (talk != null) Icons.Rounded.GraphicEq else Icons.Outlined.GraphicEq,
                if (talk != null) "End voice mode" else "Voice mode",
                enabled = talk != null || (!busy && connection != null && call == null && status == null),
                active = talk != null,
            ) {
                if (talk != null) {
                    currentJob?.cancel()
                    c.voiceCalls.end()
                } else request(SpeechAction.VOICE)
            }
        }
    }
}

/** Dictation or a read in progress: what is happening and how to finish or stop it. */
@Composable
private fun SpeechStatusRow(
    status: String,
    listening: Boolean,
    level: Float,
    onFinishTalking: () -> Unit,
    onStop: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (status == "Speaking…" || listening) {
            VoiceWaveform(if (listening) WaveMode.LISTENING else WaveMode.SPEAKING, level)
            Text(status, color = Sw.TextDim)
            if (listening) TextButton(onClick = onFinishTalking) { Text("Done") }
            TextButton(onClick = onStop) { Text("Stop speech") }
        } else {
            // Preparing speech or transcribing: the button shows the work; tapping it stops.
            ProgressButton("Stop speech", onClick = onStop, running = true, runningLabel = status, onCancel = onStop)
        }
    }
}

/**
 * Voice mode: who is talking, and the push-to-talk, stop and end controls. **Stop speaking** silences the reply and
 * leaves the task running; **Stop task** cancels the work (#68).
 */
@Composable
internal fun VoiceModeBar(
    phase: VoicePhase,
    inputLevel: Float,
    outputLevel: Float,
    onFinishTalking: () -> Unit,
    onStopSpeaking: () -> Unit,
    onStopTask: () -> Unit,
    onEnd: () -> Unit,
    /** What you are saying now (live transcript); empty between utterances. */
    heard: String = "",
    /** What you said while the reply was under way, to be sent when it is done. */
    queued: List<String> = emptyList(),
    /** Speech was stopped for the reply under way; the assistant is still working. */
    speechStopped: Boolean = false,
    taskStartedAt: Long? = null,
) {
    val canStop = phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING || phase == VoicePhase.WAITING_FOR_APPROVAL
    var confirmingStop by remember(taskStartedAt, canStop) { mutableStateOf(false) }
    if (confirmingStop) {
        AlertDialog(
            onDismissRequest = { confirmingStop = false },
            title = { Text("Stop this task?") },
            text = { Text("Actions that have already run will stay in place.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingStop = false
                    onStopTask()
                }) { Text("Stop") }
            },
            dismissButton = { TextButton(onClick = { confirmingStop = false }) { Text("Keep running") } },
        )
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (phase) {
                VoicePhase.LISTENING -> VoiceWaveform(WaveMode.LISTENING, inputLevel)
                VoicePhase.SPEAKING -> VoiceWaveform(WaveMode.SPEAKING, outputLevel)
                VoicePhase.TRANSCRIBING, VoicePhase.THINKING -> VoiceWaveform(WaveMode.WAITING, 0f)
                VoicePhase.WAITING_FOR_APPROVAL, VoicePhase.IDLE -> Unit
            }
            when (phase) {
                VoicePhase.TRANSCRIBING, VoicePhase.THINKING ->
                    ProgressButton(phase.label, onClick = {}, running = true, runningLabel = phase.label)
                VoicePhase.IDLE -> Text("Voice mode", color = Sw.TextDim)
                else -> Text(phase.label, color = Sw.Text)
            }
        }
        if (speechStopped && (phase == VoicePhase.THINKING || phase == VoicePhase.WAITING_FOR_APPROVAL)) {
            Text("Speech stopped. The task keeps running; the reply stays in the chat.", color = Sw.TextDim)
        }
        if (heard.isNotBlank()) Text("“$heard”", color = Sw.TextDim, maxLines = 3)
        if (queued.isNotEmpty()) {
            Text("Sends when the reply is done: “${queued.joinToString(" ")}”", color = Sw.TextDim, maxLines = 3)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (phase == VoicePhase.LISTENING || heard.isNotBlank()) {
                FilledTonalButton(onClick = onFinishTalking) { Text("Done talking") }
            }
            if (phase == VoicePhase.SPEAKING) {
                FilledTonalButton(onClick = onStopSpeaking) { Text("Stop speaking") }
            }
            if (canStop) {
                TextButton(onClick = { confirmingStop = true }) { Text("Stop task") }
            }
            TextButton(onClick = onEnd) { Text("End voice mode") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeechButton(icon: ImageVector, label: String, enabled: Boolean, active: Boolean, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick, enabled = enabled,
            modifier = Modifier.semantics { if (active) stateDescription = "Active" },
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp), tint = when {
                active -> Sw.Accent
                enabled -> Sw.Text
                else -> Sw.TextMuted
            })
        }
    }
}
