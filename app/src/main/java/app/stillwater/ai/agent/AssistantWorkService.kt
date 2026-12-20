package app.stillwater.ai.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.stillwater.MainActivity

/**
 * The foreground service [AssistantKeepAlive] holds while the assistant works (#146): it keeps the process from being
 * frozen or stopped in the background and shows what is running. A partial wake lock keeps the CPU awake (with the
 * screen off) only while a chat is actually working, not while every chat is waiting for an approval.
 */
class AssistantWorkService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val work = current
        if (work == null || !work.any) {
            stopSelf()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this, work), type)
        instance = this
        apply(work)
        // If Android stops the process, the replies in it are gone: there is nothing to come back for.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    /** Shows [work] and holds the wake lock only while something works. */
    internal fun apply(work: AssistantKeepAlive.Work) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(this, work))
        if (work.working > 0) {
            val lock = wakeLock ?: getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wavepool:assistant")
                ?.apply { setReferenceCounted(false) }
                ?.also { wakeLock = it }
            lock?.acquire(WAKE_LOCK_MILLIS) // renewed on each change while work goes on
        } else {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    /** [AssistantKeepAlive.Service] for this app: starts, updates and stops [AssistantWorkService]. */
    class Port(private val context: Context) : AssistantKeepAlive.Service {
        override fun hold(work: AssistantKeepAlive.Work): Boolean {
            current = work
            instance?.let {
                it.apply(work)
                return true
            }
            return try {
                ContextCompat.startForegroundService(context, Intent(context, AssistantWorkService::class.java))
                true
            } catch (e: IllegalStateException) {
                // Android 12+ refuses to start a foreground service from the background (ForegroundServiceStart-
                // NotAllowedException). Replies start from the app in front, so this means the app already left.
                Log.w(TAG, "Couldn't keep the assistant running in the background", e)
                false
            }
        }

        override fun release() {
            current = null
            context.stopService(Intent(context, AssistantWorkService::class.java))
        }
    }

    companion object {
        private const val TAG = "AssistantWork"
        private const val CHANNEL = "assistant_work"
        private const val NOTIFICATION_ID = 951
        private const val WAKE_LOCK_MILLIS = 10 * 60_000L

        @Volatile private var current: AssistantKeepAlive.Work? = null
        @Volatile private var instance: AssistantWorkService? = null

        /** The notification's text for [work]. */
        fun text(work: AssistantKeepAlive.Work): Pair<String, String> {
            val total = work.working + work.waiting
            val title = if (total == 1) "The assistant is working on a chat" else "The assistant is working on $total chats"
            val detail = when {
                work.waiting == 0 -> "It keeps going if you leave Wave Pool."
                work.working == 0 && work.waiting == 1 -> "It needs your approval to go on."
                work.working == 0 -> "${work.waiting} chats need your approval to go on."
                else -> "${work.waiting} need your approval to go on."
            }
            return title to detail
        }

        private fun notification(context: Context, work: AssistantKeepAlive.Work): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Assistant at work", NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val (title, detail) = text(work)
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(detail)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build()
        }
    }
}
