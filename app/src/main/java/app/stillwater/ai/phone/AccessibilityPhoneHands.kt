package app.stillwater.ai.phone

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.stillwater.StillwaterApp
import app.stillwater.ui.ai.PhoneConfirmationOverlay
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.IdentityHashMap

/**
 * #87: acts through the connected [PhoneControlService], only while [allowed] (AI on and a sandbox grants phone
 * control). Node acts use the node objects of the latest [read] only, and only accessibility node actions; a node
 * from an older read, or one in another app's window, is never acted on.
 */
class AccessibilityPhoneHands(private val allowed: suspend () -> Boolean) : PhoneHands {
    @Volatile private var handles: Map<ScreenNode, AccessibilityNodeInfo> = emptyMap()
    @Volatile private var readPackage: String? = null

    override suspend fun read(): ScreenRead {
        handles = emptyMap()
        readPackage = null
        val service = PhoneControlConnection.service ?: return ScreenRead.NotConnected
        if (!allowed()) return ScreenRead.NotAllowed
        return withContext(Dispatchers.Default) {
            val map = IdentityHashMap<ScreenNode, AccessibilityNodeInfo>()
            service.snapshot(map).also {
                if (it is ScreenRead.Window) { handles = map; readPackage = it.snapshot.packageName }
            }
        }
    }

    override suspend fun perform(node: ScreenNode, op: NodeOp): Boolean {
        PhoneControlConnection.service ?: return false
        if (!allowed()) return false
        val info = handles[node] ?: return false
        if (info.packageName?.toString() != readPackage) return false
        return withContext(Dispatchers.Default) {
            when (op) {
                NodeOp.Click -> clickable(info)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                is NodeOp.SetText -> info.isEditable && info.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, op.text) },
                )
                is NodeOp.Scroll -> info.performAction(
                    if (op.forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                )
            }
        }.also { handles = emptyMap() }
    }

    /** The node itself if clickable, else its nearest clickable parent in the same app (a row whose text is a child). */
    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        repeat(MAX_PARENT_STEPS) {
            val here = current ?: return null
            if (here.packageName?.toString() != readPackage) return null
            if (here.isClickable && here.isEnabled) return here
            current = here.parent
        }
        return null
    }

    override suspend fun global(op: PhoneOp): Boolean {
        val service = PhoneControlConnection.service ?: return false
        if (!allowed()) return false
        val action = when (op) {
            PhoneOp.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            PhoneOp.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            PhoneOp.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            else -> return false
        }
        return withContext(Dispatchers.Main) { service.performGlobalAction(action) }
    }

    override suspend fun launch(intent: PhoneIntent): LaunchResult {
        val service = PhoneControlConnection.service ?: return LaunchResult.NOT_CONNECTED
        if (!allowed()) return LaunchResult.NOT_CONNECTED
        val android = when (intent) {
            is PhoneIntent.Launch -> service.packageManager.getLaunchIntentForPackage(intent.packageName) ?: return LaunchResult.NO_APP
            is PhoneIntent.Web -> Intent(Intent.ACTION_VIEW, Uri.parse(intent.url)).addCategory(Intent.CATEGORY_BROWSABLE)
            is PhoneIntent.Dial -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", intent.number, null))
            is PhoneIntent.Compose -> Intent(Intent.ACTION_SENDTO, Uri.parse(intent.uri))
            is PhoneIntent.Store -> Intent(Intent.ACTION_VIEW, Uri.parse(intent.uri))
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return withContext(Dispatchers.Main) {
            try {
                service.startActivity(android)
                LaunchResult.STARTED
            } catch (_: ActivityNotFoundException) {
                LaunchResult.NO_APP
            } catch (_: SecurityException) {
                LaunchResult.FAILED
            }
        }
    }

    override suspend fun apps(): List<LaunchableApp> {
        val service = PhoneControlConnection.service ?: return emptyList()
        if (!allowed()) return emptyList()
        return withContext(Dispatchers.Default) {
            val pm = service.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(launcher, 0)
                .map { LaunchableApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
                .distinctBy { it.packageName }
        }
    }

    private companion object {
        const val MAX_PARENT_STEPS = 6
    }
}

/**
 * #88: shows a pending phone confirmation over the app in front, as an accessibility overlay
 * (`TYPE_ACCESSIBILITY_OVERLAY`, which needs no extra permission). It is Wave Pool's own window: the app in front can't
 * draw into it, and the act tools never act on Wave Pool's windows. Not shown while Wave Pool itself is in front: the
 * chat's card asks there.
 */
internal class PhoneConfirmationOverlayHost(private val service: PhoneControlService) {
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null

    fun show(pending: PendingPhoneConfirmation?) {
        hide()
        if (pending == null) return
        if (service.rootInActiveWindow?.packageName?.toString() == service.packageName) return
        val wm = service.getSystemService(WindowManager::class.java) ?: return
        val themeStore = (service.application as? StillwaterApp)?.container?.themeStore
        val owner = OverlayOwner().also { this.owner = it }
        val compose = ComposeView(service).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            // Refuse touches that pass through another app's overlay (tapjacking).
            filterTouchesWhenObscured = true
            setContent {
                val palette = themeStore?.palette?.collectAsStateWithLifecycle()?.value
                if (palette != null) StillwaterTheme(palette) { PhoneConfirmationOverlay(pending.confirmation) { pending.answer.complete(it) } }
                else StillwaterTheme { PhoneConfirmationOverlay(pending.confirmation) { pending.answer.complete(it) } }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM }
        try {
            wm.addView(compose, params)
            view = compose
            owner.resume()
        } catch (_: RuntimeException) {
            // The overlay couldn't be shown: the chat's card still asks.
            owner.destroy()
            this.owner = null
        }
    }

    fun hide() {
        view?.let { v ->
            v.visibility = View.GONE
            runCatching { service.getSystemService(WindowManager::class.java)?.removeView(v) }
        }
        view = null
        owner?.destroy()
        owner = null
    }

    /** A lifecycle and saved-state owner for a Compose view outside an activity. */
    private class OverlayOwner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this).also { it.performRestore(null) }
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

        fun resume() { registry.currentState = Lifecycle.State.RESUMED }
        fun destroy() { if (registry.currentState != Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.DESTROYED }
    }
}
