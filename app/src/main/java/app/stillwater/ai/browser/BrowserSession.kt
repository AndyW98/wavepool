package app.stillwater.ai.browser

import android.annotation.SuppressLint
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import app.stillwater.ai.sandbox.SandboxSwitch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** WebView profiles: separate cookies, storage and cache per name. */
interface WebProfiles {
    fun supported(): Boolean
    fun create(name: String)
    fun delete(name: String)
    fun names(): List<String>
}

/** [ProfileStore] needs the main thread and a WebView with `MULTI_PROFILE`: [BrowserSession] checks [supported] first. */
@SuppressLint("RequiresFeature")
class AndroidWebProfiles : WebProfiles {
    override fun supported() = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
    override fun create(name: String) { ProfileStore.getInstance().getOrCreateProfile(name) }
    override fun delete(name: String) { ProfileStore.getInstance().deleteProfile(name) }
    override fun names(): List<String> = ProfileStore.getInstance().allProfileNames
}

/**
 * The sandbox a browser page runs in (#25). Each sandbox has a WebView [profile] of its own (cookies, storage,
 * cache, service workers), kept between sessions and deleted with the sandbox, so sign-ins never cross sandboxes.
 */
data class BrowserSandbox(val id: String, val name: String, val profile: String) {
    companion object {
        internal const val PREFIX = "sandbox-"

        /**
         * The profile of the sandbox [id] created at [createdAt]. The creation time is part of the name so a sandbox
         * made again under the same id (Default after "Delete all AI data") starts with a clean profile, even if
         * the old one couldn't be deleted yet.
         */
        fun profileName(id: String, createdAt: Long) = "$PREFIX$id-$createdAt"
    }
}

/**
 * The sandbox a browser tool call runs for. `AiAgent` puts it in the coroutine context of each browser call;
 * [BrowserActions] refuses a call without one, so a page is never used outside its sandbox.
 */
class BrowserCall(
    val sandbox: BrowserSandbox,
    /**
     * #26: the sandbox's Network now, read again whenever the page wants to go to another host: Off blocks it, "Ask each
     * time" blocks a host the owner hasn't allowed in this session (the model is told to ask with `browser_open`).
     */
    val network: suspend () -> SandboxSwitch,
) : AbstractCoroutineContextElement(BrowserCall) {
    companion object Key : CoroutineContext.Key<BrowserCall>
}

/**
 * The assistant's browser: at most one page at a time, in the WebView profile of the sandbox it was started for
 * ([BrowserSandbox.profile]). Starting the browser for another sandbox ends the running page first. A
 * session starts clean: its profile is deleted when the page ends, so sign-ins never outlast a session or
 * cross sandboxes. Without multi-profile support there is no browser at
 * all (see [supported]): the default profile is shared with the app's other WebViews and is never used.
 * Call from the main thread.
 */
class BrowserSession(
    private val profiles: WebProfiles,
    /** #27: saves a download the running page offered into its sandbox's folder (`BrowserDownloads.start`). */
    private val onDownload: (BrowserSandbox, BrowserDownloadRequest) -> Unit = { _, _ -> },
    private val pageFactory: (profileName: String) -> BrowserPage,
) {
    private val _active = MutableStateFlow<BrowserPage?>(null)
    val active: StateFlow<BrowserPage?> = _active.asStateFlow()
    private val _sandbox = MutableStateFlow<BrowserSandbox?>(null)
    /** The sandbox of the running page; null while no page runs. */
    val sandbox: StateFlow<BrowserSandbox?> = _sandbox.asStateFlow()
    val ownerInControl = MutableStateFlow(false)
    /** Profiles whose deletion failed (still in use while their WebView shut down); retried later. */
    private val pendingDeletes = linkedSetOf<String>()
    private val requests = MutableStateFlow(0L)
    val visibilityRequests = requests.asStateFlow()
    private val visible = MutableStateFlow<Long?>(null)
    /**
     * #26: hosts the owner let the assistant reach in this session, per profile, for a sandbox whose Network is "Ask
     * each time". Cleared when the session ends. Read from the agent's thread, so synchronized.
     */
    private val networkHosts = mutableMapOf<String, MutableSet<String>>()

    fun supported(): Boolean = profiles.supported()

    fun present(request: Long) { if (request == requests.value) visible.value = request }

    fun hide() { visible.value = null }

    fun takeOver() {
        if (!ownerInControl.value && _active.value != null) {
            ownerInControl.value = true
            _active.value?.ownerTookOver()
        }
    }

    fun handBack() { ownerInControl.value = false }

    /** Wait for a visible viewport before an assistant action can touch the WebView. */
    suspend fun reveal(page: BrowserPage): Boolean {
        val request = requests.value + 1
        requests.value = request
        return withTimeoutOrNull(3_000) {
            combine(visible, active) { shown, running ->
                when {
                    running !== page -> false
                    shown == request -> true
                    else -> null
                }
            }.first { it != null }
        } == true
    }

    /** #26: whether the owner allowed the assistant onto [host] in [sandbox]'s current (or next) session. */
    fun networkApproved(sandbox: BrowserSandbox, host: String): Boolean = synchronized(networkHosts) {
        SiteRules.normalizeHost(host)?.let { networkHosts[sandbox.profile]?.contains(it) } == true
    }

    /** #26: the owner allowed the assistant onto [host] for the rest of [sandbox]'s session. */
    fun approveNetwork(sandbox: BrowserSandbox, host: String) {
        val clean = SiteRules.normalizeHost(host) ?: return
        synchronized(networkHosts) { networkHosts.getOrPut(sandbox.profile) { mutableSetOf() } += clean }
    }

    /**
     * #26: ends the running page when its sandbox may no longer use the network ([networkOff] says so for its id),
     * e.g. the owner just switched that sandbox's Network off. `AppContainer` calls it whenever a sandbox changes.
     */
    fun enforceNetwork(networkOff: (sandboxId: String) -> Boolean) {
        val running = _sandbox.value ?: return
        if (_active.value != null && networkOff(running.id)) end()
    }

    /** The running page if it belongs to the sandbox [sandboxId]; never another sandbox's page. */
    fun activeFor(sandboxId: String): BrowserPage? = _active.value?.takeIf { _sandbox.value?.id == sandboxId }

    /**
     * The running page of [sandbox], or a new one in its profile; null when this WebView can't keep profiles
     * apart. A page of another sandbox is ended first: pages never move between sandboxes.
     */
    fun start(sandbox: BrowserSandbox): BrowserPage? {
        _active.value?.let { running ->
            // The same sandbox (perhaps renamed since): keep its page.
            if (_sandbox.value?.profile == sandbox.profile) return running.also { _sandbox.value = sandbox }
        }
        if (!supported()) return null
        if (_active.value != null) end()
        // A new session: hosts allowed for another sandbox without a page never carry over.
        synchronized(networkHosts) { networkHosts.keys.retainAll { it == sandbox.profile } }
        retryDeletes()
        profiles.create(sandbox.profile)
        val page = pageFactory(sandbox.profile)
        return page.also {
            page.onStopped = { if (_active.value === page) end() }
            page.ownerInControl = { ownerInControl.value }
            page.assistantVisible = { visible.value != null && _active.value === page }
            // #27: only while this page runs, into the sandbox it runs in now.
            page.onDownload = { request -> _sandbox.value?.takeIf { _active.value === page }?.let { onDownload(it, request) } }
            _sandbox.value = sandbox
            _active.value = page
        }
    }

    /** The owner opening the browser for [sandbox]: a new session starts at [homePage] with the owner in control. */
    fun startForOwner(sandbox: BrowserSandbox, homePage: String): BrowserPage? {
        val fresh = _active.value == null || _sandbox.value?.profile != sandbox.profile
        val page = start(sandbox) ?: return null
        takeOver()
        if (fresh) page.ownerOpen(homePage)
        return page
    }

    /** Ends the running page and deletes its profile, so the next session in that sandbox starts clean. */
    fun end() {
        hide()
        val page = _active.value
        val profile = _sandbox.value?.profile
        _active.value = null
        _sandbox.value = null
        ownerInControl.value = false
        // #26: the next session asks again for every host.
        if (profile != null) synchronized(networkHosts) { networkHosts.remove(profile) }
        try {
            page?.destroy()
        } finally {
            if (profile != null && profiles.supported()) delete(profile)
            retryDeletes()
        }
    }

    /** Deletes the browser data of the sandbox [sandboxId] (it was deleted), ending its page first. */
    fun forget(sandboxId: String) {
        if (_sandbox.value?.id == sandboxId) end()
        if (!profiles.supported()) return
        val mine = Regex(Regex.escape("${BrowserSandbox.PREFIX}$sandboxId-") + "\\d+")
        profiles.names().filter { mine.matches(it) }.forEach(::delete)
    }

    /** "Delete all AI data": ends the page and deletes every sandbox's browser profile. */
    fun forgetAll() {
        end()
        if (!profiles.supported()) return
        profiles.names().filter(::ours).forEach(::delete)
    }

    /**
     * Deletes profiles nothing uses any more: those of sandboxes that no longer exist (not in [live]), ones whose
     * deletion failed, and the per-session `assistant-` profiles from before #25.
     */
    fun sweepLeftovers(live: Set<String>) {
        if (!profiles.supported()) return
        val running = _sandbox.value?.profile
        profiles.names().filter { ours(it) && it != running && it !in live }.forEach(::delete)
    }

    private fun ours(name: String) = name.startsWith(BrowserSandbox.PREFIX) || name.startsWith(LEGACY_PREFIX)

    private fun retryDeletes() {
        if (pendingDeletes.isEmpty() || !profiles.supported()) return
        val running = _sandbox.value?.profile
        pendingDeletes.toList().filter { it != running }.forEach(::delete)
    }

    private fun delete(name: String) {
        if (runCatching { profiles.delete(name) }.isSuccess) pendingDeletes -= name else pendingDeletes += name
    }

    private companion object {
        /** Before #25 each session had a throwaway profile; any left over are swept. */
        const val LEGACY_PREFIX = "assistant-"
    }
}
