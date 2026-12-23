package app.stillwater.extract

import java.io.File
import java.io.IOException

/** What a pasted link turned out to be, as reported by the extractor (before downloading). */
sealed interface LinkInfo {
    val title: String?
    val webpageUrl: String

    data class Single(
        override val title: String?,
        override val webpageUrl: String,
        val uploader: String?,
        val durationSec: Double?,
        val thumbnailUrl: String?,
        /** e.g. "Youtube", "Vimeo", "Generic". */
        val site: String?,
        /** Distinct video heights on offer, highest first; empty when unknown. */
        val heights: List<Int>,
        val media: MediaType = MediaType.VIDEO,
    ) : LinkInfo

    data class Playlist(
        override val title: String?,
        override val webpageUrl: String,
        val uploader: String?,
        val entries: List<Entry>,
        /** Videos and images found by scanning an ordinary page, not a real playlist (nothing to subscribe to). */
        val foundOnPage: Boolean = false,
    ) : LinkInfo

    data class Entry(
        val url: String,
        val title: String?,
        val durationSec: Double?,
        val media: MediaType = MediaType.VIDEO,
        val thumbnailUrl: String? = null,
        /** The page [url] was found on: sent as `Referer`, which some sites check. */
        val referer: String? = null,
        /** Whether a found item is chosen to begin with; false for the page's likely extras. */
        val suggested: Boolean = true,
    )

    enum class MediaType { VIDEO, IMAGE }
}

/** Download quality, MeTube-style. Each caps the height and falls back to the best available. */
enum class Quality(val label: String, val maxHeight: Int?) {
    BEST("Best", null),
    P2160("2160p", 2160),
    P1440("1440p", 1440),
    P1080("1080p", 1080),
    P720("720p", 720),
    P480("480p", 480),
    P360("360p", 360);

    /** yt-dlp `-f` selector: best video+audio under the cap, else best single file, else anything. */
    fun formatSelector(): String = when (maxHeight) {
        null -> "bv*+ba/b"
        else -> "bv*[height<=$maxHeight]+ba/b[height<=$maxHeight]/bv*+ba/b"
    }

    companion object {
        fun fromId(id: String?): Quality = entries.firstOrNull { it.name == id } ?: BEST

        /**
         * Caps worth offering for a video with these stream [heights]: Best, plus each standard
         * cap below the maximum that matches a real stream (within 10%, e.g. a 1072p crop).
         */
        fun optionsFor(heights: List<Int>): List<Quality> {
            if (heights.isEmpty()) return listOf(BEST)
            val max = heights.max()
            return listOf(BEST) + entries.filter { q ->
                val cap = q.maxHeight ?: return@filter false
                cap < max && heights.any { h -> h <= cap && h >= cap * 0.9 }
            }
        }
    }
}

/** A finished extractor download: the video plus any subtitle files, keyed by language. */
data class Downloaded(val video: File, val subtitles: Map<String, File> = emptyMap())

class UnsupportedLinkByExtractorException(message: String) : IOException(message)

/**
 * Site-aware link extraction (yt-dlp, as used by MeTube). The app talks to this port only,
 * so the engine can be swapped or faked in tests.
 */
interface LinkExtractor {
    /** Reads metadata without downloading media; playlists are listed flat. */
    suspend fun inspect(url: String, referer: String? = null): LinkInfo

    /** A slower, more thorough [inspect] that also runs the page's scripts and always lists its images. */
    suspend fun lookCloser(url: String): LinkInfo = inspect(url)

    /**
     * Downloads one video into [outDir] as `<baseName>.<ext>` and returns the file.
     * [onProgress] receives 0..1, or null when unknown. Cancelling the coroutine stops the download.
     */
    suspend fun download(
        url: String,
        quality: Quality,
        outDir: File,
        baseName: String,
        /** Subtitle languages to save alongside (e.g. ["en", "de"]); empty for none. */
        subtitleLangs: List<String> = emptyList(),
        /** The page the link was found on, for sites that check it. */
        referer: String? = null,
        onProgress: suspend (Float?) -> Unit,
    ): Downloaded

    /** Installed extractor version, or null if not initialised yet. */
    suspend fun version(): String?

    /** Updates the extractor itself; returns true if a newer version was installed. */
    suspend fun update(): Boolean
}
