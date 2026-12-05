package app.stillwater.ui.reader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.AppContainer
import app.stillwater.core.model.IngestStatus
import app.stillwater.data.local.LocalFile
import app.stillwater.recording.AndroidInputDevices
import app.stillwater.recording.InputSelection
import app.stillwater.recording.Preflight
import app.stillwater.recording.RecordingProfiles
import app.stillwater.recording.RecordingQuality
import app.stillwater.recording.RecordingService
import app.stillwater.recording.ScoreRecorder
import app.stillwater.ui.theme.Sw
import app.stillwater.versions.ScoreRecordingEntry
import kotlinx.coroutines.flow.Flow
import java.util.Locale

/** The Stop button while this score is recording. Starting is from Reader options → Record this score. */
@Composable
internal fun StopRecordingAction(recorder: ScoreRecorder, fileId: String) {
    val recording by recorder.state.collectAsStateWithLifecycle()
    // A take under the foreground service (Settings › Recording) outlives the screen and the reader; any other take ends with them.
    fun endsWithReader() = recorder.state.value?.background != true
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (endsWithReader()) recorder.stop(fileId) }
    DisposableEffect(recorder, fileId) { onDispose { if (endsWithReader()) recorder.stop(fileId) } }
    if (recording?.scoreId == fileId) {
        IconButton(onClick = { recorder.stop(fileId) }) {
            Icon(Icons.Rounded.Stop, contentDescription = "Stop recording", tint = Sw.Danger)
        }
    }
}

/** Sound check and Start, opened from the Reader options menu. */
@Composable
internal fun RecordOptionsDialog(container: AppContainer, fileId: String, score: LocalFile?, onDismiss: () -> Unit) {
    val recorder = container.scoreRecorder
    val soundCheck = container.soundCheck
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val recording by recorder.state.collectAsStateWithLifecycle()
    val meter by soundCheck.meter.collectAsStateWithLifecycle()
    val soundCheckMessage by soundCheck.message.collectAsStateWithLifecycle()
    val currentScore by rememberUpdatedState(score)
    val choice by container.recordingPrefs.value.collectAsStateWithLifecycle()
    val devices by container.inputDevices.changes.collectAsStateWithLifecycle(emptyList())
    val selected = InputSelection.resolve(choice.inputKey, devices)
    val warnings = remember(choice.quality, selected?.id) {
        Preflight.check(container.deviceStatus.read(), RecordingProfiles.candidates(choice.quality, selected).first())
    }
    val keepRunning by container.recordingPrefs.keepRunning.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<PendingAction?>(null) }
    fun beginRecording(item: LocalFile) {
        val background = keepRunning && RecordingService.start(context, item.title)
        recorder.start(item, microphoneAllowed = true, background = background)
    }
    var notifyFor by remember { mutableStateOf<LocalFile?>(null) }
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Denied: the take still starts, but without the notification it can't continue with the screen off.
        val item = notifyFor
        notifyFor = null
        if (item != null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { beginRecording(item); onDismiss() }
    }
    fun startTake(item: LocalFile) {
        val needsNotify = keepRunning && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsNotify) { notifyFor = item; notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        else { beginRecording(item); onDismiss() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        pending = null
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || action == null) return@rememberLauncherForActivityResult
        when (action) {
            PendingAction.SOUND_CHECK -> soundCheck.start(selected?.id, microphoneAllowed = granted)
            PendingAction.RECORD -> {
                if (!granted) currentScore?.let { recorder.start(it, microphoneAllowed = false) }
                else currentScore?.let(::startTake)
            }
        }
    }
    fun allowed() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun request(action: PendingAction, run: () -> Unit) {
        if (allowed()) run() else { pending = action; permission.launch(Manifest.permission.RECORD_AUDIO) }
    }
    // The microphone is released when the dialog goes or the reader stops.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { soundCheck.stop() }
    DisposableEffect(soundCheck) { onDispose { soundCheck.stop() } }

    val busy = recording != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Record this score") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Quality", color = Sw.TextDim)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RecordingQuality.entries.forEach { q ->
                        FilterChip(
                            selected = choice.quality == q, enabled = !busy,
                            onClick = { container.recordingPrefs.update { it.copy(quality = q) } },
                            label = { Text(q.label) },
                        )
                    }
                }
                Text(choice.quality.summary, color = Sw.TextDim, style = MaterialTheme.typography.bodySmall)
                warnings.forEach { Text(it, color = Sw.Warning) }
                if (AndroidInputDevices.canChoose) {
                    Text("Input", color = Sw.TextDim)
                    InputRow("Automatic", choice.inputKey == null, !busy) { container.recordingPrefs.update { it.copy(inputKey = null) } }
                    devices.forEach { d ->
                        InputRow(d.label, choice.inputKey == d.key, !busy) { container.recordingPrefs.update { it.copy(inputKey = d.key) } }
                    }
                    if (InputSelection.missing(choice.inputKey, devices)) {
                        Text("The microphone you chose isn't connected. The phone's microphone will be used.", color = Sw.Warning)
                    }
                }
                Text(
                    if (keepRunning) "Recording continues with the screen off or the app in the background. A notification shows while it runs, with Stop."
                    else "Recording stops when you leave the app or the screen turns off. Turn on Keep recording with the screen off in Settings › Library & playback to change that.",
                    color = Sw.TextDim, style = MaterialTheme.typography.bodySmall,
                )
                Text("Check the level before you play: Sound check listens without saving anything.", color = Sw.TextDim)
                meter?.let { LevelMeterWithNotice(it, soundCheck = true, onAcknowledge = soundCheck::acknowledgeClip) }
                soundCheckMessage?.let { Text(it, color = Sw.Danger) }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { if (meter != null) soundCheck.stop() else request(PendingAction.SOUND_CHECK) { soundCheck.start(selected?.id, true) } },
                ) { Text(if (meter != null) "Stop sound check" else "Sound check") }
            }
        },
        confirmButton = {
            TextButton(enabled = score?.status == IngestStatus.READY && !busy, onClick = {
                val item = score ?: return@TextButton
                soundCheck.stop()
                request(PendingAction.RECORD) { startTake(item) }
            }) { Text("Start recording") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        containerColor = Sw.Sidebar,
    )
}

@Composable
private fun InputRow(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f))
        if (selected) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Sw.Accent)
    }
}

private enum class PendingAction { SOUND_CHECK, RECORD }

@Composable
internal fun ScoreRecordingIndicator(recorder: ScoreRecorder, fileId: String) {
    val recording by recorder.state.collectAsStateWithLifecycle()
    val meter by recorder.meter.collectAsStateWithLifecycle()
    val elapsedMs = recording?.takeIf { it.scoreId == fileId }?.elapsedMs ?: return
    val seconds = elapsedMs / 1000
    val elapsed = remember(seconds) { String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text("\u25CF Recording $elapsed", color = Sw.Danger)
        meter?.let { LevelMeterWithNotice(it, soundCheck = false, onAcknowledge = recorder::acknowledgeClip, modifier = Modifier.padding(top = 6.dp)) }
    }
}

@Composable
internal fun ScoreRecordingsDialog(
    flow: Flow<List<ScoreRecordingEntry>>,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val recordings by flow.collectAsStateWithLifecycle(emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Recordings of this score") },
        text = {
            if (recordings.isEmpty()) Text("No recordings yet.")
            else LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(recordings, key = { it.id }) { recording ->
                    TextButton(
                        onClick = { onDismiss(); onOpen(recording.id) },
                        modifier = if (recording.partOf != null) Modifier.padding(start = 24.dp) else Modifier,
                    ) { Text(recording.title) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        containerColor = Sw.Sidebar,
    )
}
