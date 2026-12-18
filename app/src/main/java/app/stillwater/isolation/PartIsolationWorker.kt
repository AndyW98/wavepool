package app.stillwater.isolation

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
import app.stillwater.R
import app.stillwater.StillwaterApp
import app.stillwater.ai.models.JobGate
import app.stillwater.ai.models.ModelNotReadyException
import app.stillwater.ai.models.OnDeviceJobs
import app.stillwater.ai.models.gate
import app.stillwater.ai.models.runUnlessRecording
import app.stillwater.ai.models.shouldDeleteWorkFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Isolates one instrument of one recording in the background; resumable via its work folder (in
 * `noBackupFilesDir`). Jobs run one at a time ([isolating]) so two models never load at once, and a job steps aside
 * (retrying later) whenever the owner starts recording.
 */
class PartIsolationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private var promoted = false
    private var shownPercent = -1

    override suspend fun doWork(): Result {
        val recordingId = inputData.getString(KEY_RECORDING) ?: return Result.failure()
        val instrument = inputData.getString(KEY_INSTRUMENT) ?: return Result.failure()
        val c = (applicationContext as StillwaterApp).container
        if (!isolating.tryLock()) {
            setProgress(workDataOf(KEY_WAITING to true))
            isolating.lock()
        }
        try {
            return runLocked(c, recordingId, instrument)
        } finally {
            isolating.unlock()
            if (promoted) runCatching { notificationManager().cancel(notificationId()) }
        }
    }

    private suspend fun runLocked(c: AppContainer, recordingId: String, instrument: String): Result {
        val workName = PartIsolationScheduler.workName(recordingId, instrument)
        when (gate(c.aiSettings.enabled.value, c.backgroundJobsMustWait().first())) {
            JobGate.STOP -> {
                deleteWorkFolders(root(applicationContext), workName)
                return Result.failure()
            }
            JobGate.WAIT -> return Result.retry()
            JobGate.RUN -> Unit
        }
        val separator = try {
            c.partSeparator()
        } catch (e: ModelNotReadyException) {
            // No model yet: fail without touching the library (the sheet offers set-up instead).
            return failure(instrument, e.message ?: SET_UP_ISOLATE_PART)
        }
        return try {
            isolate(c, recordingId, instrument, separator)
        } finally {
            separator.close()
        }
    }

    private suspend fun isolate(c: AppContainer, recordingId: String, instrument: String, separator: PartSeparator): Result {
        val dir = workDir(root(applicationContext), PartIsolationScheduler.workName(recordingId, instrument), separator)
        if (File(dir, ADDED_MARKER).exists()) {
            // The part was added before the app was stopped; only the clean-up was left.
            dir.deleteRecursively()
            return Result.success()
        }
        try {
            setForeground(getForegroundInfo())
            promoted = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Foreground promotion can be refused (e.g. started from the background); carry on without it.
        }
        return try {
            val recording = c.localLibrary.get(recordingId)
                ?: return gone(dir, instrument, "The recording is no longer in your library")
            val (file, uri) = c.localLibrary.mediaFileOrUri(recording)
            val source = file?.let { Uri.fromFile(it).toString() } ?: uri
                ?: return gone(dir, instrument, "The recording's file is missing")
            val output = runUnlessRecording(c.backgroundJobsMustWait()) {
                withContext(Dispatchers.IO) {
                    PartIsolator(c.audioCodec, separator, dir).run(source, PartQuery.Instrument(instrument), recording.video?.durationMs) { p ->
                        setProgressAsync(workDataOf(KEY_PROGRESS to p))
                        showProgress(instrument, p)
                    }
                }
            } ?: return Result.retry() // a recording or voice started: keep the work folder and resume afterwards
            val label = if (separator.isPlaceholder) "$instrument (test copy)" else instrument
            withContext(NonCancellable) {
                val partId = c.localLibrary.addPart(recordingId, output, label)
                File(dir, ADDED_MARKER).writeText(partId) // a rerun after a kill here must not add it twice
            }
            dir.deleteRecursively()
            Result.success()
        } catch (e: CancellationException) {
            // A system stop (timeout, preemption, quota) is rescheduled, so keep the chunks to resume from.
            // Before API 31 the reason is unavailable: keep the folder (a re-run resumes from it).
            val byApp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP
            if (shouldDeleteWorkFolder(byApp)) dir.deleteRecursively()
            throw e
        } catch (e: Exception) {
            Log.e(LOG_TAG, "Isolating $instrument failed", e)
            dir.deleteRecursively()
            failure(instrument, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun gone(dir: File, instrument: String, message: String): Result {
        dir.deleteRecursively()
        return failure(instrument, message)
    }

    private fun failure(instrument: String, message: String): Result = Result.failure(
        workDataOf(KEY_ERROR to message, KEY_INSTRUMENT to instrument, KEY_FAILED_AT to System.currentTimeMillis()),
    )

    /** Updates the foreground notification's progress bar, at most once per whole percent. */
    private fun showProgress(instrument: String, progress: Float) {
        if (!promoted) return // an un-promoted job has no notification; posting one would outlive the job
        val percent = (progress * 100).roundToInt().coerceIn(0, 100)
        if (percent == shownPercent) return
        shownPercent = percent
        runCatching { notificationManager().notify(notificationId(), notification(instrument, percent)) }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = notification(inputData.getString(KEY_INSTRUMENT).orEmpty(), shownPercent.coerceAtLeast(0))
        val notifId = notificationId()
        return when {
            Build.VERSION.SDK_INT >= 35 -> ForegroundInfo(notifId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ForegroundInfo(notifId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> ForegroundInfo(notifId, n)
        }
    }

    private fun notificationManager(): NotificationManager = applicationContext.getSystemService(NotificationManager::class.java)

    private fun notificationId() = 2000 + id.hashCode().mod(100_000)

    private fun notification(instrument: String, percent: Int): android.app.Notification {
        val ctx = applicationContext
        val nm = notificationManager()
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Part isolation", NotificationManager.IMPORTANCE_LOW))
        }
        val cancel = WorkManager.getInstance(ctx).createCancelPendingIntent(id)
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_isolate)
            .setContentTitle("Isolating $instrument")
            .setContentText("$percent%")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, false)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancel)
            .build()
    }

    companion object {
        const val KEY_RECORDING = "recordingId"
        const val KEY_INSTRUMENT = "instrument"
        const val KEY_PROGRESS = "progress"
        const val KEY_WAITING = "waiting"
        const val KEY_ERROR = "error"
        const val KEY_FAILED_AT = "failedAt"
        const val ROOT = "part-isolation"
        private const val CHANNEL = "part-isolation"
        private const val LOG_TAG = "PartIsolation"

        /** Written once the part is in the library, so a rerun only cleans up. */
        const val ADDED_MARKER = "added"

        /** One isolation at a time in this process, shared with other on-device model jobs: each loads a large model. */
        internal val isolating: Mutex get() = OnDeviceJobs.oneAtATime

        /** Work folders live outside the cache (a 2-hour recording needs gigabytes) and outside backups. */
        fun root(context: Context) = File(context.noBackupFilesDir, ROOT)

        /** Work folder named for the job, the separator and its model, so a changed model never reuses stale chunks. */
        fun workDir(root: File, workName: String, separator: PartSeparator): File {
            val kind = separator.javaClass.simpleName.ifEmpty { "separator" }
            val model = separator.modelKey.takeIf { it.isNotEmpty() }?.let { "-$it" }.orEmpty()
            val key = "$kind-${separator.sampleRate}-${separator.chunkSeconds}-${separator.overlapSeconds}$model"
            return File(root, "$workName-$key")
        }

        /** Deletes every work folder of [workName] (whatever separator made it). */
        fun deleteWorkFolders(root: File, workName: String) {
            root.listFiles { f -> f.name.startsWith("$workName-") }?.forEach { it.deleteRecursively() }
        }
    }
}

/** What the player shows about part isolation for one recording. */
sealed interface IsolationStatus {
    data class Waiting(val instrument: String) : IsolationStatus
    data class Running(val instrument: String, val progress: Float) : IsolationStatus
    data class Failed(val workId: String, val instrument: String, val message: String) : IsolationStatus
}

/** "Isolating clarinet… 35%", "Waiting to isolate clarinet…", "Couldn't isolate clarinet: …". */
fun isolationLabel(status: IsolationStatus): String = when (status) {
    is IsolationStatus.Running -> "Isolating ${status.instrument}… ${(status.progress * 100).toInt()}%"
    is IsolationStatus.Waiting -> "Waiting to isolate ${status.instrument}…"
    is IsolationStatus.Failed -> "Couldn't isolate ${status.instrument}: ${status.message}"
}

class PartIsolationScheduler(private val context: Context) {
    private val work get() = WorkManager.getInstance(context)

    /** Queues isolation of [instrument] from [recordingId]; a second request for the same pair is ignored. */
    fun enqueue(recordingId: String, instrument: String) {
        val req = OneTimeWorkRequestBuilder<PartIsolationWorker>()
            .setInputData(workDataOf(PartIsolationWorker.KEY_RECORDING to recordingId, PartIsolationWorker.KEY_INSTRUMENT to instrument))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES) // waits for a recording to end
            .addTag(TAG)
            .addTag(recordTag(recordingId))
            .addTag(instrumentTag(instrument))
            .build()
        work.enqueueUniqueWork(workName(recordingId, instrument), ExistingWorkPolicy.KEEP, req)
    }

    /** What's happening with [recordingId]'s isolation jobs; null when nothing is queued, running or failed. */
    fun status(recordingId: String): Flow<IsolationStatus?> =
        work.getWorkInfosByTagFlow(recordTag(recordingId)).map(::statusOf).distinctUntilChanged()

    /** Stops [recordingId]'s queued and running jobs and deletes their work folders. */
    fun cancel(recordingId: String) {
        work.cancelAllWorkByTag(recordTag(recordingId))
        PartIsolationWorker.root(context).listFiles { f -> f.name.startsWith("part-$recordingId-") }?.forEach { it.deleteRecursively() }
    }

    fun cancelAll() {
        work.cancelAllWorkByTag(TAG)
        PartIsolationWorker.root(context).deleteRecursively()
    }

    companion object {
        const val TAG = "part-isolation"
        private const val INSTRUMENT_PREFIX = "instrument:"
        fun recordTag(recordingId: String) = "part-of-$recordingId"
        fun instrumentTag(instrument: String) = "$INSTRUMENT_PREFIX$instrument"
        fun workName(recordingId: String, instrument: String) = "part-$recordingId-${instrument.lowercase()}"

        /** A running job wins, then a queued one, then the most recent failure that says why. */
        fun statusOf(infos: List<WorkInfo>): IsolationStatus? {
            infos.firstOrNull { it.state == WorkInfo.State.RUNNING }?.let { info ->
                val p = info.progress
                return if (p.keyValueMap.containsKey(PartIsolationWorker.KEY_WAITING)) {
                    IsolationStatus.Waiting(instrumentOf(info))
                } else {
                    IsolationStatus.Running(instrumentOf(info), p.progressOrNull() ?: 0f)
                }
            }
            infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }?.let {
                return IsolationStatus.Waiting(instrumentOf(it))
            }
            return infos.filter { it.state == WorkInfo.State.FAILED && it.outputData.getString(PartIsolationWorker.KEY_ERROR) != null }
                .maxByOrNull { it.outputData.getLong(PartIsolationWorker.KEY_FAILED_AT, 0L) }
                ?.let { IsolationStatus.Failed(it.id.toString(), instrumentOf(it), it.outputData.getString(PartIsolationWorker.KEY_ERROR)!!) }
        }

        private fun instrumentOf(info: WorkInfo): String =
            info.outputData.getString(PartIsolationWorker.KEY_INSTRUMENT)
                ?: info.tags.firstOrNull { it.startsWith(INSTRUMENT_PREFIX) }?.removePrefix(INSTRUMENT_PREFIX)
                ?: "a part"

        private fun Data.progressOrNull(): Float? =
            if (keyValueMap.containsKey(PartIsolationWorker.KEY_PROGRESS)) getFloat(PartIsolationWorker.KEY_PROGRESS, 0f) else null
    }
}
