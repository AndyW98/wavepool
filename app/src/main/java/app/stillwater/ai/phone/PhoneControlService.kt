package app.stillwater.ai.phone

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import app.stillwater.MainActivity
import app.stillwater.StillwaterApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** #86: the connected [PhoneControlService], if any. The service is created by Android, so it registers itself here. */
object PhoneControlConnection {
    @Volatile internal var service: PhoneControlService? = null
        private set
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    internal fun attach(service: PhoneControlService) { this.service = service; _connected.value = true }

    internal fun detach(service: PhoneControlService) {
        if (this.service === service) { this.service = null; _connected.value = false }
    }

    /** The kill switch's last step: the service turns itself off in Android's Accessibility settings. */
    fun disable() { service?.disableSelf() }

    /** The service's component, as Android's enabled-services setting lists it. */
    fun component(context: Context) = ComponentName(context, PhoneControlService::class.java)

    /**
     * Whether Android's `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` value ([setting], colon-separated component
     * names) lists [component].
     */
    fun enabledIn(setting: String?, component: ComponentName): Boolean =
        setting.orEmpty().split(':').any { ComponentName.unflattenFromString(it.trim()) == component }
}

/** #86: reads through the connected service; nothing unless [allowed] (AI on and a sandbox grants phone control). */
class AccessibilityPhoneScreen(private val allowed: suspend () -> Boolean) : PhoneScreen {
    override suspend fun read(): ScreenRead {
        val service = PhoneControlConnection.service ?: return ScreenRead.NotConnected
        if (!allowed()) return ScreenRead.NotAllowed
        return withContext(Dispatchers.Default) { service.snapshot() }
    }
}

/**
 * #86: Wave Pool's opt-in accessibility service (`res/xml/phone_control_service.xml`). It asks Android only for window
 * content, with no key-event filtering, gestures or screenshots (#87 acts with node actions and global actions only,
 * so it needs no gestures; never `isAccessibilityTool`). #87's acts go through [AccessibilityPhoneHands], and #88's
 * confirmations show over the app in front ([PhoneConfirmationOverlayHost]). It reacts to no events: the active window is read on demand, when `phone_read_screen` runs
 * ([snapshot]), and only while AI is on and a sandbox grants phone control. While it is connected and granted it
 * shows a persistent notification ([PhoneControl.notification]) whose Stop is the kill switch.
 */
class PhoneControlService : AccessibilityService() {
    private var scope: CoroutineScope? = null
    private var overlay: PhoneConfirmationOverlayHost? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        PhoneControlConnection.attach(this)
        val control = (application as? StillwaterApp)?.container?.phoneControl ?: return
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scope ->
            scope.launch { control.notification.collect(::show) }
            // #88: a phone act's confirmation, over the app in front.
            val overlay = PhoneConfirmationOverlayHost(this).also { this.overlay = it }
            scope.launch { control.pending.collect(overlay::show) }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        stop()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun stop() {
        scope?.cancel()
        scope = null
        overlay?.hide()
        overlay = null
        PhoneControlConnection.detach(this)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** The window in front, copied out of Android's node objects with depth and node caps. */
    internal fun snapshot(handles: MutableMap<ScreenNode, AccessibilityNodeInfo>? = null): ScreenRead {
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return ScreenRead.Locked
        val root = rootInActiveWindow ?: return ScreenRead.NoWindow
        val packageName = root.packageName?.toString() ?: return ScreenRead.NoWindow
        val budget = intArrayOf(MAX_NODES)
        val tree = copy(root, 0, budget, handles)
        return ScreenRead.Window(
            ScreenSnapshot(
                packageName, label(packageName),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) root.paneTitle?.toString() else null, tree,
            ),
        )
    }

    private fun copy(
        node: AccessibilityNodeInfo, depth: Int, budget: IntArray, handles: MutableMap<ScreenNode, AccessibilityNodeInfo>?,
    ): ScreenNode {
        budget[0]--
        val rect = Rect().also(node::getBoundsInScreen)
        val children = if (depth >= MAX_DEPTH) emptyList() else buildList {
            for (i in 0 until node.childCount) {
                if (budget[0] <= 0) break
                val child = node.getChild(i) ?: continue
                add(copy(child, depth + 1, budget, handles))
            }
        }
        val sensitive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && node.isAccessibilityDataSensitive
        val copied = ScreenNode(
            className = node.className?.toString(),
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            hint = node.hintText?.toString(),
            stateDescription = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) node.stateDescription?.toString() else null,
            viewId = node.viewIdResourceName,
            password = node.isPassword,
            sensitive = sensitive,
            inputType = node.inputType,
            editable = node.isEditable,
            checkable = node.isCheckable,
            checked = node.isChecked,
            clickable = node.isClickable,
            longClickable = node.isLongClickable,
            focusable = node.isFocusable,
            scrollable = node.isScrollable,
            enabled = node.isEnabled,
            selected = node.isSelected,
            heading = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && node.isHeading,
            visible = node.isVisibleToUser,
            bounds = ScreenBounds(rect.left, rect.top, rect.right, rect.bottom),
            children = children,
        )
        handles?.put(copied, node)
        return copied
    }

    /** The app's name; null when Android doesn't let Wave Pool see the package (the outline shows the package name). */
    private fun label(packageName: String): String? = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun show(notification: PhoneNotification?) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (notification == null) {
            nm.cancel(NOTIFICATION_ID)
            return
        }
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Phone control", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getBroadcast(
            this, 0, Intent(this, PhoneControlStopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val built = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(notification.title)
            .setContentText(notification.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
        try {
            nm.notify(NOTIFICATION_ID, built)
        } catch (_: SecurityException) {
            // Notifications not allowed: the Settings card and the chat's task card still show the state.
        }
    }

    companion object {
        private const val CHANNEL = "phone_control"
        private const val NOTIFICATION_ID = 0x5048
        private const val MAX_DEPTH = 40
        private const val MAX_NODES = 1_500
    }
}

/** #86: the notification's Stop: every sandbox's phone-control grant goes Off and the service turns itself off. */
class PhoneControlStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val control = (context.applicationContext as? StillwaterApp)?.container?.phoneControl ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                control.stop()
            } finally {
                pending.finish()
            }
        }
    }
}
