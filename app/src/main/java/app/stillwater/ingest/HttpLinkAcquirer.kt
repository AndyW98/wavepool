package app.stillwater.ingest

import app.stillwater.core.model.MediaLocation
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException

class UnsupportedLinkException(message: String) : IOException(message)

/**
 * Acquirer for [app.stillwater.core.model.Origin.REMOTE_LINK]: downloads the bytes into managed
 * storage. Accepts a direct file URL of any type (video, PDF, anything that isn't a web page) or
 * an HTML page that openly publishes a video (see [LinkResolver]). Also used for explicit
 * "download from peer".
 */
class HttpLinkAcquirer(
    private val client: OkHttpClient,
    private val storage: LibraryStorage,
    private val maxHtmlBytes: Long = WebRequests.MAX_HTML_BYTES,
    private val web: WebRequests = WebRequests(),
) : MediaAcquirer {

    override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired =
        withContext(Dispatchers.IO) {
            var titleHint: String? = null
            var response = get(job.input, job.referer)
            try {
                if (!MediaTypes.looksLikeFile(response.header("Content-Type"), response.request.url.toString())) {
                    val ct = response.header("Content-Type")?.lowercase().orEmpty()
                    if (LinkResolver.isManifestType(ct) || LinkResolver.isManifest(response.request.url.toString())) {
                        throw UnsupportedLinkException("That's a streaming playlist; the link downloader (yt-dlp) is needed to save it.")
                    }
                    if (!ct.contains("html")) {
                        throw UnsupportedLinkException("That link isn't a file (content type: ${ct.ifBlank { "unknown" }}).")
                    }
                    val html = response.peekBody(maxHtmlBytes).string()
                    val page = LinkResolver.parse(response.request.url.toString(), html)
                    titleHint = page.title
                    val mediaUrl = page.mediaUrls.firstOrNull()
                        ?: throw UnsupportedLinkException(
                            if (page.streamUrls.isNotEmpty() || page.embedUrls.isNotEmpty()) {
                                "That page's video is streamed or embedded, and the link downloader couldn't read it."
                            } else {
                                "No downloadable video found on that page. Paste a direct link to a video file instead."
                            },
                        )
                    val pageUrl = response.request.url.toString()
                    response.close()
                    response = get(mediaUrl, pageUrl)
                    if (!MediaTypes.looksLikeVideo(response.header("Content-Type"), response.request.url.toString())) {
                        throw UnsupportedLinkException("The page's video link didn't return a video file.")
                    }
                }

                val finalUrl = response.request.url.toString()
                val mime = response.header("Content-Type")?.substringBefore(';')?.trim()
                val body = response.body
                val total = body.contentLength().takeIf { it > 0 }
                val tmp = storage.tempFile(job.videoId)
                val written = body.byteStream().use { StreamCopy.copy(it, tmp, total, onProgress) }
                if (total != null && written != total) {
                    throw IOException("Download incomplete ($written of $total bytes).")
                }
                val fileNameHint = contentDispositionFileName(response.header("Content-Disposition"))
                val ext = MediaTypes.extensionFor(mime, fileNameHint ?: finalUrl, job.expectedKind)
                val rel = storage.commitTemp(job.videoId, job.folderId, ext)
                Acquired(
                    location = MediaLocation.Managed(rel),
                    sizeBytes = written,
                    mimeType = MediaTypes.mimeToStore(mime, ext),
                    titleHint = titleHint ?: fileNameHint?.let(TitleHeuristics::fromFileName),
                    resolvedUrl = finalUrl.takeIf { it != job.input },
                    fileName = fileNameHint,
                )
            } finally {
                response.close()
            }
        }

    private fun get(url: String, referer: String?): Response {
        val resp = client.newCall(web.request(url, referer).build()).execute()
        if (!resp.isSuccessful) {
            resp.close()
            throw IOException("Server responded ${resp.code} for $url")
        }
        return resp
    }

    private fun contentDispositionFileName(header: String?): String? {
        if (header == null) return null
        Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(header)?.let {
            return java.net.URLDecoder.decode(it.groupValues[1], "UTF-8")
        }
        return Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)
    }
}
