package app.stillwater.ai.phone

/**
 * #86: the phone's screen as Wave Pool's accessibility service sees it. The one port between the phone-control logic
 * and Android, like `BrowserPage` for the browser: [AccessibilityPhoneScreen] reads through [PhoneControlService];
 * tests use fakes. #87's actions (tap, type, scroll) belong on a sibling port next to this one, never here: reading
 * must stay possible without any way to act.
 */
fun interface PhoneScreen {
    /** The window in front now, or why it can't be read. Never throws for an unreadable app. */
    suspend fun read(): ScreenRead
}

/** What one read of the screen found. */
sealed interface ScreenRead {
    /** The active window. [ScreenSnapshot.root] is null when the app exposes no accessibility tree. */
    data class Window(val snapshot: ScreenSnapshot) : ScreenRead

    /** Wave Pool's accessibility service isn't turned on in Android's settings (or isn't connected yet). */
    data object NotConnected : ScreenRead

    /** The service is on, but AI is off or no sandbox grants phone control, so it reads nothing. */
    data object NotAllowed : ScreenRead

    /** No app window is available to read (e.g. the screen is off or changing). */
    data object NoWindow : ScreenRead

    /** The phone is locked: nothing on the lock screen is read. */
    data object Locked : ScreenRead
}

/** The window in front: its app and its node tree, already copied out of Android's objects. */
data class ScreenSnapshot(
    val packageName: String,
    /** The app's name from the package manager; null when Android doesn't say (the package name is shown instead). */
    val appLabel: String? = null,
    /** The window's or pane's title, if it has one. Screen content: never logged. */
    val windowTitle: String? = null,
    val root: ScreenNode? = null,
)

/** A node's bounds in screen pixels. */
data class ScreenBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val empty: Boolean get() = right <= left || bottom <= top
}

/**
 * One node of the active window's accessibility tree, copied out of `AccessibilityNodeInfo` so the outline can be
 * built (and tested) without Android. Fields mirror the platform's; [sensitive] is
 * `AccessibilityNodeInfo.isAccessibilityDataSensitive` (Android 14+, false before).
 */
data class ScreenNode(
    val className: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val hint: String? = null,
    val stateDescription: String? = null,
    /** The view's resource name, e.g. `com.example:id/username`. */
    val viewId: String? = null,
    val password: Boolean = false,
    val sensitive: Boolean = false,
    /** `android.text.InputType` bits of an editable field; 0 when unknown. */
    val inputType: Int = 0,
    val editable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val focusable: Boolean = false,
    val scrollable: Boolean = false,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val heading: Boolean = false,
    val visible: Boolean = true,
    val bounds: ScreenBounds? = null,
    val children: List<ScreenNode> = emptyList(),
)
