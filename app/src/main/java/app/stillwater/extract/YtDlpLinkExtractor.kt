package app.stillwater.extract

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * [LinkExtractor] backed by yt-dlp (bundled Python runtime via youtubedl-android) and ffmpeg for
 * merging separate video/audio streams. First use unpacks the runtime, which takes a few seconds.
 */
class YtDlpLinkExtractor(context: Context) : LinkExtractor {
    private val appContext = context.applicationContext
    private val ytdl get() = YoutubeDL.getInstance()
    private val initLock = Mutex()
    @Volatile private var ready = false

    private val prefs = appContext.getSharedPreferences("ytdlp", Context.MODE_PRIVATE)

    /** When yt-dlp last checked for a newer release (automatically or by hand), or null. */
    fun lastUpdateCheck(): Long? = prefs.getLong(KEY_LAST_CHECK, 0L).takeIf { it > 0 }

    /**
     * Unpacks the runtime in the background so the first paste is quick, then keeps yt-dlp
     * current (at most once a day, and not on metered networks): sites change often, and the
     * copy bundled with the app ages quickly.
     */
    fun warmUp(scope: CoroutineScope, clock: () -> Long = System::currentTimeMillis) {
        scope.launch(Dispatchers.IO) {
            runCatching { ensureInit() }.onFailure { return@launch }
            if (YtDlpUpdatePolicy.isDue(lastUpdateCheck(), clock()) && !isMetered()) {
                runCatching { update() }
            }
        }
    }

    private fun isMetered(): Boolean = runCatching {
        val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java)
        cm == null || cm.activeNetwork == null || cm.isActiveNetworkMetered
    }.getOrDefault(true)

    private suspend fun ensureInit() {
        if (ready) return
        initLock.withLock {
            if (ready) return
            withContext(Dispatchers.IO) {
                ytdl.init(appContext)
                FFmpeg.getInstance().init(appContext)
            }
            ready = true
        }
    }

    override suspend fun inspect(url: String, referer: String?): LinkInfo = withCurrentExtractor {
        val req = YoutubeDLRequest(url).apply {
            sendReferer(referer)
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--no-warnings")
        }
        val out = run(req, "inspect-" + UUID.randomUUID()) { }
        YtDlpJson.parse(out, url)
    }

    override suspend fun download(
        url: String,
        quality: Quality,
        outDir: File,
        baseName: String,
        subtitleLangs: List<String>,
        referer: String?,
        onProgress: suspend (Float?) -> Unit,
    ): Downloaded = withCurrentExtractor {
        outDir.mkdirs()
        val req = YoutubeDLRequest(url).apply {
            sendReferer(referer)
            addOption("-f", quality.formatSelector())
            addOption("-S", "ext:mp4:m4a") // prefer MP4/AAC: plays everywhere, merges cleanly
            addOption("--merge-output-format", "mp4")
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--no-warnings")
            addOption("-o", File(outDir, "$baseName.%(ext)s").absolutePath)
            addOption("--print", "after_move:filepath")
            if (subtitleLangs.isNotEmpty()) {
                addOption("--write-subs")
                addOption("--write-auto-subs") // many sites only have auto-generated captions
                addOption("--sub-langs", subtitleLangs.joinToString(","))
                addOption("--convert-subs", "srt")
            }
        }
        val out = run(req, baseName) { p -> onProgress(p) }
        val path = out.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("/") }
        val file = path?.let(::File)?.takeIf { it.exists() }
            ?: outDir.listFiles { f -> f.name.startsWith("$baseName.") && !f.name.endsWith(".part") }?.firstOrNull()
            ?: throw IOException("Download finished but no file was produced")
        Downloaded(file, SubtitleFiles.collect(outDir, baseName))
    }

    private fun YoutubeDLRequest.sendReferer(referer: String?) {
        if (referer != null) addOption("--add-headers", "Referer:$referer")
    }

    /**
     * Runs [block]; when it fails the way an outdated yt-dlp does, updates it and tries once more. Not on metered
     * networks, and at most once an hour, so a site that really changed doesn't cause a check for every link.
     */
    private suspend fun <T> withCurrentExtractor(block: suspend () -> T): T {
        ensureInit()
        return try {
            block()
        } catch (e: UnsupportedLinkByExtractorException) {
            throw e
        } catch (e: IOException) {
            val worthIt = YtDlpUpdatePolicy.mayHelp(e.message, lastUpdateCheck(), System.currentTimeMillis()) && !isMetered()
            if (!worthIt || runCatching { update() }.getOrDefault(false).not()) throw e
            block()
        }
    }

    override suspend fun version(): String? =
        if (!ready) null else withContext(Dispatchers.IO) { runCatching { ytdl.version(appContext) }.getOrNull() }

    override suspend fun update(): Boolean {
        ensureInit()
        return withContext(Dispatchers.IO) {
            val status = ytdl.updateYoutubeDL(appContext, YoutubeDL.UpdateChannel.STABLE)
            prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
            status == YoutubeDL.UpdateStatus.DONE
        }
    }

    /** Runs yt-dlp; cancelling the coroutine kills the process. Returns stdout. */
    private suspend fun run(req: YoutubeDLRequest, processId: String, onProgress: suspend (Float?) -> Unit): String {
        try {
            val response = runInterruptible(Dispatchers.IO) {
                ytdl.execute(req, processId) { progress, _, _ ->
                    // Library reports 0..100, or a negative value when unknown.
                    val p = if (progress < 0f) null else (progress / 100f).coerceIn(0f, 1f)
                    runBlocking { onProgress(p) }
                }
            }
            return response.out
        } catch (e: YoutubeDLException) {
            throw translate(e)
        } finally {
            runCatching { ytdl.destroyProcessById(processId) }
        }
    }

    private fun translate(e: YoutubeDLException): IOException {
        val msg = e.message.orEmpty()
        val line = msg.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("ERROR:") }?.removePrefix("ERROR:")?.trim()
        return if ("Unsupported URL" in msg) {
            UnsupportedLinkByExtractorException("No video found at that link.")
        } else {
            IOException(line ?: msg.ifBlank { "The video couldn't be downloaded" }, e)
        }
    }

    private companion object {
        const val KEY_LAST_CHECK = "lastUpdateCheck"
    }
}

/** When to check for a newer yt-dlp automatically. Pure, so it can be unit-tested. */
object YtDlpUpdatePolicy {
    const val INTERVAL_MS = 24L * 60 * 60 * 1000

    private const val RETRY_INTERVAL_MS = 60L * 60 * 1000

    /** What yt-dlp says when a site changed under it, rather than when a video is private, gone or the network is down. */
    private val outdated = listOf(
        "unable to extract", "http error 403", "nsig", "signature", "failed to parse json", "please report this issue",
        "requested format is not available",
    )

    /** Whether updating yt-dlp may fix the failure [message]; checked at most once an hour. */
    fun mayHelp(message: String?, lastCheck: Long?, now: Long): Boolean =
        message != null && outdated.any { it in message.lowercase() } &&
            (lastCheck == null || now - lastCheck >= RETRY_INTERVAL_MS || now < lastCheck)

    /** Due if never checked, a day has passed, or the clock went backwards. */
    fun isDue(lastCheck: Long?, now: Long): Boolean =
        lastCheck == null || now - lastCheck >= INTERVAL_MS || now < lastCheck
}
