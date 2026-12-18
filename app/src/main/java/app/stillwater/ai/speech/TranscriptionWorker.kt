package app.stillwater.ai.speech

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.stillwater.AppContainer
import app.stillwater.StillwaterApp
import app.stillwater.ai.models.JobGate
import app.stillwater.ai.models.ModelNotReadyException
import app.stillwater.ai.models.OnDeviceJobs
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.models.gate
import app.stillwater.ai.models.runUnlessRecording
import app.stillwater.ai.models.setUpFirstMessage
import app.stillwater.ai.models.shouldDeleteWorkFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Transcribes one recording on the phone (whisper.cpp with the [UseCase.TRANSCRIBE_RECORDINGS] model) and adds
 * the transcript as a Markdown note linked `transcript_of` the recording. Follows the part-isolation rules
 * ([OnDeviceJobs]): one model job at a time, steps aside (retrying later) while the owner records, and stops
 * with AI off. Resumable via its work folder (in `noBackupFilesDir`); see [RecordingTranscriber].
 */
class TranscriptionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private var promoted = false
    private var shownPercent = -1

    override suspend fun doWork(): Result {
        val recordingId = inputData.getString(KEY_RECORDING) ?: return Result.failure()
        val c = (applicationContext as StillwaterApp).container
        if (!OnDeviceJobs.oneAtATime.tryLock()) {
            setProgress(workDataOf(KEY_WAITING to true))
            OnDeviceJobs.oneAtATime.lock()
        }
        try {
            return runLocked(c, recordingId)
        } finally {
            OnDeviceJobs.oneAtATime.unlock()
            if (promoted) runCatching { notificationManager().cancel(notificationId()) }
        }
    }

    private suspend fun runLocked(c: AppContainer, recordingId: String): Result {
        val root = root(applicationContext)
        when (gate(c.aiSettings.enabled.value, c.backgroundJobsMustWait().first())) {
            JobGate.STOP -> {
                deleteWorkFolders(root, recordingId)
                return Result.failure()
            }
            JobGate.WAIT -> return Result.retry()
            JobGate.RUN -> Unit
        }
        return transcribe(c, recordingId, File(root, workFolderName(recordingId, modelKey(c))))
    }

    private suspend fun transcribe(c: AppContainer, recordingId: String, dir: File): Result {
        if (File(dir, ADDED_MARKER).exists()) {
            // The note was added before the app was stopped; only the clean-up was left.
            dir.deleteRecursively()
            return Result.success()
        }
        val recording = c.localLibrary.get(recordingId) ?: return gone(dir, "The recording is no longer in your library")
        try {
            setForeground(foregroundInfo(recording.title))
            promoted = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Foreground promotion can be refused (e.g. started from the background); carry on without it.
        }
        return try {
            val (file, uri) = c.localLibrary.mediaFileOrUri(recording)
            val source = file?.let { Uri.fromFile(it).toString() } ?: uri ?: return gone(dir, "The recording's file is missing")
            val segments = runUnlessRecording(c.backgroundJobsMustWait()) {
                c.speechEngines.withEngine(UseCase.TRANSCRIBE_RECORDINGS) { engine ->
                    withContext(Dispatchers.IO) {
                        RecordingTranscriber(c.audioCodec, engine, dir).run(source, recording.video?.durationMs) { p ->
                            setProgressAsync(workDataOf(KEY_PROGRESS to p))
                            showProgress(recording.title, p)
                        }
                    }
                }
            } ?: return Result.retry() // a recording or voice started: keep the work folder and resume afterwards
            val markdown = TranscriptNote.markdown(recording.title, segments)
            withContext(NonCancellable) {
                val noteId = c.localLibrary.addTranscript(recordingId, markdown, TranscriptNote.title(recording.title))
                File(dir, ADDED_MARKER).writeText(noteId) // a rerun after a kill here must not add it twice
            }
            dir.deleteRecursively()
            Result.success()
        } catch (e: CancellationException) {
            // A system stop is rescheduled, so keep the finished chunks to resume from; the app's cancel deletes them.
            val byApp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP
            if (shouldDeleteWorkFolder(byApp)) dir.deleteRecursively()
            throw e
        } catch (e: ModelNotReadyException) {
            failure(e.message ?: setUpFirstMessage(UseCase.TRANSCRIBE_RECORDINGS))
        } catch (e: Exception) {
            Log.e(LOG_TAG, "Transcribing failed", e)
            dir.deleteRecursively()
            failure(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun gone(dir: File, message: String): Result {
        dir.deleteRecursively()
        return failure(message)
    }

    private fun failure(message: String): Result =
        Result.failure(workDataOf(KEY_ERROR to message, KEY_FAILED_AT to System.currentTimeMillis()))

    private fun showProgress(title: String, progress: Float) {
        if (!promoted) return
        val percent = (progress * 100).roundToInt().coerceIn(0, 100)
        if (percent == shownPercent) return
        shownPercent = percent
        runCatching { notificationManager().notify(notificationId(), notification(title, percent)) }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("a recording")

    private fun foregroundInfo(title: String): ForegroundInfo {
        val n = notification(title, shownPercent.coerceAtLeast(0))
        return when {
            Build.VERSION.SDK_INT >= 35 -> ForegroundInfo(notificationId(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ForegroundInfo(notificationId(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> ForegroundInfo(notificationId(), n)
        }
    }

    private fun notificationManager(): NotificationManager = applicationContext.getSystemService(NotificationManager::class.java)

    private fun notificationId() = 4000 + id.hashCode().mod(100_000)

    private fun notification(title: String, percent: Int): android.app.Notification {
        val ctx = applicationContext
        val nm = notificationManager()
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Transcription", NotificationManager.IMPORTANCE_LOW))
        }
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Transcribing $title")
            .setContentText("$percent%")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, false)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", WorkManager.getInstance(ctx).createCancelPendingIntent(id))
            .build()
    }

    companion object {
        const val KEY_RECORDING = "recordingId"
        const val KEY_PROGRESS = "progress"
        const val KEY_WAITING = "waiting"
        const val KEY_ERROR = "error"
        const val KEY_FAILED_AT = "failedAt"
        const val ROOT = "transcription"
        private const val CHANNEL = "transcription"
        private const val LOG_TAG = "Transcription"

        /** Written once the note is in the library, so a rerun only cleans up. */
        const val ADDED_MARKER = "added"

        /** Work folders live outside the cache and outside backups. */
        fun root(context: Context) = File(context.noBackupFilesDir, ROOT)

        /** Named for the recording and the model, so a changed model never reuses another's segments. */
        fun workFolderName(recordingId: String, modelKey: String) = "transcript-$recordingId-$modelKey"

        /** The ready model file's name and size, or "model" (the fake engine in tests has none). */
        internal fun modelKey(c: AppContainer): String =
            c.modelStore.readyFile(UseCase.TRANSCRIBE_RECORDINGS)?.let { "${it.nameWithoutExtension}-${it.length()}" } ?: "model"

        fun deleteWorkFolders(root: File, recordingId: String) {
            root.listFiles { f -> f.name.startsWith("transcript-$recordingId-") }?.forEach { it.deleteRecursively() }
        }
    }
}

/** What the player shows about transcribing one recording. */
sealed interface TranscriptionStatus {
    data object Waiting : TranscriptionStatus
    data class Running(val progress: Float) : TranscriptionStatus
    data class Failed(val workId: String, val message: String) : TranscriptionStatus
}

/** "Transcribing… 35%", "Waiting to transcribe…", "Couldn't transcribe: …". */
fun transcriptionLabel(status: TranscriptionStatus): String = when (status) {
    is TranscriptionStatus.Running -> "Transcribing… ${(status.progress * 100).toInt()}%"
    TranscriptionStatus.Waiting -> "Waiting to transcribe…"
    is TranscriptionStatus.Failed -> "Couldn't transcribe: ${status.message}"
}

class TranscriptionScheduler(private val context: Context) {
    private val work get() = WorkManager.getInstance(context)

    /** Queues a transcript of [recordingId]; a second request while one is queued or running is ignored. */
    fun enqueue(recordingId: String) {
        val req = OneTimeWorkRequestBuilder<TranscriptionWorker>()
            .setInputData(workDataOf(TranscriptionWorker.KEY_RECORDING to recordingId))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES) // waits for a recording to end
            .addTag(TAG)
            .addTag(recordTag(recordingId))
            .build()
        work.enqueueUniqueWork(workName(recordingId), ExistingWorkPolicy.KEEP, req)
    }

    /** What's happening with [recordingId]'s transcription; null when nothing is queued, running or failed. */
    fun status(recordingId: String): Flow<TranscriptionStatus?> =
        work.getWorkInfosByTagFlow(recordTag(recordingId)).map(::statusOf).distinctUntilChanged()

    /** Stops [recordingId]'s queued or running job and deletes its work folder. */
    fun cancel(recordingId: String) {
        work.cancelAllWorkByTag(recordTag(recordingId))
        TranscriptionWorker.deleteWorkFolders(TranscriptionWorker.root(context), recordingId)
    }

    fun cancelAll() {
        work.cancelAllWorkByTag(TAG)
        TranscriptionWorker.root(context).deleteRecursively()
    }

    companion object {
        const val TAG = "transcription"
        fun recordTag(recordingId: String) = "transcript-of-$recordingId"
        fun workName(recordingId: String) = "transcript-$recordingId"

        /** A running job wins, then a queued one, then the most recent failure that says why. */
        fun statusOf(infos: List<WorkInfo>): TranscriptionStatus? {
            infos.firstOrNull { it.state == WorkInfo.State.RUNNING }?.let { info ->
                val p = info.progress
                return if (p.keyValueMap.containsKey(TranscriptionWorker.KEY_WAITING)) {
                    TranscriptionStatus.Waiting
                } else {
                    TranscriptionStatus.Running(p.progressOrNull() ?: 0f)
                }
            }
            if (infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return TranscriptionStatus.Waiting
            return infos.filter { it.state == WorkInfo.State.FAILED && it.outputData.getString(TranscriptionWorker.KEY_ERROR) != null }
                .maxByOrNull { it.outputData.getLong(TranscriptionWorker.KEY_FAILED_AT, 0L) }
                ?.let { TranscriptionStatus.Failed(it.id.toString(), it.outputData.getString(TranscriptionWorker.KEY_ERROR)!!) }
        }

        private fun Data.progressOrNull(): Float? =
            if (keyValueMap.containsKey(TranscriptionWorker.KEY_PROGRESS)) getFloat(TranscriptionWorker.KEY_PROGRESS, 0f) else null
    }
}
