package app.stillwater.ai.speech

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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps a user-selected live voice call available with a visible notification. Never restarts a call. */
class VoiceCallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val calls get() = (application as StillwaterApp).container.voiceCalls
    private var call: VoiceCalls.Call? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == END) {
            if (calls.active.value === call) calls.end()
            stopSelf()
            return START_NOT_STICKY
        }
        val current = calls.active.value
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (current == null || current.startedAt != intent?.getLongExtra(STARTED_AT, Long.MIN_VALUE)) {
            if (call == null) stopSelf()
            return START_NOT_STICKY
        }
        if (current === call) return START_NOT_STICKY
        call?.foregroundService?.value = false
        call = current
        current.foregroundService.value = true
        scope.launch {
            calls.active.first { it !== current }
            if (call === current) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        call?.foregroundService?.value = false
        if (call != null && calls.active.value === call) calls.end()
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Voice calls", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val end = PendingIntent.getService(
            this, 0, Intent(this, VoiceCallService::class.java).setAction(END), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Wave Pool voice call")
            .setContentText("Voice mode can use the microphone in the background.")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "End call", end)
            .build()
    }

    companion object {
        private const val CHANNEL = "voice_calls"
        private const val NOTIFICATION_ID = 952
        private const val STARTED_AT = "voice_started_at"
        private const val END = "app.stillwater.END_VOICE_CALL"

        internal fun start(context: Context, call: VoiceCalls.Call): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            return runCatching {
                ContextCompat.startForegroundService(
                    context, Intent(context, VoiceCallService::class.java).putExtra(STARTED_AT, call.startedAt),
                )
            }.isSuccess
        }
    }
}
