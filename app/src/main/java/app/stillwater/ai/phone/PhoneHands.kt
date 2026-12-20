package app.stillwater.ai.phone

import java.security.MessageDigest

/**
 * #87: the port through which phone control acts, the sibling of [PhoneScreen] (which can only read).
 * [AccessibilityPhoneHands] acts through [PhoneControlService]; tests use fakes. Node acts use accessibility node
 * actions (`ACTION_CLICK`, `ACTION_SET_TEXT`, `ACTION_SCROLL_*`) only: no `dispatchGesture`, so no coordinates and no
 * taps the app hasn't exposed.
 */
interface PhoneHands {
    /**
     * The window in front now, like [PhoneScreen.read]. Nodes of the latest read can be passed to [perform] until the
     * next read.
     */
    suspend fun read(): ScreenRead

    /** Acts on [node] (from the latest [read]). False when the app refused or the node is gone. */
    suspend fun perform(node: ScreenNode, op: NodeOp): Boolean

    /** Back, Home or Recents. False when Android refused. */
    suspend fun global(op: PhoneOp): Boolean

    /** Starts [intent]. */
    suspend fun launch(intent: PhoneIntent): LaunchResult

    /** Apps with a launcher entry, for `phone_open_app`. */
    suspend fun apps(): List<LaunchableApp>
}

/** A node action. */
sealed interface NodeOp {
    data object Click : NodeOp
    data class SetText(val text: String) : NodeOp
    data class Scroll(val forward: Boolean) : NodeOp
}

enum class LaunchResult { STARTED, NO_APP, NOT_CONNECTED, FAILED }

/** An app the owner can open from the launcher. */
data class LaunchableApp(val packageName: String, val label: String)

/**
 * #87: what the model last saw, so an act can tell whether the screen changed since: the package, the window title and
 * one fingerprint per listed node, in outline order. Only SHA-256 fingerprints are kept, never screen text. One per
 * app (the screen is shared by every chat); cleared after every act and by Stop, so each act needs a fresh read.
 */
class PhoneScreenMemory {
    data class Seen(val packageName: String, val window: String, val nodes: List<String>)

    @Volatile var seen: Seen? = null
        private set

    fun remember(snapshot: ScreenSnapshot) {
        seen = Seen(snapshot.packageName, fingerprint(snapshot.windowTitle.orEmpty()), ScreenOutline.build(snapshot).nodes.map(::fingerprint))
    }

    fun forget() { seen = null }

    companion object {
        /** A node as the model saw it, without its bounds (a scroll may move it without changing it). */
        fun fingerprint(node: ScreenNode): String = fingerprint(ScreenOutline.describe(node.copy(bounds = null)))

        fun fingerprint(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    }
}

/** #87: a [PhoneScreen] that remembers what each read returned in [memory], for the act tools' interference check. */
class RememberingPhoneScreen(private val screen: PhoneScreen, private val memory: PhoneScreenMemory) : PhoneScreen {
    override suspend fun read(): ScreenRead = screen.read().also { if (it is ScreenRead.Window) memory.remember(it.snapshot) }
}
