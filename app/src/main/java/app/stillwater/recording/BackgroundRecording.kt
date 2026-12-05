package app.stillwater.recording

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class NotificationContent(val title: String, val text: String)

/** What the ongoing recording notification says. Pure, so it is tested without a device. */
object RecordingNotification {
    fun elapsed(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    fun content(recording: Recording?, interrupted: Boolean, fallbackTitle: String = ""): NotificationContent {
        if (recording == null) return NotificationContent(fallbackTitle.ifBlank { "Recording" }, "Saving the recording…")
        val title = recording.title.ifBlank { fallbackTitle }.ifBlank { "Recording" }
        val text = if (interrupted) "Recording ${elapsed(recording.elapsedMs)} · another app is using the microphone, the take may be silent"
        else "Recording ${elapsed(recording.elapsedMs)}"
        return NotificationContent(title, text)
    }
}

/**
 * The state machine behind the microphone foreground service. The service stays up while the recorder is [ScoreRecorder.busy]
 * (recording, or still adding the take to the library) and calls [onDone] once it is not. Stopping from the notification and
 * stopping in the app take the same path through [ScoreRecorder.stop]. The take itself lives in the process-wide recorder,
 * so the reader only observes it, and a killed service leaves the crash-recovery marker for the next launch.
 */
class BackgroundRecordingSession(
    private val recorder: ScoreRecorder,
    private val scope: CoroutineScope,
    private val fallbackTitle: String,
    private val onContent: (NotificationContent) -> Unit,
    private val onDone: () -> Unit,
) {
    private val interrupted = MutableStateFlow(false)
    private var job: Job? = null

    /** Another app took the microphone or audio focus (a call, an alarm): the take goes on but may be silent. */
    fun setInterrupted(value: Boolean) { interrupted.value = value }

    fun begin() {
        if (job != null) return
        job = scope.launch {
            combine(recorder.state, recorder.busy, interrupted) { r, busy, i -> Triple(r, busy, i) }
                .map { (r, busy, i) -> if (busy) RecordingNotification.content(r, i, fallbackTitle) else null }
                .distinctUntilChanged()
                .collect { content ->
                    if (content == null) { onDone(); job?.cancel() } else onContent(content)
                }
        }
    }

    /** Ends the take, like the app's own Stop; the service goes once it is saved. */
    fun stop() {
        recorder.state.value?.let { recorder.stop(it.scoreId) }
    }
}
