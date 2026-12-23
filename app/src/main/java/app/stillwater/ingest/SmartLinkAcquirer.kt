package app.stillwater.ingest

import app.stillwater.core.model.MediaLocation
import app.stillwater.extract.LinkExtractor
import app.stillwater.extract.Quality
import app.stillwater.extract.UnsupportedLinkByExtractorException
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Acquirer for [app.stillwater.core.model.Origin.REMOTE_LINK]:
 *  - direct file URLs of any type (and peer downloads) → plain HTTP download (fast, exact progress);
 *  - anything else → the site-aware [LinkExtractor] (yt-dlp), with the page's own metadata;
 *  - if the extractor doesn't recognise the page → the built-in og:video / <video> parser.
 */
class SmartLinkAcquirer(
    private val http: HttpLinkAcquirer,
    private val extractor: LinkExtractor?,
    private val client: OkHttpClient,
    private val storage: LibraryStorage,
    private val web: WebRequests = WebRequests(),
) : MediaAcquirer {

    override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
        if (extractor == null || isDirectFile(job.input, job.referer)) return http.acquire(job, onProgress)
        return try {
            viaExtractor(job, extractor, onProgress)
        } catch (e: UnsupportedLinkByExtractorException) {
            http.acquire(job, onProgress)
        }
    }

    private suspend fun viaExtractor(job: AcquireJob, ex: LinkExtractor, onProgress: suspend (Float?) -> Unit): Acquired {
        val info = runCatching { ex.inspect(job.input, job.referer) }.getOrNull()
        val single = info as? app.stillwater.extract.LinkInfo.Single
        var last = -1
        val result = ex.download(job.input, Quality.fromId(job.quality), storage.tempDir(), job.videoId, job.subtitleLangs, job.referer) { p ->
            // Throttle: only report whole-percent changes.
            val pct = p?.let { (it * 100).toInt() } ?: -1
            if (pct != last) { last = pct; onProgress(p) }
        }
        val file = result.video
        // Keep subtitles with the video: subtitles/<videoId>/<lang>.srt
        if (result.subtitles.isNotEmpty()) {
            val dir = storage.subtitleDir(job.videoId).apply { mkdirs() }
            result.subtitles.forEach { (lang, f) ->
                val dest = java.io.File(dir, "$lang.srt")
                if (!f.renameTo(dest)) { f.copyTo(dest, overwrite = true); f.delete() }
            }
        }
        val ext = file.extension.ifBlank { "mp4" }
        if (file != storage.tempFile(job.videoId)) {
            if (!file.renameTo(storage.tempFile(job.videoId))) {
                file.copyTo(storage.tempFile(job.videoId), overwrite = true); file.delete()
            }
        }
        val rel = storage.commitTemp(job.videoId, job.folderId, ext)
        val wroteThumb = single?.thumbnailUrl?.let { fetchThumbnail(it, job.videoId, job.referer ?: info.webpageUrl) } ?: false
        return Acquired(
            location = MediaLocation.Managed(rel),
            sizeBytes = storage.resolve(rel).length(),
            mimeType = MediaTypes.mimeForExtension(ext),
            titleHint = info?.title,
            wroteThumbnail = wroteThumb,
            pageUrl = info?.webpageUrl,
        )
    }

    private suspend fun isDirectFile(url: String, referer: String?): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            // HEAD first; some servers reject it, so fall back to a 1-byte ranged GET.
            val head = client.newCall(web.request(url, referer).head().build()).execute().use { r ->
                if (r.isSuccessful) r.header("Content-Type") else null
            }
            val type = head ?: client.newCall(web.request(url, referer).header("Range", "bytes=0-0").build())
                .execute().use { r -> if (r.isSuccessful) r.header("Content-Type") else null }
            MediaTypes.looksLikeFile(type, url)
        }.getOrDefault(false)
    }

    private suspend fun fetchThumbnail(url: String, videoId: String, referer: String?): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(web.request(url, referer).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("thumbnail ${r.code}")
                storage.thumbnailFile(videoId).outputStream().use { out -> r.body.byteStream().copyTo(out) }
            }
            true
        }.getOrDefault(false)
    }
}
