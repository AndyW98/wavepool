package app.stillwater.ai.browser

import app.stillwater.ai.data.AiTier
import kotlinx.coroutines.flow.StateFlow

/** One page the assistant drives. Every call runs on the main thread. */
interface BrowserPage {
    val state: StateFlow<PageState?>

    /** Asked before the page leaves for another host; Ask and Never block the navigation. Fails closed until set. */
    var navigationGate: suspend (host: String) -> AiTier

    /** Called (on the main thread) when the page can't be used any more, e.g. its renderer died. */
    var onStopped: () -> Unit

    /** Whether the owner has taken over; read from any thread. While true no navigation is gated. */
    var ownerInControl: () -> Boolean

    /** Whether assistant navigation is currently visible. The owner may browse in Take over. */
    var assistantVisible: () -> Boolean
        get() = { true }
        set(_) = Unit

    /**
     * #27: called (on the main thread) when the page offers a download; [BrowserSession] saves it into the page's sandbox
     * folder. Ignored until set.
     */
    var onDownload: (BrowserDownloadRequest) -> Unit
        get() = {}
        set(_) = Unit

    fun ownerTookOver() = Unit

    /** Loads [url] for the owner (no gate) while they're in control; ignored otherwise. */
    fun ownerOpen(url: String) = Unit

    /** Host of the committed document, from the WebView (any thread); null before the first page. */
    fun currentHost(): String?
    fun currentDocument(): String? = null

    /** Reads the page again: the numbered elements of the document now showing. */
    suspend fun elements(): PageState

    /** @throws IllegalArgumentException for anything but http(s). */
    suspend fun open(url: String): PageState
    /** back | forward | reload */
    suspend fun navigate(direction: String): PageState
    /** readText, scroll and screenshot need a page read since its last navigation (else "The page changed…"). */
    suspend fun readText(find: String?): String
    /** @throws StaleElementException when [id] isn't in the current elements. */
    suspend fun click(id: Int): PageState
    /** @throws StaleElementException when [id] isn't in the current elements. */
    suspend fun type(id: Int, text: String, submit: Boolean): PageState
    suspend fun scroll(up: Boolean): PageState
    /** A JPEG of the viewport, or null when there's nothing to show. */
    suspend fun screenshot(): ByteArray?
    fun destroy()
}
