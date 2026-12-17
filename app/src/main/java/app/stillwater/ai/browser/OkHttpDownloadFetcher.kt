package app.stillwater.ai.browser

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * #27: fetches a browser download with OkHttp, as the WebView would: GET with the page's user agent and the sandbox
 * profile's cookies for each URL. Redirects are followed here, at most [MAX_REDIRECTS], so each hop's host is checked
 * before it is requested and gets only its own cookies; HTTPS never redirects to plain HTTP.
 */
class OkHttpDownloadFetcher(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
) : DownloadFetcher {
    override suspend fun fetch(
        request: BrowserDownloadRequest,
        target: File,
        maxBytes: Long,
        checkHost: suspend (host: String) -> String?,
    ): FetchedDownload {
        var url: HttpUrl = web(request.url) ?: throw DownloadRefusedException("Only HTTP and HTTPS downloads are saved.")
        repeat(MAX_REDIRECTS + 1) {
            checkHost(url.host)?.let { throw DownloadRefusedException(it) }
            val call = client.newCall(
                Request.Builder().url(url).get().apply {
                    request.userAgent?.takeIf(String::isNotBlank)?.let { header("User-Agent", it) }
                    request.cookies(url.toString())?.takeIf(String::isNotBlank)?.let { header("Cookie", it) }
                }.build(),
            )
            val job = currentCoroutineContext()[Job]
            val cancel = job?.invokeOnCompletion { call.cancel() }
            try {
                val next = withContext(Dispatchers.IO) {
                    call.execute().use { response ->
                        if (response.isRedirect) {
                            val location = response.header("Location")?.let(url::resolve)
                                ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
                                ?: throw DownloadRefusedException("The site redirected the download somewhere that can't be followed.")
                            if (url.isHttps && !location.isHttps) throw DownloadRefusedException("The download was redirected from HTTPS to plain HTTP, so it wasn't saved.")
                            return@withContext location
                        }
                        if (!response.isSuccessful) throw DownloadRefusedException("The site answered ${response.code}, so nothing was downloaded.")
                        val body = response.body
                        val length = body.contentLength()
                        if (length > maxBytes) throw DownloadRefusedException(tooLarge(maxBytes))
                        var copied = 0L
                        body.byteStream().use { input ->
                            target.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    copied += read
                                    if (copied > maxBytes) throw DownloadRefusedException(tooLarge(maxBytes))
                                    output.write(buffer, 0, read)
                                }
                            }
                        }
                        return@use FetchedDownload(
                            url.toString(), response.header("Content-Disposition"),
                            body.contentType()?.let { "${it.type}/${it.subtype}" }, copied,
                        )
                    }
                }
                when (next) {
                    is FetchedDownload -> return next
                    is HttpUrl -> url = next
                }
            } finally {
                cancel?.dispose()
            }
        }
        throw DownloadRefusedException("The download redirected too many times.")
    }

    private fun web(raw: String): HttpUrl? =
        raw.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

    internal companion object {
        const val MAX_REDIRECTS = 5
        fun tooLarge(maxBytes: Long) =
            "The download is bigger than the sandbox's ${app.stillwater.ai.workspace.SandboxFiles.formatSize(maxBytes)}, so it wasn't saved."
    }
}
