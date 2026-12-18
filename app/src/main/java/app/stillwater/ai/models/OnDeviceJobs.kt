package app.stillwater.ai.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * Rules every background job that runs an on-device model follows (part isolation, transcription): one at a
 * time in this process, never while the microphone records or voice and the on-device chat model are using a model
 * ([OnDeviceScheduler], `AppContainer.backgroundJobsMustWait`), and not at all with AI off.
 */
object OnDeviceJobs {
    /** Held while a job runs its model, so two large models never load at once. */
    val oneAtATime = Mutex()
}

enum class JobGate { RUN, WAIT, STOP }

/** STOP if AI is off, WAIT while a recording (or more urgent model work) is in progress, else RUN. */
fun gate(aiOn: Boolean, recording: Boolean): JobGate = when {
    !aiOn -> JobGate.STOP
    recording -> JobGate.WAIT
    else -> JobGate.RUN
}

/** The work folder goes only when the app itself cancelled the job; a system stop will be retried and resumes from it. */
fun shouldDeleteWorkFolder(cancelledByApp: Boolean): Boolean = cancelledByApp

/**
 * Runs [block] and cancels it as soon as [recording] reports a recording (or more urgent model work) in progress.
 * Returns null when it was cancelled for that reason (the caller retries later); other failures and outside cancellation propagate.
 */
suspend fun <T : Any> runUnlessRecording(recording: Flow<Boolean>, block: suspend () -> T): T? = coroutineScope {
    var recordingStarted = false
    val work = async { block() }
    val watcher = launch {
        recording.first { it }
        recordingStarted = true
        work.cancel()
    }
    try {
        work.await()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        if (recordingStarted) null else throw e
    } finally {
        watcher.cancel()
    }
}
