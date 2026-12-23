package app.stillwater.ai.optimize

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.stillwater.StillwaterApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Runs the optimizer in the background with a progress notification. Android 15 and later give all of an app's dataSync
 * services together 6 hours in 24 while it's in the background; when they're used up, or Android stops the job for
 * another reason, WorkManager queues it again and the run carries on from its record. Without a foreground service that
 * is in shorter turns, which is why every finished test is saved.
 */
class OptimizerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = coroutineScope {
        val optimizer = (applicationContext as StillwaterApp).container.deviceOptimizer
        val promoted = try {
            setForeground(getForegroundInfo())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false // refused, e.g. started from the background; carry on without it
        }
        // An un-promoted job posts nothing, as that notification would outlive it.
        val updates = if (!promoted) null else launch {
            optimizer.state.map(::notificationText).distinctUntilChanged().collect { (text, percent) ->
                runCatching { notificationManager().notify(NOTIFICATION, notification(text, percent)) }
            }
        }
        try {
            // The optimizer reports a failure itself, and queues what comes after a wait for Wi-Fi.
            optimizer.run()
            Result.success()
        } finally {
            updates?.cancel()
            if (promoted) runCatching { notificationManager().cancel(NOTIFICATION) }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = notification("Checking this device", 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION, n)
        }
    }

    private fun notificationManager(): NotificationManager = applicationContext.getSystemService(NotificationManager::class.java)

    private fun notification(text: String, percent: Int): Notification {
        val nm = notificationManager()
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI optimizer", NotificationManager.IMPORTANCE_LOW))
        }
        return NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Optimizing your AI")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, false)
            .build()
    }

    companion object {
        const val WORK_NAME = "ai-optimizer"
        private const val CHANNEL = "ai-optimizer"
        private const val NOTIFICATION = 3100
    }
}

/** The notification's line and percent. */
internal fun notificationText(state: OptimizerState): Pair<String, Int> {
    val running = state as? OptimizerState.Running ?: return "Finishing" to 100
    val text = when (running.pause) {
        OptimizerPause.WIFI -> "Waiting for a network"
        OptimizerPause.COOLING -> "Waiting for this device to cool down"
        OptimizerPause.BUSY -> "Waiting until you're done"
        OptimizerPause.APP_CLOSED -> "Carrying on soon"
        null -> when (running.stage) {
            OptimizerStage.CHECKING -> "Checking this device"
            OptimizerStage.DOWNLOADING -> "Downloading a model"
            OptimizerStage.TESTING -> "Testing a model"
            OptimizerStage.TOGETHER -> "Testing the models together"
            OptimizerStage.SWITCHING -> "Switching over"
        }
    }
    return text to (running.progress * 100).roundToInt()
}

/** [OptimizerJobs] on WorkManager: one unique job. */
internal class WorkManagerOptimizerJobs(private val context: Context) : OptimizerJobs {
    private val work get() = WorkManager.getInstance(context)

    override fun run() {
        // No network needed to begin with: what's left may be tests only.
        work.enqueueUniqueWork(OptimizerWorker.WORK_NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<OptimizerWorker>().build())
    }

    override fun runWhenOnline(wifiOnly: Boolean, replace: Boolean) {
        val request = OneTimeWorkRequestBuilder<OptimizerWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build(),
            )
            .setInitialDelay(WAIT_SECONDS, TimeUnit.SECONDS) // in case the two disagree about the network
            .build()
        // The run that asks is still finishing, so this one comes after it.
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        work.enqueueUniqueWork(OptimizerWorker.WORK_NAME, policy, request)
    }

    override fun cancel() {
        work.cancelUniqueWork(OptimizerWorker.WORK_NAME)
    }

    private companion object {
        const val WAIT_SECONDS = 15L
    }
}
