package app.stillwater

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

open class StillwaterApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // #172: models are tested in a process of their own, which must not open the databases or start any work.
        if (app.stillwater.ai.optimize.isModelTestProcess(processName())) return
        container = AppContainer(this)
        startBackgroundWork()
    }

    /** Overridden in tests. */
    protected open fun processName(): String? = app.stillwater.ai.optimize.currentProcessName()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (isShortOfMemory(level)) freeIdleModels()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        freeIdleModels()
    }

    private fun freeIdleModels() {
        if (::container.isInitialized) container.localReadAloud.releaseNow()
    }

    /**
     * Everything that runs on its own after start-up. Tests override this (see QuietTestApp) so
     * nothing touches the databases or WorkManager concurrently with the test.
     */
    protected open fun startBackgroundWork() {
        // Copies of peers' PDFs left by a reader that never closed (the process was killed).
        container.appScope.launch(Dispatchers.IO) { runCatching { container.peerViewCache.sweep() } }
        container.peerManager.start()
        // #146: a foreground service while the assistant replies, so leaving the app doesn't stop it.
        app.stillwater.ai.agent.AssistantKeepAlive(
            container.assistantStatus, app.stillwater.ai.agent.AssistantWorkService.Port(this),
        ).start(container.appScope)
        // LAN serving + discovery follow the app's foreground lifecycle.
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.peerNetworking)
        container.appScope.launch { container.localLibrary.resumeUnfinished() }
        container.appScope.launch { runCatching { container.localLibrary.purgeTrash() } }
        container.appScope.launch { runCatching { container.sandboxActivity.pruneOld() } }
        // A recording the last run never finished (killed, crashed, out of battery): rescue it and say so.
        container.appScope.launch {
            val notices = runCatching { container.takeRecorder.recoverUnfinished() }.getOrDefault(emptyList())
            if (notices.isNotEmpty()) kotlinx.coroutines.withContext(Dispatchers.Main) {
                notices.forEach { android.widget.Toast.makeText(this@StillwaterApp, it, android.widget.Toast.LENGTH_LONG).show() }
            }
        }
        if (container.sharingPrefs.background.value) runCatching { app.stillwater.peer.SharingService.start(this) }
        runCatching { app.stillwater.subscriptions.SubscriptionWorker.schedule(this, container.downloadSettings.value.value.wifiOnly) }
        runCatching { app.stillwater.watch.WatchFolderWorker.schedule(this) }
        container.appScope.launch { runCatching { container.watchFolders.scanAll() } }
        // Completes an optimizer switch the last run was stopped in, and carries on with an unfinished run.
        container.appScope.launch { runCatching { container.deviceOptimizer.recover() } }
        // Browser profiles of deleted sandboxes whose deletion failed, and per-session ones from before #25.
        if (container.aiSettings.enabled.value) {
            container.appScope.launch { runCatching { container.sweepBrowserProfiles() } }
        }
        // #26: a sandbox's Network switched off ends its browser session.
        container.appScope.launch { runCatching { container.followBrowserNetwork() } }
        // Unpack the yt-dlp runtime early so the first pasted link previews quickly, and keep it current.
        container.ytDlp.warmUp(container.appScope)
    }
}

/**
 * Whether a trim [level] means memory is wanted back. "UI hidden" only means the app left the screen. The two
 * "running" levels aren't sent from Android 14 on.
 */
@Suppress("DEPRECATION")
internal fun isShortOfMemory(level: Int): Boolean =
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
