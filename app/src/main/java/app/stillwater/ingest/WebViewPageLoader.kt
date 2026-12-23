package app.stillwater.ingest

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/**
 * [PageLoader] in a WebView that is never shown. Each load has a WebView profile of its own, deleted afterwards, so the
 * page sees no sign-ins and leaves nothing behind; without multi-profile support nothing is loaded. The page gets no
 * files, permissions, downloads, dialogs or sound, can't move to another page once loaded, and has [timeoutMillis].
 *
 * Needs a phone to check: Robolectric doesn't load pages.
 */
class WebViewPageLoader(
    private val context: Context,
    private val timeoutMillis: Long = 15_000,
) : PageLoader {
    private val oneAtATime = Mutex()

    override suspend fun load(url: String): LoadedPage? = oneAtATime.withLock {
        withContext(Dispatchers.Main) {
            runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false) || return@withContext null
            deleteLeftovers()
            val profile = PROFILE_PREFIX + UUID.randomUUID()
            val view = runCatching { WebView(context) }.getOrNull() ?: return@withContext null
            try {
                WebViewCompat.setProfile(view, profile)
                read(view, url)
            } finally {
                withContext(NonCancellable) {
                    view.stopLoading()
                    view.destroy()
                    // Chromium can hold on to a profile for a moment: then the next load deletes it.
                    delay(PROFILE_RELEASE_MILLIS)
                    deleteLeftovers()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private suspend fun read(view: WebView, url: String): LoadedPage? {
        val media = CopyOnWriteArrayList<LoadedPage.Request>()
        val finished = CompletableDeferred<Boolean>()
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = false
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) WebViewCompat.setAudioMuted(view, true)
        view.setDownloadListener { _, _, _, _, _ -> finished.complete(false) }
        view.webChromeClient = Silent
        view.webViewClient = object : WebViewClient() {
            // Redirects while loading are fine; afterwards the page stays where it is.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val web = request.url.scheme == "https" || request.url.scheme == "http"
                return !web || (request.isForMainFrame && finished.isCompleted)
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val asked = request.url.toString()
                if (media.size < MAX_MEDIA && request.method == "GET" && isMedia(asked) && media.none { it.url == asked }) {
                    media += LoadedPage.Request(asked, request.requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value)
                }
                return null
            }

            override fun onPageFinished(view: WebView, url: String) { finished.complete(true) }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                finished.complete(false)
                return true
            }
        }
        // Lazy pictures load by what would be on the screen.
        view.measure(exactly(WIDTH), exactly(HEIGHT))
        view.layout(0, 0, WIDTH, HEIGHT)
        view.loadUrl(url)
        // A page that never finishes (a long poll, a slow advert) is still read as far as it got.
        val loaded = withTimeoutOrNull(timeoutMillis) { finished.await() }
        if (loaded == false) return null
        finished.complete(true)
        repeat(SCROLLS) {
            view.evaluateJavascript(NUDGE, null)
            delay(SCROLL_MILLIS)
        }
        val result = CompletableDeferred<String?>()
        view.evaluateJavascript(READ) { result.complete(it) }
        val html = withTimeoutOrNull(READ_MILLIS) { result.await() }?.let { quoted ->
            runCatching { (Json.parseToJsonElement(quoted) as JsonPrimitive).content }.getOrNull()
        }
        if (html.isNullOrBlank() && media.isEmpty()) return null
        return LoadedPage(view.url ?: url, html.orEmpty(), media.toList())
    }

    @SuppressLint("RequiresFeature")
    private fun deleteLeftovers() {
        runCatching {
            val store = ProfileStore.getInstance()
            store.allProfileNames.filter { it.startsWith(PROFILE_PREFIX) }.forEach { runCatching { store.deleteProfile(it) } }
        }
    }

    private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

    private object Silent : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) = refuse(result)
        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) = refuse(result)
        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult) = refuse(result)
        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult) = refuse(result)
        private fun refuse(result: JsResult): Boolean { result.cancel(); return true }
    }

    companion object {
        private const val PROFILE_PREFIX = "page-reader-"
        private const val PROFILE_RELEASE_MILLIS = 200L
        private const val WIDTH = 1080
        private const val HEIGHT = 2400
        private const val SCROLLS = 6
        private const val SCROLL_MILLIS = 500L
        private const val READ_MILLIS = 5_000L
        private const val MAX_MEDIA = 100

        /** Starts muted players, so they ask for their stream, and moves down a screen for lazy pictures. */
        private const val NUDGE = "(function(){document.querySelectorAll('video').forEach(function(v){v.muted=true;" +
            "try{var p=v.play();if(p&&p.catch)p.catch(function(){})}catch(e){}});window.scrollBy(0,window.innerHeight)})()"

        /** Writes each picture's address and real size into its element, then returns the page. */
        private val READ = "(function(){document.querySelectorAll('img').forEach(function(i){if(i.naturalWidth>0){" +
            "i.setAttribute('width',i.naturalWidth);i.setAttribute('height',i.naturalHeight);" +
            "if(i.currentSrc)i.setAttribute('src',i.currentSrc)}});" +
            "return document.documentElement.outerHTML.slice(0,${WebRequests.MAX_HTML_BYTES})})()"

        private val mediaPath = Regex("\\.(?:mp4|m4v|webm|mov|mkv|m3u8|mpd)$", RegexOption.IGNORE_CASE)

        /** A video file or stream list by its path; the pieces of a stream (`.ts`, `.m4s`) aren't. */
        internal fun isMedia(url: String): Boolean =
            url.startsWith("http") && mediaPath.containsMatchIn(url.substringBefore('?').substringBefore('#'))
    }
}
