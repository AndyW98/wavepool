package app.stillwater.ai.workspace

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.stillwater.ai.AiSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import kotlin.coroutines.resume

/**
 * What one Python run gets: the [code], a copy of the sandbox's [files] (path → bytes, under the limits in
 * `SandboxLimits`) and every [folders] path, all relative to the sandbox folder.
 */
internal class PythonInput(val code: String, val files: Map<String, ByteArray>, val folders: List<String> = emptyList())

/**
 * What a run left behind: its [output], or an [error] (then nothing is saved). [changed] holds files that are
 * new or different, [deleted] files it was given that are gone, [folders] every folder after the run.
 */
internal class PythonResult(
    val output: String = "",
    val changed: Map<String, ByteArray> = emptyMap(),
    val deleted: List<String> = emptyList(),
    val folders: List<String> = emptyList(),
    val error: String? = null,
)

/** [PythonInput] and [PythonResult] as the page sends them: file contents in base64. */
@Serializable
private data class WireInput(val code: String, val files: Map<String, String>, val folders: List<String>)

@Serializable
private data class WireResult(
    val output: String = "",
    val changed: Map<String, String>? = null,
    val deleted: List<String> = emptyList(),
    val folders: List<String> = emptyList(),
    val error: String? = null,
)

@Serializable
private data class PythonMessage(val done: Int? = null, val request: String? = null)

/**
 * Python's way to the network for one run, from the chat's sandbox (see `AiWorkspace`): every request goes
 * through the sandbox's Network setting at the moment it is made.
 */
internal interface PythonNetwork {
    /** Whether `stillwater_http` is usable at all in this run: the sandbox's Network wasn't Off when it started. */
    val offered: Boolean

    /** Makes [request] if the sandbox allows it now (asking the owner for "Ask each time"), or says why not. */
    suspend fun request(request: SandboxHttpRequest): SandboxHttpResult

    companion object {
        val NONE = object : PythonNetwork {
            override val offered = false
            override suspend fun request(request: SandboxHttpRequest) = SandboxHttpResult(error = "Sandbox network access is off.")
        }
    }
}

internal fun interface PythonRunner {
    suspend fun run(input: PythonInput, network: PythonNetwork): PythonResult
}

/** Python runs in a dedicated web worker with an in-memory filesystem and a private asset origin. */
internal class WebViewPythonRunner(private val context: Context, private val settings: AiSettings) : PythonRunner {
    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun run(input: PythonInput, network: PythonNetwork): PythonResult = withContext(Dispatchers.Main.immediate) {
        if (!settings.enabled.value) return@withContext PythonResult(error = "The assistant is off.")
        val online = network.offered
        val ready = CompletableDeferred<Unit>()
        val web = WebView(context)
        val run = coroutineContext.job
        val watch = launch {
            settings.enabled.first { !it }
            run.cancel(CancellationException("The assistant was turned off"))
        }
        try {
            web.settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun onPageFinished(view: WebView, url: String) {
                    if (url == "$ORIGIN/index.html") ready.complete(Unit)
                }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val url = request.url
                    val path = url.encodedPath?.removePrefix("/") ?: return blocked()
                    if (request.method != "GET" || url.scheme != "https" || url.encodedAuthority != HOST ||
                        url.encodedQuery != null || path !in assets
                    ) return blocked()
                    return try {
                        WebResourceResponse(
                            assets.getValue(path), null, 200, "OK", mapOf(
                                "Content-Security-Policy" to CSP,
                                "X-Content-Type-Options" to "nosniff",
                                "Cache-Control" to "no-store",
                            ), context.assets.open("assistant-sandbox/$path"),
                        )
                    } catch (_: FileNotFoundException) {
                        blocked()
                    }
                }
            }
            web.loadUrl("$ORIGIN/index.html")
            // The time limit doesn't count time spent on network requests, which may wait for the owner's
            // answer on an "Ask each time" card; the page pauses its own timer the same way.
            val began = System.nanoTime()
            var waited = 0L
            fun timedOut() = (System.nanoTime() - began - waited) / 1_000_000 > TIME_LIMIT_MS
            val timeout = PythonResult(error = "Python execution timed out.")
            withTimeoutOrNull(TIME_LIMIT_MS) { ready.await() } ?: return@withContext timeout
            // Files go in and out in chunks rather than as one huge script, and that copying isn't counted either.
            val sending = System.nanoTime()
            web.evaluate("window.stillwaterInputReset()")
            for (chunk in Json.encodeToString(input.toWire()).utf16Chunks(CHUNK_CHARS)) {
                web.evaluate("window.stillwaterInputChunk(${Json.encodeToString(chunk)})")
            }
            waited += System.nanoTime() - sending
            web.evaluate("window.stillwaterRun($online)")
            var done: Int? = null
            while (done == null) {
                if (timedOut()) return@withContext timeout
                delay(125)
                val raw = web.evaluate("JSON.stringify(window.stillwaterMessage)")
                val decoded = Json.decodeFromString<String?>(raw) ?: continue
                val message = Json.decodeFromString<PythonMessage?>(decoded) ?: continue
                done = message.done
                message.request?.let { payload ->
                    val start = System.nanoTime()
                    val reply = networkReply(payload, network)
                    waited += System.nanoTime() - start
                    web.evaluate("window.stillwaterHttpResult(${Json.encodeToString(reply)})")
                }
            }
            val result = StringBuilder(done)
            while (result.length < done) {
                val chunk = Json.decodeFromString<String?>(web.evaluate("window.stillwaterResultChunk(${result.length}, $CHUNK_CHARS)"))
                if (chunk.isNullOrEmpty()) return@withContext PythonResult(error = "Couldn't read Python's result.")
                result.append(chunk)
            }
            runCatching { Json.decodeFromString<WireResult>(result.toString()) }.getOrNull()?.toResult()
                ?: PythonResult(error = "Couldn't read Python's result.")
        } finally {
            watch.cancel()
            web.stopLoading()
            web.destroy()
        }
    }

    private suspend fun networkReply(payload: String, network: PythonNetwork): SandboxHttpResult {
        if (!network.offered) return SandboxHttpResult(error = "Sandbox network access is off.")
        val request = payload.takeIf { it.toByteArray().size <= 64 * 1024 }
            ?.let { runCatching { Json.decodeFromString<SandboxHttpRequest>(it) }.getOrNull() }
            ?: return SandboxHttpResult(error = "Invalid HTTP request or request exceeds 64 KiB.")
        return network.request(request)
    }

    private suspend fun WebView.evaluate(source: String): String = suspendCancellableCoroutine { result ->
        evaluateJavascript(source) { if (result.isActive) result.resume(it ?: "null") }
    }

    private fun blocked() = WebResourceResponse(
        "text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()),
    )

    private companion object {
        /** UTF-16 characters per chunk moved between the app and the page. */
        const val CHUNK_CHARS = 512 * 1024
        const val TIME_LIMIT_MS = 22_000L
        const val HOST = "stillwater-python.invalid"
        const val ORIGIN = "https://$HOST"
        const val CSP = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'"
        val assets = mapOf(
            "index.html" to "text/html", "control.js" to "text/javascript", "worker.mjs" to "text/javascript",
            "runtime/pyodide.mjs" to "text/javascript", "runtime/pyodide.asm.mjs" to "text/javascript",
            "runtime/pyodide.asm.wasm" to "application/wasm", "runtime/python_stdlib.zip" to "application/zip",
            "runtime/pyodide-lock.json" to "application/json",
        )
    }
}

private val base64 = java.util.Base64.getEncoder()
private val unbase64 = java.util.Base64.getDecoder()

private fun PythonInput.toWire() = WireInput(code, files.mapValues { base64.encodeToString(it.value) }, folders)

private fun WireResult.toResult(): PythonResult? {
    if (error != null) return PythonResult(output = output, error = error)
    val files = changed ?: return PythonResult(output = output, error = "Python did not return the sandbox's files.")
    val decoded = try {
        files.mapValues { unbase64.decode(it.value) }
    } catch (_: IllegalArgumentException) {
        return null
    }
    return PythonResult(output, decoded, deleted, folders)
}

/** [this] in pieces of at most [size] characters, never splitting a surrogate pair. */
internal fun String.utf16Chunks(size: Int): List<String> {
    require(size >= 2)
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < length) {
        var end = minOf(length, start + size)
        if (end < length && this[end - 1].isHighSurrogate()) end--
        chunks += substring(start, end)
        start = end
    }
    return chunks
}
