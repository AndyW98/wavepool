package app.stillwater.ingest

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.FileKinds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream

internal object StreamCopy {
    /** Copies [input] into [dest], reporting fractional progress when [totalBytes] is known. */
    suspend fun copy(
        input: InputStream,
        dest: File,
        totalBytes: Long?,
        onProgress: suspend (Float?) -> Unit,
    ): Long {
        var written = 0L
        var lastReported = -1
        val buf = ByteArray(256 * 1024)
        dest.outputStream().use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                written += n
                if (totalBytes != null && totalBytes > 0) {
                    val pct = (written * 100 / totalBytes).toInt()
                    if (pct != lastReported) {
                        lastReported = pct
                        onProgress((written.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
            }
        }
        return written
    }
}

internal object MediaTypes {
    private val extByMime = mapOf(
        "video/mp4" to "mp4", "video/webm" to "webm", "video/x-matroska" to "mkv",
        "video/quicktime" to "mov", "video/3gpp" to "3gp", "video/mp2t" to "ts",
        "video/x-msvideo" to "avi", "video/mpeg" to "mpg", "audio/mp4" to "m4a",
        "application/pdf" to "pdf", "application/mp4" to "mp4", "text/markdown" to "md",
        "application/vnd.recordare.musicxml+xml" to "musicxml", "application/vnd.recordare.musicxml" to "mxl",
        // Images: photos open in the in-app viewer (#75), which goes by this type.
        "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif", "image/bmp" to "bmp",
        "image/avif" to "avif",
    )

    /** Pages, not files: a link answering with these is scanned for a video instead. */
    private val pageMimes = setOf("text/html", "application/xhtml+xml")

    /** A plausible file extension (keeps odd URL tails like `.php/123` or `.com` out). */
    private val sane = Regex("[a-z0-9]{1,8}")

    private fun extensionOf(nameOrUrl: String?): String? =
        nameOrUrl?.substringBefore('?')?.substringBefore('#')?.substringAfterLast('/')
            ?.substringAfterLast('.', "")?.lowercase()?.takeIf { sane.matches(it) }

    /**
     * The extension to store a file under: a known one from the name, else the MIME type's,
     * else whatever the name has, else `mp4` for other video/audio types (or when [expectedKind]
     * says video), `pdf` when it says PDF, and `bin` for the rest.
     */
    fun extensionFor(mime: String?, nameOrUrl: String?, expectedKind: FileKind? = null): String {
        val fromName = extensionOf(nameOrUrl)
        val m = mime?.lowercase()?.substringBefore(';')?.trim()
        return when {
            fromName != null && kindOfExtension(fromName) != FileKind.OTHER -> fromName
            m != null && extByMime.containsKey(m) -> extByMime.getValue(m)
            fromName != null -> fromName
            m != null && FileKinds.detect(m, null) == FileKind.VIDEO -> "mp4"
            expectedKind == FileKind.VIDEO -> "mp4"
            expectedKind == FileKind.PDF -> "pdf"
            expectedKind == FileKind.MARKDOWN -> "md"
            else -> "bin"
        }
    }

    fun kindOfExtension(ext: String): FileKind = FileKinds.detect(null, "x.$ext")

    /**
     * The MIME type to record for a file stored as `.ext`: the server's, unless it is generic or
     * contradicts a video/PDF extension (e.g. `text/plain` for an `.mp4`); then the extension's.
     */
    fun mimeToStore(serverMime: String?, ext: String): String? {
        val server = serverMime?.lowercase()?.substringBefore(';')?.trim()?.takeUnless { FileKinds.isGeneric(it) }
        val extKind = kindOfExtension(ext)
        val agrees = server != null && (extKind == FileKind.OTHER || FileKinds.detect(server, null) == extKind)
        return if (agrees) server else mimeForExtension(ext) ?: server
    }

    fun mimeForExtension(ext: String): String? =
        extByMime.entries.firstOrNull { it.value == ext.lowercase() }?.key ?: when (ext.lowercase()) {
            "m4v" -> "video/mp4"
            "jpeg", "jpe" -> "image/jpeg"
            else -> null
        }

    /**
     * A single downloadable file: any response that isn't a web page. HLS/DASH manifests
     * (`.m3u8`, `.mpd`, `audio/mpegurl`…) are not: they list segments, so they go to the
     * extractor, which merges them. Without a type, a video or PDF extension decides.
     */
    fun looksLikeFile(mime: String?, url: String): Boolean {
        if (LinkResolver.isManifestType(mime) || LinkResolver.isManifest(url)) return false
        val m = mime?.lowercase()?.substringBefore(';')?.trim()
        if (!m.isNullOrEmpty()) return m !in pageMimes
        val ext = extensionOf(url) ?: return false
        return kindOfExtension(ext) != FileKind.OTHER
    }

    /** A [looksLikeFile] response that is a video (or audio): what a page's video link must return. */
    fun looksLikeVideo(mime: String?, url: String): Boolean =
        looksLikeFile(mime, url) && FileKinds.detect(mime, "x." + (extensionOf(url) ?: "")) == FileKind.VIDEO
}
