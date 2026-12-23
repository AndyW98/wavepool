package app.stillwater.ui.transcription

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.models.ModelState
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.models.formatModelSize
import app.stillwater.ai.speech.TranscriptionStatus
import app.stillwater.ai.speech.transcriptionLabel
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.ModelSetupButton
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.player.ActionButton
import app.stillwater.ui.theme.Sw

/**
 * The player's "Transcribe…" action, next to "Isolate a part…", for a ready recording or video on this device.
 * Shown only while AI is on.
 */
@Composable
fun TranscribeEntry(recordingId: String) {
    val container = appContainer()
    val aiOn by container.aiSettings.enabled.collectAsStateWithLifecycle()
    if (!aiOn) return
    var open by remember { mutableStateOf(false) }
    val state by container.modelStore.state(UseCase.TRANSCRIBE_RECORDINGS).collectAsStateWithLifecycle()
    ActionButton(Icons.Rounded.Subtitles, "Transcribe…") { open = true }
    if (open) {
        TranscribeSheet(
            state = state,
            downloadBytes = container.modelStore.defaultSpec(UseCase.TRANSCRIBE_RECORDINGS).downloadBytes,
            onDismiss = { open = false },
            onSetUp = { container.modelStore.setUp(UseCase.TRANSCRIBE_RECORDINGS) },
            onStart = {
                container.transcription.enqueue(recordingId)
                open = false
            },
        )
    }
}

/**
 * Under the player: "Transcribing… 35%" (or "Waiting to transcribe…") with Cancel while [recordingId]'s job is
 * queued or runs, and why the last one failed (with Dismiss).
 */
@Composable
fun TranscribeProgress(recordingId: String) {
    val container = appContainer()
    val aiOn by container.aiSettings.enabled.collectAsStateWithLifecycle()
    if (!aiOn) return
    val status by remember(recordingId) { container.transcription.status(recordingId) }.collectAsStateWithLifecycle(null)
    var dismissed by remember(recordingId) { mutableStateOf(emptySet<String>()) }
    val s = status ?: return
    if (s is TranscriptionStatus.Failed && s.workId in dismissed) return
    if (s is TranscriptionStatus.Failed) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(transcriptionLabel(s), color = Sw.Danger, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { dismissed = dismissed + s.workId }) { Text("Dismiss") }
        }
    } else {
        ProgressButton(
            label = transcriptionLabel(s),
            onClick = {},
            modifier = Modifier.fillMaxWidth(),
            running = true,
            progress = (s as? TranscriptionStatus.Running)?.progress,
            onCancel = { container.transcription.cancel(recordingId) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranscribeSheet(
    state: ModelState,
    downloadBytes: Long,
    onDismiss: () -> Unit,
    onSetUp: () -> Unit,
    onStart: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Sw.Sidebar) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Transcribe recording", style = MaterialTheme.typography.titleLarge)
            Text(
                "Writes down what's said, with times, as a note next to the recording. It runs on this phone and " +
                    "takes a while; nothing is sent anywhere.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            )
            when (state) {
                is ModelState.Ready, ModelState.Missing, is ModelState.Downloading, is ModelState.Preparing -> Unit
                is ModelState.Failed -> Text(state.message, style = MaterialTheme.typography.bodySmall, color = Sw.Danger)
            }
            if (state is ModelState.Ready) {
                Button(onClick = onStart, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) { Text("Start") }
            } else {
                val size = formatModelSize(downloadBytes)
                ModelSetupButton(state, onSetUp, Modifier.fillMaxWidth(), label = "Set up (about $size download)")
            }
        }
    }
}
