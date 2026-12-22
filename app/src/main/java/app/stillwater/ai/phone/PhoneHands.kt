package app.stillwater.ai.phone

import app.stillwater.ai.sandbox.SandboxCall
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext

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
 * #87/#165: what the model last saw in each chat, so an act can tell whether the screen changed since: the package, the
 * window title and one fingerprint per listed node, in outline order. Only SHA-256 fingerprints are kept, never screen
 * text. A chat is checked only against its own read. The phone has one screen, so an act in any chat clears every
 * chat's read ([forgetAll]), as Stop does.
 */
class PhoneScreenMemory {
    data class Seen(val packageName: String, val window: String, val nodes: List<String>, val era: Long)

    private val lock = Any()
    private val reads = HashMap<String?, Seen>()
    private var current = 0L

    /** Changes with every [forgetAll]: a read or a plan from an earlier era is stale. */
    val era: Long get() = synchronized(lock) { current }

    /** The last read of [chatId], or null when it needs a fresh one. */
    fun seen(chatId: String?): Seen? = synchronized(lock) { reads[chatId] }

    /**
     * Keeps [snapshot] as the last read of [chatId]. [era] is the era when that read began: if an act or Stop came
     * while the screen was being read, the read may show the old screen and is dropped.
     */
    fun remember(chatId: String?, snapshot: ScreenSnapshot, era: Long) {
        val seen = Seen(
            snapshot.packageName, fingerprint(snapshot.windowTitle.orEmpty()), ScreenOutline.build(snapshot).nodes.map(::fingerprint), era,
        )
        synchronized(lock) { if (era == current) reads[chatId] = seen else reads.remove(chatId) }
    }

    /** Clears the last read of [chatId] only. */
    fun forget(chatId: String?) { synchronized(lock) { reads.remove(chatId) } }

    /** Clears every chat's read. */
    fun forgetAll() {
        synchronized(lock) {
            current++
            reads.clear()
        }
    }

    companion object {
        /** A node as the model saw it, without its bounds (a scroll may move it without changing it). */
        fun fingerprint(node: ScreenNode): String = fingerprint(ScreenOutline.describe(node.copy(bounds = null)))

        fun fingerprint(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    }
}

/** #165: the chat whose tool call is running, for its own last read; null outside a chat. */
internal suspend fun phoneChatId(): String? = currentCoroutineContext()[SandboxCall]?.chatId

/** #87: a [PhoneScreen] that remembers what each chat's read returned in [memory], for the act tools' interference check. */
class RememberingPhoneScreen(private val screen: PhoneScreen, private val memory: PhoneScreenMemory) : PhoneScreen {
    override suspend fun read(): ScreenRead {
        val era = memory.era
        return screen.read().also { if (it is ScreenRead.Window) memory.remember(phoneChatId(), it.snapshot, era) }
    }
}
