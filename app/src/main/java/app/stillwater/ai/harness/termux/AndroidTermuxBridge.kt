package app.stillwater.ai.harness.termux

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [TermuxBridge] through Termux's `RunCommandService` (constants from Termux's `TermuxConstants`; the wiki page
 * "RUN_COMMAND Intent"). Results come back through a [PendingIntent] to [TermuxResultReceiver], which isn't exported:
 * only Termux, holding that intent, can answer.
 */
class AndroidTermuxBridge(private val context: Context) : TermuxBridge {
    override fun installed(): Boolean = try {
        context.packageManager.getPackageInfo(TermuxBridge.PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    override fun permitted(): Boolean =
        ContextCompat.checkSelfPermission(context, TermuxBridge.PERMISSION) == PackageManager.PERMISSION_GRANTED

    override suspend fun run(script: TermuxScript, stdin: String?): TermuxResult {
        val id = UUID.randomUUID().toString()
        val answer = CompletableDeferred<TermuxResult>()
        pending[id] = answer
        try {
            val reply = Intent(context, TermuxResultReceiver::class.java).putExtra(EXTRA_REQUEST, id)
            val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val callback = PendingIntent.getBroadcast(context, id.hashCode(), reply, flags)
            val intent = command(script, background = true)
                .putExtra(PENDING_INTENT, callback)
                .apply { if (stdin != null) putExtra(STDIN, stdin) }
            start(intent)?.let { return TermuxResult(null, "", "", it) }
            return withTimeoutOrNull(TIMEOUT_MILLIS) { answer.await() }
                ?: TermuxResult(null, "", "", "Termux didn’t answer within ${TIMEOUT_MILLIS / 60_000} minutes.")
        } finally {
            pending.remove(id)
        }
    }

    override fun openTerminal(script: TermuxScript) {
        start(command(script, background = false))
        // Android may not let Termux bring its window up by itself; opening it from here (in front) does.
        context.packageManager.getLaunchIntentForPackage(TermuxBridge.PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?.let { runCatching { context.startActivity(it) } }
    }

    private fun command(script: TermuxScript, background: Boolean) = Intent(ACTION).apply {
        setClassName(TermuxBridge.PACKAGE, SERVICE)
        putExtra(PATH, BASH)
        putExtra(ARGUMENTS, arrayOf("-c", script.body))
        putExtra(WORKDIR, HOME)
        putExtra(BACKGROUND, background)
        putExtra(LABEL, "Wave Pool: ${script.label}")
    }

    /** Starts Termux's service; the reason when Android or Termux refused. */
    private fun start(intent: Intent): String? = try {
        context.startService(intent) // Wave Pool is in front: Settings or an open chat
        null
    } catch (_: SecurityException) {
        "Wave Pool isn’t allowed to run commands in Termux. Grant the permission first."
    } catch (e: IllegalStateException) {
        "Android didn’t let Wave Pool start Termux: ${e.message}"
    }

    internal companion object {
        const val EXTRA_REQUEST = "app.wavepool.termux.request"
        private const val ACTION = "com.termux.RUN_COMMAND"
        private const val SERVICE = "com.termux.app.RunCommandService"
        private const val PATH = "com.termux.RUN_COMMAND_PATH"
        private const val ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        private const val STDIN = "com.termux.RUN_COMMAND_STDIN"
        private const val WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        private const val BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        private const val LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
        private const val PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
        // Termux's own paths (TermuxConstants.TERMUX_PREFIX_DIR_PATH, TERMUX_HOME_DIR_PATH), not Wave Pool's.
        @android.annotation.SuppressLint("SdCardPath")
        private const val BASH = "/data/data/com.termux/files/usr/bin/bash"

        @android.annotation.SuppressLint("SdCardPath")
        private const val HOME = "/data/data/com.termux/files/home"

        /** Installing Debian, Node.js and OpenCode on a slow connection takes a while. */
        private const val TIMEOUT_MILLIS = 45 * 60_000L

        val pending = ConcurrentHashMap<String, CompletableDeferred<TermuxResult>>()

        /** Reads Termux's result bundle (`TermuxConstants.TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE*`). */
        fun resultOf(intent: Intent): TermuxResult? {
            val bundle = intent.getBundleExtra("result") ?: return null
            val err = bundle.getInt("err", -1) // Activity.RESULT_OK (-1) when Termux itself raised nothing
            val message = bundle.getString("errmsg")
            return TermuxResult(
                exitCode = if (bundle.containsKey("exitCode")) bundle.getInt("exitCode") else null,
                stdout = bundle.getString("stdout").orEmpty(),
                stderr = bundle.getString("stderr").orEmpty(),
                error = if (err != -1) (message?.lines()?.firstOrNull { it.isNotBlank() } ?: "Termux refused the command.") else null,
            )
        }
    }
}

/** Where Termux sends a [TermuxScript]'s result. Not exported: Termux answers through Wave Pool's own PendingIntent. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(AndroidTermuxBridge.EXTRA_REQUEST) ?: return
        val result = AndroidTermuxBridge.resultOf(intent) ?: TermuxResult(null, "", "", "Termux sent no result.")
        AndroidTermuxBridge.pending[id]?.complete(result)
    }
}
