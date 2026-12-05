package app.stillwater.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.stillwater.MainActivity
import app.stillwater.StillwaterApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Keeps a take recording with the screen off or the app in the background (#25), as a foreground service of type
 * `microphone` with an ongoing notification (elapsed time, **Stop**; tapping opens the app). It is started only from the
 * Record button while the app is in the foreground. The recorder is the process-wide [ScoreRecorder]; this service keeps the
 * process alive and shows its state through [BackgroundRecordingSession].
 */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: BackgroundRecordingSession? = null
    private var focus: AudioFocusRequest? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val recorder = (application as StillwaterApp).container.scoreRecorder
        if (intent?.action == ACTION_STOP) {
            session?.stop() ?: stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        val initial = RecordingNotification.content(recorder.state.value, false, title)
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(initial), type)
        if (session == null) {
            session = BackgroundRecordingSession(
                recorder, scope, title,
                onContent = { NotificationManagerCompat.from(this).notifyIfAllowed(this, notification(it)) },
                onDone = { stopForegroundAndSelf() },
            ).also { it.begin() }
            watchFocus()
        }
        // Not sticky: if the system kills the service the take is recovered by the next launch (RecordingRecovery).
        return START_NOT_STICKY
    }

    private fun NotificationManagerCompat.notifyIfAllowed(context: Context, n: Notification) {
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            Build.VERSION.SDK_INT < 33
        ) notify(NOTIFICATION_ID, n)
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** A call or alarm taking audio focus doesn't end the take; the notification says it may be silent meanwhile. */
    private fun watchFocus() {
        val audio = getSystemService(AudioManager::class.java) ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { change ->
                session?.setInterrupted(change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            }
            .build()
        focus = request
        runCatching { audio.requestAudioFocus(request) }
    }

    override fun onDestroy() {
        focus?.let { f -> runCatching { getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(f) } }
        scope.cancel()
        session = null
        super.onDestroy()
    }

    private fun notification(content: NotificationContent): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 951
        const val ACTION_STOP = "app.stillwater.STOP_RECORDING"
        private const val EXTRA_TITLE = "title"

        /**
         * Starts the service from the Record button. False when Android refuses (notifications off, or a background-start
         * restriction): the take then records as before and stops when the app leaves the foreground.
         */
        fun start(context: Context, scoreTitle: String): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            return runCatching {
                ContextCompat.startForegroundService(
                    context, Intent(context, RecordingService::class.java).putExtra(EXTRA_TITLE, scoreTitle),
                )
            }.isSuccess
        }
    }
}
