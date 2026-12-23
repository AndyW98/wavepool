package app.stillwater.recording

import android.os.SystemClock
import androidx.annotation.MainThread
import app.stillwater.data.local.LocalFile
import app.stillwater.data.local.LocalLibrary
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZoneId

/** [background] is true when the take runs under the microphone foreground service and so outlives the screen. */
data class Recording(val fileId: String, val elapsedMs: Long = 0, val title: String = "", val background: Boolean = false)
data class RecordingMessage(val fileId: String, val text: String)

/** One microphone session per install. The reader owns its lifetime, and ingest can finish after it closes. */
class TakeRecorder(
    private val recorder: Recorder,
    private val library: LocalLibrary,
    private val storage: LibraryStorage,
    private val scope: CoroutineScope,
    private val store: TakeStore,
    private val finalizer: AudioFinalizer,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
    private val soundCheck: SoundCheck? = null,
    private val choice: () -> RecordingChoice = { RecordingChoice() },
    private val devices: InputDevices? = null,
    private val unprocessedSupported: () -> Boolean = { false },
    private val meterIntervalMs: Long = 100,
) {
    private data class Session(val file: LocalFile, val take: PendingTake)

    private val recording = MutableStateFlow<Recording?>(null)
    val state = recording.asStateFlow()
    private val messages = MutableStateFlow<RecordingMessage?>(null)
    val message = messages.asStateFlow()
    private val meterState = MutableStateFlow<MeterState?>(null)
    private val finishing = MutableStateFlow(0)

    /** True while a take is recording or still being added to the library: the foreground service stays up until it is false. */
    val busy: Flow<Boolean> = combine(recording, finishing) { _, _ ->
        // combine can deliver the end of the recording before the start of saving. The current values, read in the
        // order opposite to [stop]'s writes, can't show that gap.
        recording.value != null || finishing.value > 0
    }.distinctUntilChanged()

    /** Live input level of the running take (peak only: the recorder reports no average). Null when not recording. */
    val meter = meterState.asStateFlow()
    private var active: Session? = null
    private var timer: Job? = null
    private var metering: Job? = null
    private var deviceWatch: Job? = null

    /** The player has seen the clipping warning. */
    fun acknowledgeClip() {
        meterState.update { it?.acknowledgeClip() }
    }

    @MainThread
    fun start(file: LocalFile, microphoneAllowed: Boolean, background: Boolean = false) {
        if (active != null) return
        messages.value = null
        if (!microphoneAllowed) {
            messages.value = RecordingMessage(file.id, "Allow the microphone to record")
            return
        }
        soundCheck?.stop() // the microphone belongs to the take
        var take: PendingTake? = null
        try {
            // The marker is on disk before the microphone opens, so a crash at any point can be recovered.
            val begun = store.begin(file.id, file.title, file.folderId, clock())
            take = begun
            val setup = startTake(begun.audio)
            if (setup == null) {
                store.discard(begun)
                messages.value = RecordingMessage(file.id, "Couldn't start recording")
                return
            }
            active = Session(file, begun)
            notices(file.id, setup)
        } catch (_: Exception) {
            take?.let(store::discard)
            messages.value = RecordingMessage(file.id, "Couldn't start recording")
            return
        }
        val started = elapsedClock()
        recording.value = Recording(file.id, title = file.title, background = background)
        meterState.value = MeterState()
        metering = scope.launch {
            while (true) {
                delay(meterIntervalMs)
                val reading = recorder.peak() ?: continue
                meterState.update { it?.next(reading, elapsedClock()) }
            }
        }
        timer = scope.launch {
            while (true) {
                delay(250)
                recording.update { it?.copy(elapsedMs = (elapsedClock() - started).coerceAtLeast(0)) }
            }
        }
    }

    /** What a take started on, for telling the player when it isn't what they asked for. */
    private class Setup(val wanted: InputDevice?, val missing: Boolean, val first: RecordingConfig, val used: RecordingConfig)

    /** Tries each configuration in turn until the recorder starts; null if none did. */
    private fun startTake(output: java.io.File): Setup? {
        val chosen = choice()
        val connected = runCatching { devices?.list() }.getOrNull().orEmpty()
        val wanted = InputSelection.resolve(chosen.inputKey, connected)
        val attempts = RecordingProfiles.attempts(chosen.quality, wanted, unprocessedSupported())
        for (config in attempts) {
            try {
                recorder.start(output, config)
                return Setup(wanted, InputSelection.missing(chosen.inputKey, connected), attempts.first(), config)
            } catch (_: Exception) {
                runCatching { output.delete() }
            }
        }
        return null
    }

    private fun notices(fileId: String, setup: Setup) {
        val text = when {
            setup.missing -> "The microphone you chose isn't connected. Recording on the phone's microphone."
            setup.wanted != null && setup.used.deviceId == null ->
                "Couldn't record on ${setup.wanted.name}. Recording on the phone's microphone."
            setup.used.profile != setup.first.profile ->
                "This input can't do the quality you chose. Recording at ${setup.used.profile.sampleRate / 1000.0} kHz, " +
                    if (setup.used.profile.channels == 2) "stereo." else "mono."
            else -> null
        }
        if (text != null) messages.value = RecordingMessage(fileId, text)
        val key = setup.wanted?.takeIf { setup.used.deviceId != null }?.key
        deviceWatch?.cancel()
        deviceWatch = if (key != null && devices != null) scope.launch {
            devices.changes.collect { now ->
                if (InputSelection.change(key, now) == InputChange.Lost) {
                    messages.value = RecordingMessage(fileId, "The microphone was disconnected. The take continues on the phone's microphone.")
                    deviceWatch?.cancel()
                }
            }
        } else null
    }

    /** Rescues takes an earlier run never finished (see [RecordingRecovery]); call once at start-up. Returns messages to show. */
    suspend fun recoverUnfinished(): List<String> =
        RecordingRecovery(store, takeIngest).recover(active?.take)

    private val takeIngest = TakeIngest(library, storage, finalizer, store, zone)

    /** Stops the microphone immediately. The returned job submits and links the finished recording. */
    @MainThread
    fun stop(fileId: String): Job? {
        val session = active?.takeIf { it.file.id == fileId } ?: return null
        active = null
        finishing.update { it + 1 } // before the state clears, so `busy` never dips between recording and saving
        // A recorder that fails to finalise still leaves the raw AAC on disk, which is kept: audio is never dropped here.
        runCatching { recorder.stop() }
        timer?.cancel()
        timer = null
        metering?.cancel()
        metering = null
        deviceWatch?.cancel()
        deviceWatch = null
        val clips = meterState.value?.takeIf { it.clipped }?.clipCount
        meterState.value = null
        recording.value = null
        if (clips != null && messages.value == null) {
            messages.value = RecordingMessage(
                fileId, "This take clipped: the input was too loud. Lower the volume or move back next time.",
            )
        }
        return scope.launch {
            try {
                when (takeIngest.ingest(session.take, recovered = false)) {
                    is TakeOutcome.Added -> Unit
                    TakeOutcome.Empty -> messages.value = RecordingMessage(fileId, "Couldn't finish recording: no sound was captured")
                    TakeOutcome.KeptForRetry -> messages.value = RecordingMessage(
                        fileId, "The recording is saved on this phone but couldn't be added yet. Wave Pool will try again next time it opens.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messages.value = RecordingMessage(fileId, "Couldn't add the recording to your library")
            } finally {
                finishing.update { it - 1 }
            }
        }
    }
}
