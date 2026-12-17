package app.stillwater.ai.browser

import android.util.Log
import android.webkit.MimeTypeMap
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.SandboxActivity
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.workspace.SandboxFiles
import app.stillwater.ai.workspace.SandboxLibraryCopy
import app.stillwater.ai.workspace.SandboxLimits
import app.stillwater.ai.workspace.SandboxLocks
import app.stillwater.ai.workspace.SandboxPathException
import app.stillwater.storage.sharedFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URLDecoder

/**
 * A download the WebView offered (its `DownloadListener`), for [BrowserDownloads]. [byOwner] is whether the owner was
 * in control; [pageHost] is the host the page was allowed onto when it started (an assistant download from that host
 * needs no further check). [cookies] gives the sandbox profile's cookies for a URL, asked again for every redirect so a
 * cookie is only ever sent to the host it belongs to.
 */
data class BrowserDownloadRequest(
    val url: String,
    val userAgent: String? = null,
    val contentDisposition: String? = null,
    val mimeType: String? = null,
    val contentLength: Long = -1,
    val byOwner: Boolean = false,
    val pageHost: String? = null,
    val cookies: (url: String) -> String? = { null },
)

/** How a browser download is going, for the owner's snackbar. */
sealed interface BrowserDownloadEvent {
    val sandbox: BrowserSandbox

    data class Started(override val sandbox: BrowserSandbox, val name: String) : BrowserDownloadEvent

    /** Saved at [path] in the sandbox folder (under [BrowserDownloads.FOLDER]). */
    data class Saved(override val sandbox: BrowserSandbox, val path: String, val size: Long) : BrowserDownloadEvent

    data class Failed(override val sandbox: BrowserSandbox, val message: String) : BrowserDownloadEvent
}

/** What [DownloadFetcher.fetch] got: the final URL and what its response said about the file. */
data class FetchedDownload(val finalUrl: String, val contentDisposition: String?, val mimeType: String?, val bytes: Long)

/** A download that can't be done; [message] is shown to the owner and logged. */
class DownloadRefusedException(message: String) : IOException(message)

/** Fetches a download over HTTP. `OkHttpDownloadFetcher` on the device; fakes in tests. */
fun interface DownloadFetcher {
    /**
     * Writes the body of [request]'s URL into [target], following redirects; at most [maxBytes] (else
     * [DownloadRefusedException]). [checkHost] is asked for every hop's host before it is requested: a message refuses it.
     */
    suspend fun fetch(request: BrowserDownloadRequest, target: File, maxBytes: Long, checkHost: suspend (host: String) -> String?): FetchedDownload
}

/**
 * #27: files the assistant's browser downloads are saved in the browser's sandbox folder, under [FOLDER], never in the
 * library. They reach the library only when the owner (file manager **Copy to library**) or an approved
 * `copy_sandbox_file_to_library` call copies them.
 *
 * - Network Off refuses a download (there is no browser then anyway). The owner's own downloads aren't asked about;
 *   one the assistant started may go to the page's host and, after a redirect, only to a host [gate] allows.
 * - The body is fetched into a temporary file in [tempDir] (at most the sandbox quota), outside the sandbox lock, then
 *   moved in with [SandboxFiles.copyIn] under the sandbox's lock in [SandboxLocks]: the quota applies, the name is made
 *   safe ([fileName]) and a taken name becomes "name (2).ext".
 * - Each download is recorded in the sandbox's activity log ([record]) and reported on [events].
 */
internal class BrowserDownloads(
    /** The folder of the sandbox [sandboxId]; null once it has been deleted. */
    private val folderOf: suspend (sandboxId: String) -> File?,
    /** The sandbox's Network now. */
    private val network: suspend (sandboxId: String) -> SandboxSwitch,
    /** The tier for the assistant's browser going to a host (`BrowserActions.gate`): only Allow lets a download go there. */
    private val gate: suspend (BrowserSandbox, host: String) -> AiTier,
    private val locks: SandboxLocks,
    private val fetcher: DownloadFetcher,
    private val record: suspend (sandboxId: String, SandboxActivity) -> Unit,
    private val tempDir: File,
    private val scope: CoroutineScope,
    private val quota: Long = SandboxLimits.QUOTA_BYTES,
    private val extensionFor: (mimeType: String) -> String? = ::mimeExtension,
) {
    private val _events = MutableSharedFlow<BrowserDownloadEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<BrowserDownloadEvent> = _events.asSharedFlow()
    private val running = Semaphore(MAX_PARALLEL)

    /** Starts saving [request] into [sandbox]'s folder. */
    fun start(sandbox: BrowserSandbox, request: BrowserDownloadRequest): Job = scope.launch { save(sandbox, request) }

    /** Saves [request] into [sandbox]'s folder and reports how it went. */
    suspend fun save(sandbox: BrowserSandbox, request: BrowserDownloadRequest): BrowserDownloadEvent {
        val guess = fileName(request.contentDisposition, request.url, request.mimeType, extensionFor)
        _events.tryEmit(BrowserDownloadEvent.Started(sandbox, guess))
        val result = running.withPermit { download(sandbox, request) }
        _events.tryEmit(result)
        return result
    }

    private suspend fun download(sandbox: BrowserSandbox, request: BrowserDownloadRequest): BrowserDownloadEvent {
        if (network(sandbox.id) == SandboxSwitch.OFF) {
            return finish(sandbox, request, ActivityOutcome.REFUSED, "Network is off in this sandbox, so nothing was downloaded.")
        }
        if (folderOf(sandbox.id) == null) return BrowserDownloadEvent.Failed(sandbox, DELETED)
        val temp = withContext(Dispatchers.IO) { tempDir.mkdirs(); File.createTempFile("download-", ".part", tempDir) }
        try {
            val fetched = try {
                fetcher.fetch(request, temp, quota) { host -> refusal(sandbox, request, host) }
            } catch (e: DownloadRefusedException) {
                return finish(sandbox, request, ActivityOutcome.REFUSED, e.message.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Browser download failed", e)
                return finish(sandbox, request, ActivityOutcome.FAILED, "The download didn't finish. Try again.")
            }
            val name = fileName(fetched.contentDisposition ?: request.contentDisposition, fetched.finalUrl, fetched.mimeType ?: request.mimeType, extensionFor)
            val folder = folderOf(sandbox.id) ?: return BrowserDownloadEvent.Failed(sandbox, DELETED)
            val path = try {
                locks.withLock(folder) {
                    withContext(Dispatchers.IO) { SandboxFiles(folder, quota).copyIn(FOLDER, name, fetched.bytes) { temp.inputStream() } }
                }
            } catch (e: SandboxPathException) {
                return finish(sandbox, request, ActivityOutcome.REFUSED, e.message.orEmpty())
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't save a browser download", e)
                return finish(sandbox, request, ActivityOutcome.FAILED, "Couldn't save the download in the sandbox.")
            }
            val size = fetched.bytes
            record(sandbox.id, SandboxActivity.BrowserDownload(request.url, request.byOwner, ActivityOutcome.DONE, "Saved $path (${SandboxFiles.formatSize(size)})"))
            return BrowserDownloadEvent.Saved(sandbox, path, size)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { temp.delete() }
        }
    }

    /** Why the download may not fetch from [host], or null when it may. */
    private suspend fun refusal(sandbox: BrowserSandbox, request: BrowserDownloadRequest, host: String): String? {
        if (network(sandbox.id) == SandboxSwitch.OFF) return "Network is off in this sandbox, so nothing was downloaded."
        if (request.byOwner) return null
        val clean = SiteRules.normalizeHost(host) ?: return "That download isn't on a web address."
        if (clean == request.pageHost?.let(SiteRules::normalizeHost)) return null
        return if (gate(sandbox, clean) == AiTier.ALLOW) null
        else "The download moved to $clean, which the assistant isn't allowed to reach. Download it yourself with Take over."
    }

    private suspend fun finish(sandbox: BrowserSandbox, request: BrowserDownloadRequest, outcome: ActivityOutcome, message: String): BrowserDownloadEvent {
        record(sandbox.id, SandboxActivity.BrowserDownload(request.url, request.byOwner, outcome, message))
        return BrowserDownloadEvent.Failed(sandbox, message)
    }

    companion object {
        /** The sandbox subfolder downloads are saved in. */
        const val FOLDER = "Downloads"
        private const val MAX_PARALLEL = 2
        private const val DELETED = "This sandbox was deleted, so the download wasn't saved."
        private const val TAG = "BrowserDownloads"

        private fun mimeExtension(mimeType: String): String? =
            runCatching { MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) }.getOrNull()

        /**
         * A safe sandbox file name for a download: the Content-Disposition name (`filename*` first), else the URL's last
         * path segment, else "download"; folders, separators, control and reserved characters are dropped, it never
         * starts with "." and fits the sandbox's name limit with room for " (999)". A name without an extension gets
         * the MIME type's.
         */
        fun fileName(contentDisposition: String?, url: String, mimeType: String?, extensionFor: (String) -> String? = { null }): String {
            val raw = contentDisposition?.let(::dispositionName)
                ?: url.substringBefore('#').substringBefore('?').substringAfter("://", "").substringAfter('/', "")
                    .substringAfterLast('/').let(::decode)
            // Keep only the last segment of whatever the server sent ("../../x" → "x", "a\b" → "b").
            val last = raw.replace('\\', '/').substringAfterLast('/').trim().trimStart('.', ' ')
            var name = if (last.isBlank()) "download" else sharedFileName(last).trimStart('.', ' ').ifBlank { "download" }
            if (!name.contains('.')) {
                val type = mimeType?.substringBefore(';')?.trim()?.lowercase()
                val ext = type?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }?.let(extensionFor)
                    ?.takeIf { it.isNotEmpty() && it.length <= 8 && it.all(Char::isLetterOrDigit) }
                if (ext != null) name = "$name.$ext"
            }
            return SandboxLibraryCopy.fitName(name)
        }

        private fun dispositionName(header: String): String? {
            val star = Regex("(?i)filename\\*\\s*=\\s*([^;]+)").find(header)?.groupValues?.get(1)?.trim()?.trim('"')
            if (star != null) {
                val value = star.substringAfter("''", star)
                val charset = star.substringBefore("''", "UTF-8").ifBlank { "UTF-8" }
                runCatching { URLDecoder.decode(value.replace("+", "%2B"), charset) }.getOrNull()?.takeIf(String::isNotBlank)?.let { return it }
            }
            val quoted = Regex("(?i)filename\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(header)?.groupValues?.get(1)
                ?.replace(Regex("\\\\(.)"), "$1")
            val plain = quoted ?: Regex("(?i)filename\\s*=\\s*([^;\\s]+)").find(header)?.groupValues?.get(1)
            return plain?.takeIf(String::isNotBlank)
        }

        private fun decode(segment: String): String =
            runCatching { URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8") }.getOrDefault(segment)
    }
}
