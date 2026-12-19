package app.stillwater.ai.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerWebSettings
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.stillwater.ai.data.AiTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * The assistant's page: a WebView in its own [profileName] (create the profile first). [view] is
 * built on a [MutableContextWrapper] so the UI can swap in the activity while it shows the page.
 */
internal const val STOPPED = "The browser stopped — start a new browser session"
internal const val SCRIPT_TIMEOUT = "The page stopped responding — try again or reload it"

/**
 * Waits for a script's answer ("null" when there is none). A dead renderer never answers, so this
 * gives up after [timeoutMs] rather than hang, and reports a stopped page as such.
 */
internal suspend fun awaitScript(timeoutMs: Long = 10_000, stopped: () -> Boolean, call: (done: (String?) -> Unit) -> Unit): String {
    check(!stopped()) { STOPPED }
    val answer = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { result -> call { if (result.isActive) result.resume(it ?: "null") } }
    }
    check(!stopped()) { STOPPED }
    return answer ?: throw IllegalStateException(SCRIPT_TIMEOUT)
}

class WebViewBrowserPage(context: Context, private val profileName: String) : BrowserPage {
    private val appContext = context.applicationContext
    private val viewContext = MutableContextWrapper(appContext)
    val view: WebView = WebView(viewContext)
    var chooseFile: ((Intent, ValueCallback<Array<Uri>>) -> Unit)? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainThread = Handler(Looper.getMainLooper())
    private val tracker = PageTracker()
    override val state: StateFlow<PageState?> = tracker.state
    override var navigationGate: suspend (host: String) -> AiTier = { AiTier.NEVER }
    override var onStopped: () -> Unit = {}
    @Volatile override var ownerInControl: () -> Boolean = { false }
    @Volatile override var assistantVisible: () -> Boolean = { false }
    override var onDownload: (BrowserDownloadRequest) -> Unit = {}
    /** This profile's cookies, for #27 downloads (read from the download's thread for each redirect). */
    private var cookies: android.webkit.CookieManager? = null
    private val serviceWorkerSettings: ServiceWorkerWebSettings

    private val assets = context.applicationContext.assets
    private val pageScript by lazy { assets.open("assistant-browser/page.js").use { it.readBytes().decodeToString() } }
    private val readabilityScript by lazy { assets.open("assistant-browser/Readability.js").use { it.readBytes().decodeToString() } }

    private val started = MutableStateFlow(0)
    private val finished = MutableStateFlow(0)
    /** The host this page has been allowed onto; leaving it asks [navigationGate]. Read off the main thread too. */
    @Volatile private var allowedHost: String? = null
    /** The URL a gate check is running for, so the hooks below don't ask twice. */
    @Volatile private var gating: String? = null
    private var download: String? = null
    private var notice: String? = null
    @Volatile private var stopped = false
    /** Last main-frame load error, for debug-mode Browser details. */
    private var lastError: String? = null

    init {
        // Never fall back to the shared cookie store. setProfile must come before anything else touches the view.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            WebViewCompat.setProfile(view, profileName)
            val profile = WebViewCompat.getProfile(view)
            cookies = profile.cookieManager
            cookies?.setAcceptThirdPartyCookies(view, false)
            serviceWorkerSettings = profile.serviceWorkerController.serviceWorkerWebSettings
            serviceWorkerSettings.blockNetworkLoads = false
        } else {
            view.destroy()
            throw IllegalStateException("Browser use needs a newer Android System WebView")
        }
        configure()
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun configure() {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            // window.open loads in this view.
            setSupportMultipleWindows(false)
        }
        view.setOnTouchListener { _, _ -> !ownerInControl() }
        view.setOnKeyListener { _, _, _ -> !ownerInControl() }
        view.setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            download = url
            // #27: the file goes into this sandbox's folder (BrowserDownloads), never the library.
            val jar = cookies
            onDownload(
                BrowserDownloadRequest(
                    url, userAgent, contentDisposition, mimeType, contentLength,
                    byOwner = ownerInControl(), pageHost = allowedHost,
                    cookies = { target -> runCatching { jar?.getCookie(target) }.getOrNull() },
                ),
            )
            tracker.navigationFinished()
            finished.value++
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
                callback.invoke(origin, false, false)
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                val chooser = chooseFile
                val intent = if (ownerInControl() && chooser != null) runCatching { params.createIntent() }.getOrNull() else null
                if (intent == null || chooser == null) callback.onReceiveValue(null) else chooser(intent, callback)
                return true
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val url = request.url.toString()
                return when (val next = navigation(request, url)) {
                    Navigation.Allow -> false
                    Navigation.Block -> true
                    Navigation.OwnerRequired -> { reportOwnerRequired(); true }
                    is Navigation.Gate -> { gateThenLoad(next.host, url); true }
                }
            }

            // The URL callback skips POST, and this callback only sees the first request in a
            // redirect chain. Keep assistant main-frame requests read-only at the network boundary:
            // even a same-site POST could preserve its method and body across a redirect.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!request.isForMainFrame) return null
                val url = request.url.toString()
                val owner = ownerInControl()
                when (val next = navigation(request, url, owner)) {
                    Navigation.Allow -> {
                        if (owner) tracker.ownerRequestStarted()
                        return null
                    }
                    Navigation.Block -> Unit
                    Navigation.OwnerRequired -> mainThread.post { reportOwnerRequired() }
                    is Navigation.Gate -> mainThread.post { gateThenLoad(next.host, url) }
                }
                return WebResourceResponse("text/plain", "UTF-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                val owner = tracker.ownerDriving(ownerInControl())
                started.value++
                tracker.started(url, owner)
                when (val next = PageModel.navigation(url, allowedHost, owner)) {
                    Navigation.Allow -> if (owner) allowedHost = SiteRules.normalizeHost(url)
                    Navigation.Block, Navigation.OwnerRequired -> view.stopLoading()
                    // Last backstop: never replay a request of unknown method.
                    is Navigation.Gate -> {
                        view.stopLoading()
                        finished.value++
                    }
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    lastError = "${error.errorCode} ${error.description} (${request.url})"
                    tracker.navigationFinished()
                    finished.value++
                }
            }

            // A document (or same-document history entry) committed: its host is what approvals check.
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = tracker.committed(url)

            override fun onPageCommitVisible(view: WebView, url: String) = tracker.committed(url)

            override fun onPageFinished(view: WebView, url: String) {
                finished.value++
                tracker.navigationFinished()
                scope.launch { runCatching { snapshot(seenByAssistant = false) } }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                stopped = true
                tracker.stop()
                finished.value++
                // The view must be destroyed; the session does that when it ends.
                mainThread.post { onStopped() }
                return true
            }
        }
    }

    private fun navigation(request: WebResourceRequest, url: String, owner: Boolean = ownerInControl()): Navigation {
        val ownerRequest = owner || (request.isRedirect && tracker.ownerDriving(false))
        if (!ownerRequest && !assistantVisible()) return Navigation.Block
        return PageModel.navigation(url, allowedHost, ownerRequest, request.method)
    }

    private fun reportOwnerRequired() {
        notice = PageModel.NEEDS_OWNER
        finished.value++
    }

    /** Asks the gate, then loads the approved GET. */
    private fun gateThenLoad(host: String, url: String) {
        if (gating != null || !assistantVisible() || ownerInControl()) return
        gating = url
        scope.launch {
            try {
                val tier = try {
                    navigationGate(host)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    AiTier.NEVER
                }
                if (!assistantVisible() || ownerInControl() || gating != url) return@launch
                notice = PageModel.navigationNotice(url, host, tier)
                if (notice == null) {
                    allowedHost = host
                    view.loadUrl(url)
                } else {
                    finished.value++  // wake whoever waits for this load
                }
            } finally {
                gating = null
            }
        }
    }

    fun attachActivity(activity: Activity) { viewContext.baseContext = activity }

    fun detachActivity() { viewContext.baseContext = appContext }

    override fun ownerTookOver() {
        tracker.invalidateElements()
        if (!stopped) view.requestFocus()
    }

    override fun ownerOpen(url: String) {
        if (!stopped && ownerInControl() && PageModel.navigation(url, null, ownerInControl = true) == Navigation.Allow) {
            download = null
            view.loadUrl(url)
        }
    }

    fun ownerNavigate(direction: String) {
        if (stopped || !ownerInControl()) return
        download = null
        when (direction) {
            "back" -> view.goBack()
            "forward" -> view.goForward()
            "reload" -> view.reload()
        }
    }

    fun ownerStop() {
        if (stopped) return
        gating = null
        view.stopLoading()
        tracker.navigationFinished()
        finished.value++
    }

    override suspend fun open(url: String): PageState = onMain {
        val host = (PageModel.navigation(url, null) as? Navigation.Gate)?.host
            ?: throw IllegalArgumentException("Only http and https pages can be opened")
        tracker.assistantActing()
        allowedHost = host
        load(expectNavigation = true) { view.loadUrl(url) }
    }

    override suspend fun navigate(direction: String): PageState = onMain {
        tracker.assistantActing()
        when (direction) {
            "reload" -> load(expectNavigation = true) { view.reload() }
            "back", "forward" -> {
                val list = view.copyBackForwardList()
                val index = list.currentIndex + if (direction == "back") -1 else 1
                if (index !in 0 until list.size) return@onMain snapshot()
                val url = list.getItemAtIndex(index).url
                val host = SiteRules.normalizeHost(url) ?: return@onMain snapshot()
                if (host != allowedHost) {
                    val refusal = PageModel.navigationNotice(url, host, navigationGate(host))
                    if (refusal != null) return@onMain snapshot().copy(notice = refusal)
                    check(assistantVisible() && !ownerInControl()) { PageModel.PAGE_CHANGED }
                    allowedHost = host
                }
                load(expectNavigation = true) { if (direction == "back") view.goBack() else view.goForward() }
            }
            else -> throw IllegalArgumentException("direction must be back, forward or reload")
        }
    }

    override fun currentHost(): String? = tracker.currentHost

    /** Debug-mode Browser details: what this WebView reports about itself. Main thread. */
    fun diagnostics(): BrowserDiagnostics = BrowserDiagnostics(
        webViewPackage = WebViewCompat.getCurrentWebViewPackage(appContext)?.let { "${it.packageName} ${it.versionName}" },
        multiProfile = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
        profile = profileName,
        widthPx = view.width,
        heightPx = view.height,
        attached = view.isAttachedToWindow,
        shown = view.isShown,
        hardwareAccelerated = view.isHardwareAccelerated,
        url = if (stopped) null else view.url,
        progress = if (stopped) 0 else view.progress,
        committedUrl = tracker.committedUrl,
        pageReady = tracker.state.value?.ready == true,
        ownerInControl = ownerInControl(),
        lastError = if (stopped) "The browser stopped" else lastError,
    )

    override fun currentDocument(): String? = tracker.documentKey.takeIf { tracker.state.value?.ready == true }

    override suspend fun elements(): PageState = onMain {
        tracker.assistantActing()
        snapshot()
    }

    override suspend fun readText(find: String?): String = onMain {
        tracker.requireReady()
        val read = tracker.token()
        val raw = view.evaluate(
            "(function () { var guard = (" + script("verify") + ");" +
                " if (guard !== 'ok') return {status: guard};\n" +
                readabilityScript + "\n;var doc = document.cloneNode(true);" +
                " doc.querySelectorAll('[contenteditable],input,select,textarea,script,style').forEach(function (el) { el.remove(); });" +
                " try { var a = new Readability(doc.cloneNode(true)).parse();" +
                " if (a && a.textContent && a.textContent.trim()) return {status: 'ok', text: (a.title ? a.title + '\\n\\n' : '') + a.textContent}; } catch (e) {}" +
                " return {status: 'ok', text: doc.body ? doc.body.innerText || doc.body.textContent : ''}; })()",
        )
        check(read == tracker.token()) { PageModel.PAGE_CHANGED }
        val result = json.decodeFromString<Reading>(raw)
        checkAction(result.status)
        val text = result.text
            .replace(Regex("[ \t\u00a0]+"), " ").replace(Regex("""\s*\n\s*\n\s*"""), "\n\n").trim()
        PageModel.excerpt(text, find)
    }

    override suspend fun click(id: Int): PageState = act(id, "click", id)

    override suspend fun type(id: Int, text: String, submit: Boolean): PageState = act(id, "type", id, text, submit)

    override suspend fun scroll(up: Boolean): PageState = onMain {
        tracker.requireReady()
        tracker.assistantActing()
        checkAction(json.decodeFromString<String>(view.evaluate(script("scroll", if (up) -1 else 1))))
        delay(SETTLE_MS)
        snapshot()
    }

    override suspend fun screenshot(): ByteArray? {
        val full = onMain {
            tracker.requireReady()
            val read = tracker.token()
            checkAction(json.decodeFromString<String>(view.evaluate(script("verify"))))
            check(read == tracker.token() && assistantVisible() && !ownerInControl()) { PageModel.PAGE_CHANGED }
            if (view.width == 0 || view.height == 0) return@onMain null
            createBitmap(view.width, view.height).also { view.draw(Canvas(it)) }
        } ?: return null
        return withContext(Dispatchers.Default) { jpeg(full) }
    }

    @androidx.annotation.WorkerThread
    private fun jpeg(full: Bitmap): ByteArray {
        val scale = minOf(1f, MAX_SHOT_PX.toFloat() / maxOf(full.width, full.height))
        val shot = if (scale < 1f) full.scale((full.width * scale).toInt(), (full.height * scale).toInt()) else full
        ByteArrayOutputStream().use { out ->
            shot.compress(Bitmap.CompressFormat.JPEG, 70, out)
            if (shot !== full) shot.recycle()
            full.recycle()
            return out.toByteArray()
        }
    }

    override fun destroy() {
        stopped = true
        scope.cancel()
        tracker.stop()
        // Workers can outlive a page until Chromium finishes deleting its profile.
        serviceWorkerSettings.blockNetworkLoads = true
        view.settings.blockNetworkLoads = true
        view.stopLoading()
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        detachActivity()
    }

    /** `page.js` called with its arguments, in one script: a fresh closure each time. */
    private fun script(op: String, id: Int = 0, text: String = "", submit: Boolean = false) =
        "$pageScript\n(${Json.encodeToString(op)}, $id, ${Json.encodeToString(text)}, $submit, " +
            "${Json.encodeToString(tracker.currentHost)}, ${Json.encodeToString(tracker.documentKey)})"

    private suspend fun act(id: Int, op: String, target: Int, text: String = "", submit: Boolean = false): PageState = onMain {
        PageModel.actionTarget(tracker.state.value?.elements.orEmpty(), id)
        tracker.assistantActing()
        load(expectNavigation = false) {
            val answer = view.evaluate(script(op, target, text, submit))
            val outcome = runCatching { Json.decodeFromString<String>(answer) }.getOrDefault("stale")
            checkAction(outcome)
        }
    }

    private fun checkAction(outcome: String) {
        when (outcome) {
            "ok" -> Unit
            "owner" -> throw IllegalStateException(PageModel.NEEDS_OWNER)
            "robot" -> throw IllegalStateException(PageModel.ROBOT_CHECK)
            else -> throw StaleElementException()
        }
    }

    /** Runs [action], waits for the navigation it starts (if any), then reads the page. */
    private suspend fun load(expectNavigation: Boolean, action: suspend () -> Unit): PageState {
        download = null
        notice = null
        val startedBefore = started.value
        val finishedBefore = finished.value
        action()
        delay(SETTLE_MS)
        if (expectNavigation || started.value > startedBefore || gating != null) {
            withTimeoutOrNull(LOAD_TIMEOUT_MS) { finished.first { it > finishedBefore } }
        }
        check(!stopped) { STOPPED }
        return snapshot().copy(notice = notice, download = download)
    }

    /** Reads the page; a read that a navigation overtook gives the pending state instead. */
    private suspend fun snapshot(seenByAssistant: Boolean = true): PageState {
        val token = tracker.token()
        val answer = view.evaluate(script(if (seenByAssistant) "snapshot" else "signals"))
        val s = runCatching { json.decodeFromString<Snapshot>(answer) }.getOrNull()
            ?: return tracker.state.value?.copy(ready = false, elements = emptyList()) ?: throw IllegalStateException(PageModel.PAGE_CHANGED)
        val read = PageModel.pageState(tracker.committedUrl ?: view.url.orEmpty(), view.title.orEmpty(), s.frames, s.elements, download)
        return tracker.accept(token, read, seenByAssistant) ?: throw IllegalStateException(STOPPED)
    }

    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        check(!stopped) { STOPPED }
        check(assistantVisible() && !ownerInControl()) { PageModel.PAGE_CHANGED }
        block()
    }

    private suspend fun WebView.evaluate(source: String): String =
        awaitScript(stopped = { stopped }) { done -> evaluateJavascript(source) { done(it) } }

    @Serializable
    private data class Reading(val status: String, val text: String = "")

    @Serializable
    private data class Snapshot(
        val frames: List<String> = emptyList(),
        val elements: List<PageElement> = emptyList(),
    )

    private companion object {
        const val SETTLE_MS = 500L
        const val LOAD_TIMEOUT_MS = 20_000L
        const val MAX_SHOT_PX = 1280
        val json = Json { ignoreUnknownKeys = true }
    }
}
