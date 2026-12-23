package app.stillwater.ingest

import app.stillwater.extract.Downloaded
import app.stillwater.extract.LinkExtractor
import app.stillwater.extract.LinkInfo
import app.stillwater.extract.Quality
import app.stillwater.extract.UnsupportedLinkByExtractorException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException

/**
 * The site-aware extractor (yt-dlp) first; when it finds nothing on a page, the page is scanned
 * with [LinkResolver] (MeTube-style "find what is on this page"):
 *  - [inspect]: one video and no images → a single video; otherwise → a pick list, like a playlist, whose
 *    entries are the files, streams, embeds and images found (each added through the normal pipeline);
 *  - [lookCloser]: yt-dlp, the plain page and the page after its scripts ran ([loader]), all in one pick list;
 *  - [download] of a page the extractor rejects → its first stream or embed, through the extractor.
 *    Pages with only direct files are left to the plain HTTP path ([SmartLinkAcquirer]).
 */
class PageScanningExtractor(
    private val inner: LinkExtractor,
    client: OkHttpClient,
    private val maxHtmlBytes: Long = WebRequests.MAX_HTML_BYTES,
    private val web: WebRequests = WebRequests(),
    private val loader: PageLoader? = null,
    scanTimeoutMillis: Long = 20_000,
) : LinkExtractor {
    /** One slow frame mustn't hold up the whole list. */
    private val scanClient = client.newBuilder().callTimeout(scanTimeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS).build()

    override suspend fun inspect(url: String, referer: String?): LinkInfo {
        val info = try {
            inner.inspect(url, referer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val found = fromPage(url) ?: throw e
            // The site was recognised and gave a reason ("private video"): the page's pictures mustn't hide it.
            val onlyImages = found is LinkInfo.Playlist && found.entries.none { it.media == LinkInfo.MediaType.VIDEO }
            if (onlyImages && e !is UnsupportedLinkByExtractorException) throw e
            return found
        }
        // The generic extractor can return an empty "playlist" for a page it half-understood.
        if (info is LinkInfo.Playlist && info.entries.isEmpty()) return fromPage(url) ?: info
        return info
    }

    override suspend fun lookCloser(url: String): LinkInfo = coroutineScope {
        val known = async { attempt { inner.inspect(url) } }
        val plain = async { scan(url) }
        val loaded = async { loader?.let { attempt { it.load(url) }.getOrNull() } }

        val scanned = plain.await()
        if (scanned is Scan.Image) return@coroutineScope scanned.info(url)
        val page = scanned as? Scan.Page
        val live = loaded.await()
        val seen = LinkResolver.merge(listOfNotNull(page?.info, live?.takeIf { it.html.isNotEmpty() }?.let { LinkResolver.parse(it.url, it.html) }))
        val pageUrl = live?.url ?: page?.url ?: url

        val fromSite = when (val info = known.await().getOrNull()) {
            is LinkInfo.Single -> listOf(LinkInfo.Entry(info.webpageUrl, info.title, info.durationSec, thumbnailUrl = info.thumbnailUrl))
            is LinkInfo.Playlist -> info.entries
            null -> emptyList()
        }
        // What the page asked for while it ran, with the address of the frame that asked.
        val requested = live?.media.orEmpty().map { LinkInfo.Entry(it.url, null, null, referer = it.referer ?: pageUrl) }
        // Once a site-aware reading exists, the page's own files are most likely the same video again.
        val extras = (requested + videos(seen, pageUrl)).distinctBy { it.url }
            .map { if (fromSite.isEmpty()) it else it.copy(suggested = false) }
        val videos = (fromSite + extras).distinctBy { it.url }
        val entries = titled(videos, seen.title) + images(seen, pageUrl, selected = videos.isEmpty())
        if (entries.isEmpty()) {
            known.await().exceptionOrNull()?.takeUnless { it is UnsupportedLinkByExtractorException }?.let { throw it }
            throw UnsupportedLinkByExtractorException("No videos or images found on that page.")
        }
        LinkInfo.Playlist(seen.title ?: known.await().getOrNull()?.title, url, null, entries, foundOnPage = true)
    }

    override suspend fun download(
        url: String,
        quality: Quality,
        outDir: File,
        baseName: String,
        subtitleLangs: List<String>,
        referer: String?,
        onProgress: suspend (Float?) -> Unit,
    ): Downloaded = try {
        inner.download(url, quality, outDir, baseName, subtitleLangs, referer, onProgress)
    } catch (e: UnsupportedLinkByExtractorException) {
        val page = scan(url) as? Scan.Page ?: throw e
        val target = (page.info.streamUrls + page.info.embedUrls).firstOrNull() ?: throw e
        inner.download(target, quality, outDir, baseName, subtitleLangs, page.url, onProgress)
    }

    override suspend fun version(): String? = inner.version()

    override suspend fun update(): Boolean = inner.update()

    /** What the page itself offers, or null if it offers nothing (or can't be read). */
    private suspend fun fromPage(url: String): LinkInfo? {
        val page = when (val scanned = scan(url)) {
            is Scan.Image -> return scanned.info(url)
            is Scan.Page -> scanned
            null -> return null
        }
        val found = page.info.videos
        val images = images(page.info, page.url, selected = found.isEmpty())
        // The preview picture of a page with one video is that video's.
        if (found.size == 1 && images.all { it.url == page.info.imageUrl }) {
            val only = found.single()
            // A stream or embed: the extractor can usually tell us more about it directly.
            when (val info = describe(only, page)) {
                is LinkInfo.Single -> return info.copy(title = info.title ?: page.info.title, thumbnailUrl = info.thumbnailUrl ?: page.info.imageUrl)
                is LinkInfo.Playlist -> if (info.entries.isNotEmpty()) return info
                null -> Unit
            }
            return LinkInfo.Single(
                title = page.info.title ?: TitleHeuristics.fromUrl(only),
                webpageUrl = url,
                uploader = null,
                durationSec = null,
                thumbnailUrl = page.info.imageUrl,
                site = SITE,
                heights = emptyList(),
            )
        }
        val videos = if (found.size == 1) listOf(alone(found.single(), page)) else titled(videos(page.info, page.url), page.info.title)
        val entries = videos + images
        if (entries.isEmpty()) return null
        return LinkInfo.Playlist(title = page.info.title, webpageUrl = url, uploader = null, entries = entries, foundOnPage = true)
    }

    private suspend fun describe(url: String, page: Scan.Page): LinkInfo? =
        if (url in page.info.mediaUrls) null else attempt { inner.inspect(url, page.url) }.getOrNull()

    /** The page's only video, among images: described as well as can be. */
    private suspend fun alone(url: String, page: Scan.Page): LinkInfo.Entry {
        val info = describe(url, page) as? LinkInfo.Single
        return LinkInfo.Entry(
            url, info?.title ?: page.info.titles[url] ?: page.info.title ?: TitleHeuristics.fromUrl(url), info?.durationSec,
            thumbnailUrl = info?.thumbnailUrl ?: page.info.imageUrl, referer = page.url,
        )
    }

    /** The page's videos in order. A frame that isn't a known player is looked into, one level deep. */
    private suspend fun videos(page: LinkResolver.PageInfo, pageUrl: String): List<LinkInfo.Entry> = coroutineScope {
        val own = (page.mediaUrls + page.streamUrls).map { LinkInfo.Entry(it, page.titles[it], null, referer = pageUrl, suggested = it !in page.alternates) }
        val frames = page.embedUrls.take(MAX_EMBEDS).map { embed ->
            async {
                if (isKnownPlayer(embed)) return@async listOf(LinkInfo.Entry(embed, page.titles[embed], null, referer = pageUrl))
                val inside = (scan(embed, pageUrl) as? Scan.Page)
                val media = inside?.let { it.info.mediaUrls + it.info.streamUrls }.orEmpty()
                if (inside == null || media.isEmpty()) listOf(LinkInfo.Entry(embed, page.titles[embed], null, referer = pageUrl, suggested = false))
                else media.map { LinkInfo.Entry(it, page.titles[embed] ?: inside.info.title, null, referer = inside.url, suggested = it !in inside.info.alternates) }
            }
        }.awaitAll().flatten()
        (own + frames).distinctBy { it.url }
    }

    private fun images(page: LinkResolver.PageInfo, pageUrl: String, selected: Boolean): List<LinkInfo.Entry> =
        page.images.mapIndexed { i, image ->
            LinkInfo.Entry(
                image.url, image.alt ?: page.title?.let { "$it (image ${i + 1})" } ?: TitleHeuristics.fromUrl(image.url), null,
                LinkInfo.MediaType.IMAGE, image.thumbnailUrl, pageUrl, selected,
            )
        }

    /** Videos the page doesn't name itself are numbered after the page. */
    private fun titled(entries: List<LinkInfo.Entry>, pageTitle: String?): List<LinkInfo.Entry> = entries.mapIndexed { i, entry ->
        if (!entry.title.isNullOrBlank()) entry
        else entry.copy(title = if (pageTitle != null) "$pageTitle (${i + 1})" else TitleHeuristics.fromUrl(entry.url))
    }

    private sealed interface Scan {
        data class Page(val url: String, val info: LinkResolver.PageInfo) : Scan

        /** The link is a picture itself. */
        data class Image(val url: String) : Scan {
            fun info(asked: String) = LinkInfo.Single(
                TitleHeuristics.fromUrl(url), asked, null, null, url, null, emptyList(), LinkInfo.MediaType.IMAGE,
            )
        }
    }

    private suspend fun scan(url: String, referer: String? = null): Scan? = withContext(Dispatchers.IO) {
        attempt {
            scanClient.newCall(web.request(url, referer).build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val ct = r.header("Content-Type")?.lowercase().orEmpty()
                val at = r.request.url.toString()
                when {
                    ct.startsWith("image/") -> Scan.Image(at)
                    ct.contains("html") -> Scan.Page(at, LinkResolver.parse(at, r.peekBody(maxHtmlBytes).string()))
                    else -> null
                }
            }
        }.getOrNull()
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    companion object {
        /** [LinkInfo.Single.site] for videos found by scanning the page. */
        const val SITE = "Page"
        private const val MAX_EMBEDS = 12

        /** Players yt-dlp reads itself: no need to look inside. */
        private val players = listOf(
            "youtube.com/embed", "youtube-nocookie.com/embed", "player.vimeo.com", "dailymotion.com", "player.twitch.tv", "wistia.",
            "jwplayer.com", "jwplatform.com", "players.brightcove.net", "streamable.com", "vidyard.com", "loom.com/embed", "embed.ted.com",
            "facebook.com/plugins/video", "kaltura.com", "mediadelivery.net", "rumble.com/embed", "odysee.com", "bilibili.com", "rutube.ru",
            "tiktok.com/embed", "archive.org/embed", "/videos/embed/",
        )

        internal fun isKnownPlayer(url: String): Boolean = url.lowercase().let { u -> players.any { it in u } }
    }
}
