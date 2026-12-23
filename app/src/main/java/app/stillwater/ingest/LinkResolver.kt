package app.stillwater.ingest

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** An image on a page: the largest version found, and a smaller one to show in the pick list. */
data class PageImage(val url: String, val thumbnailUrl: String = url, val alt: String? = null)

/**
 * Finds videos and images in an HTML page using only what the page publishes openly:
 *  - Open Graph / Twitter player meta tags, JSON-LD, and HTML5 `<video>`/`<source>` elements, lazy ones included;
 *  - links to media files, and media URLs written into the page source (player configs, often JSON-escaped);
 *  - `<iframe>`, `<embed>` and `<object>` embeds from video hosts, for the site-aware extractor to read;
 *  - `<img>`/`<picture>` images and links to full-size ones, without icons and tracking pixels.
 *
 * Pages that build their player only in JavaScript expose none of these until they ran ([PageLoader]); DRM never does.
 */
object LinkResolver {
    data class PageInfo(
        /** Direct media files, best first: downloadable with a plain HTTP GET. */
        val mediaUrls: List<String>,
        val title: String?,
        /** HLS/DASH manifests: need the extractor (segments are merged with ffmpeg). */
        val streamUrls: List<String> = emptyList(),
        /** Embedded players (`<iframe>`) the extractor may recognise. */
        val embedUrls: List<String> = emptyList(),
        /** The page's preview image (`og:image`), if any. */
        val imageUrl: String? = null,
        val images: List<PageImage> = emptyList(),
        /** Files that are other formats of one of the [mediaUrls] (a second `<source>` of the same `<video>`). */
        val alternates: Set<String> = emptySet(),
        /** Titles the page gives single videos (JSON-LD), by URL. */
        val titles: Map<String, String> = emptyMap(),
    ) {
        /** Everything worth offering, files first. */
        val all: List<String> get() = (mediaUrls + streamUrls + embedUrls).distinct()

        /** [all] without other formats of the same video. */
        val videos: List<String> get() = all.filterNot { it in alternates }
    }

    private val titleRegex = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** Absolute media URLs anywhere in the source, e.g. `file: "https://cdn/x.mp4"` in a player config. */
    private val sourceUrlRegex = Regex(
        "https?://[^\\s\"'<>\\\\]{1,2000}?\\.(?:mp4|m4v|webm|mov|mkv|m3u8|mpd)(?:\\?[^\\s\"'<>\\\\]*)?(?=[\\s\"'<>\\\\,;)]|$)",
        RegexOption.IGNORE_CASE,
    )

    /** The same for a quoted path without a host: `"/media/x.mp4"`, `"../x.m3u8"`, `"//cdn/x.mp4"`. */
    private val sourcePathRegex = Regex(
        "[\"']((?:/|\\.{1,2}/)[^\\s\"'<>\\\\]{1,2000}?\\.(?:mp4|m4v|webm|mov|mkv|m3u8|mpd)(?:\\?[^\\s\"'<>\\\\]*)?)[\"']",
        RegexOption.IGNORE_CASE,
    )
    private val srcsetRegex = Regex("(\\S*[^,\\s])(?:\\s+([\\d.]+)([wx]))?\\s*(?:,|$)")
    private val videoExtensions = setOf("mp4", "m4v", "webm", "mov", "mkv", "m3u8", "mpd")
    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")
    private val lazySources = listOf(
        "data-src", "data-original", "data-lazy-src", "data-lazy", "data-full", "data-full-src", "data-large", "data-large-src",
        "data-hi-res-src", "data-zoom-image", "data-image",
    )
    /** Names of images that are never pictures: layout and tracking. */
    private val nonPicture = Regex(
        "(?:^|[/._-])(?:sprites?|favicon|spacer|1x1)(?:[/._-]|$)|(?:^|/)(?:pixel|blank|tracking|beacon)\\.(?:gif|png)$", RegexOption.IGNORE_CASE,
    )
    private const val MIN_IMAGE_EDGE = 100
    const val MAX_IMAGES = 200

    private val metaVideoKeys = listOf(
        "og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream",
    )
    private val streamTypes = setOf(
        "application/x-mpegurl", "application/vnd.apple.mpegurl", "audio/mpegurl", "audio/x-mpegurl",
        "application/dash+xml",
    )

    /** Iframes that are never videos: ads, analytics, comments, social widgets, captchas, maps. */
    private val nonVideoEmbedHosts = listOf(
        "doubleclick.", "googlesyndication.", "googletagmanager.", "google-analytics.", "googleads.",
        "facebook.com/plugins/like", "facebook.com/plugins/page", "facebook.com/plugins/comments", "facebook.com/plugins/share",
        "platform.twitter.", "disqus.", "recaptcha", "hcaptcha.", "challenges.cloudflare.",
        "google.com/maps", "maps.google.", "instagram.com/embed", "about:blank",
    )

    fun parse(baseUrl: String, html: String): PageInfo {
        val page = HtmlTags.withoutComments(html)
        val (tags, scripts) = HtmlTags.read(page)
        val base = baseUrl.toHttpUrlOrNull().let { own ->
            tags.firstOrNull { it.name == "base" }?.attrs?.get("href")?.let { unescape(it.trim()) }
                ?.let { own?.resolve(it) ?: it.toHttpUrlOrNull() } ?: own
        }
        val meta = mutableMapOf<String, MutableList<String>>()
        val elementSources = mutableListOf<String>()
        val elementStreams = mutableListOf<String>()
        val linked = mutableListOf<String>()
        val embeds = mutableListOf<String>()
        val alternates = mutableListOf<String>()
        val images = ImageCollector(base)
        var inVideo = false
        var videoSources = 0

        for ((tag, attrs) in tags) {
            when (tag) {
                "meta" -> {
                    val key = (attrs["property"] ?: attrs["name"])?.lowercase() ?: continue
                    val content = attrs["content"] ?: continue
                    meta.getOrPut(key) { mutableListOf() }.add(content)
                }
                "video" -> {
                    inVideo = true
                    videoSources = 0
                    (attrs["src"] ?: attrs["data-src"])?.let { elementSources.add(it); videoSources++ }
                }
                "/video" -> inVideo = false
                "source" -> {
                    val type = attrs["type"]?.lowercase()?.substringBefore(';')?.trim()
                    val src = attrs["src"] ?: attrs["data-src"]
                    if (src == null) images.pictureSource(attrs)
                    else if (type != null && type in streamTypes) elementStreams.add(src)
                    else if (type == null || type.startsWith("video/")) {
                        elementSources.add(src)
                        if (inVideo && videoSources++ > 0) alternates.add(src)
                    }
                }
                "iframe" -> (attrs["src"]?.takeUnless { it.isBlank() || it == "about:blank" }
                    ?: attrs["data-src"] ?: attrs["data-lazy-src"])?.let(embeds::add)
                "embed", "object" -> (attrs["src"] ?: attrs["data"])?.let { src ->
                    val type = attrs["type"]?.lowercase().orEmpty()
                    if (type.startsWith("video/") || extension(src) in videoExtensions) elementSources.add(src)
                    else if (type.isEmpty() || type == "text/html") embeds.add(src)
                }
                "a" -> {
                    val href = attrs["href"]
                    if (href != null && extension(href) in videoExtensions) linked.add(href)
                    images.openLink(href)
                }
                "/a" -> images.closeLink()
                "picture" -> images.openPicture()
                "/picture" -> images.closePicture()
                "img" -> images.image(attrs)
            }
        }

        val structured = Structured(base)
        scripts.filter { "ld+json" in it.type }.forEach { structured.read(it.text) }

        // `og:video` is often a page with a player in it rather than a file.
        val playerPages = metaVideoKeys.flatMap { meta[it].orEmpty() }.filter { url ->
            extension(url) !in videoExtensions && meta["og:video:type"].orEmpty().let { t -> t.isNotEmpty() && t.none { it.startsWith("video/") } }
        }

        // Player configs often JSON-escape slashes (https:\\/\\/cdn\\/x.mp4).
        val source = page.replace("\\/", "/").replace("\\u002F", "/", ignoreCase = true).replace("\\u0026", "&")
        val fromSource = sourceUrlRegex.findAll(source).map { it.value } + sourcePathRegex.findAll(source).map { it.groupValues[1] }
        val candidates = clean(base, metaVideoKeys.flatMap { meta[it].orEmpty() } - playerPages.toSet() + elementSources + structured.videos + linked + fromSource)
        val files = candidates.filterNot(::isManifest)
        val streams = (clean(base, elementStreams) + candidates.filter(::isManifest)).distinct()
        val players = clean(base, playerPages + embeds + structured.embeds)
            .filter { url -> nonVideoEmbedHosts.none { it in url.lowercase() } }
            .filterNot { it in files || it in streams }

        val title = (meta["og:title"]?.firstOrNull() ?: meta["twitter:title"]?.firstOrNull()
            ?: titleRegex.find(page)?.groupValues?.get(1))
            ?.let(::plainText)

        val shared = (meta["og:image:secure_url"] ?: meta["og:image"] ?: meta["twitter:image"])
            ?.let { clean(base, it) }?.firstOrNull()

        return PageInfo(
            files, title, streams, players, shared,
            images = images.result(structured.images + listOfNotNull(shared)),
            alternates = clean(base, alternates).toSet(),
            titles = structured.titles,
        )
    }

    /** What several reads of one page found (the plain page and the page after its scripts ran), without repeats. */
    fun merge(pages: List<PageInfo>): PageInfo = PageInfo(
        mediaUrls = pages.flatMap { it.mediaUrls }.distinct(),
        title = pages.firstNotNullOfOrNull { it.title },
        streamUrls = pages.flatMap { it.streamUrls }.distinct(),
        embedUrls = pages.flatMap { it.embedUrls }.distinct(),
        imageUrl = pages.firstNotNullOfOrNull { it.imageUrl },
        images = pages.flatMap { it.images }.distinctBy { it.url }.take(MAX_IMAGES),
        alternates = pages.flatMap { it.alternates }.toSet(),
        titles = pages.fold(emptyMap()) { all, p -> p.titles + all },
    )

    /** Collects the page's pictures in order, each once and at its largest. */
    private class ImageCollector(private val base: HttpUrl?) {
        private val found = LinkedHashMap<String, PageImage>()
        private var link: String? = null
        private var linkUsed = false
        private var picture: MutableList<Pair<String, Double>>? = null

        fun openLink(href: String?) {
            closeLink()
            // `/wiki/File:x.jpg` is a page about the picture, not the picture.
            link = href?.takeIf { extension(it) in imageExtensions && ':' !in it.substringAfterLast('/') }
        }

        /** A link to a picture with only words in it, as in a folder listing. */
        fun closeLink() {
            link?.takeUnless { linkUsed }?.let { add(it, it, null) }
            link = null
            linkUsed = false
        }

        fun openPicture() { picture = mutableListOf() }
        fun closePicture() { picture = null }
        fun pictureSource(attrs: Map<String, String>) { picture?.addAll(candidates(attrs)) }

        fun image(attrs: Map<String, String>) {
            val small = listOf("width", "height").any { key -> attrs[key]?.trim()?.removeSuffix("px")?.toIntOrNull()?.let { it < MIN_IMAGE_EDGE } == true }
            val full = link
            if (full != null) linkUsed = true
            if (small && full == null) return
            val plain = lazySources.firstNotNullOfOrNull { attrs[it]?.takeIf(::usable) } ?: attrs["src"]?.takeIf(::usable)
            val sized = candidates(attrs) + picture.orEmpty()
            val largest = full ?: sized.filter { it.second > 0 }.maxByOrNull { it.second }?.first ?: plain ?: sized.firstOrNull()?.first ?: return
            // Any version of 200 pixels or more will do in the list; else the one the page shows.
            val preview = sized.filter { it.second >= 200 }.minByOrNull { it.second }?.first ?: plain ?: largest
            add(largest, preview, attrs["alt"]?.let(::plainText)?.take(80))
        }

        private fun candidates(attrs: Map<String, String>): List<Pair<String, Double>> =
            listOf("data-srcset", "data-lazy-srcset", "srcset").firstNotNullOfOrNull { attrs[it]?.takeIf(String::isNotBlank) }
                ?.let { set -> srcsetRegex.findAll(unescape(set)).map { it.groupValues[1] to (it.groupValues[2].toDoubleOrNull() ?: 0.0) } }
                ?.filter { usable(it.first) }?.toList().orEmpty()

        private fun usable(url: String) = url.isNotBlank() && !url.trim().startsWith("data:")

        private fun add(raw: String, preview: String, alt: String?) {
            val url = clean(base, listOf(raw)).firstOrNull()?.substringBefore('#') ?: return
            if (extension(url) in setOf("svg", "ico") || nonPicture.containsMatchIn(url.substringBefore('?').substringAfter("://").substringAfter('/', ""))) return
            if (found.size < MAX_IMAGES) found.getOrPut(url) { PageImage(url, clean(base, listOf(preview)).firstOrNull() ?: url, alt) }
        }

        /** Everything collected, then the [extra] pictures the page names in its metadata. */
        fun result(extra: List<String>): List<PageImage> {
            closeLink()
            extra.forEach { add(it, it, null) }
            return found.values.toList()
        }
    }

    /** Videos and images in the page's JSON-LD (`VideoObject`, `ImageObject`), wherever they are nested. */
    private class Structured(private val base: HttpUrl?) {
        val videos = mutableListOf<String>()
        val embeds = mutableListOf<String>()
        val images = mutableListOf<String>()
        val titles = mutableMapOf<String, String>()

        fun read(json: String) {
            runCatching { lenient.parseToJsonElement(json.trim()) }.getOrNull()?.let { walk(it, 0) }
        }

        private fun walk(element: JsonElement, depth: Int) {
            if (depth > 20) return
            when (element) {
                is JsonArray -> element.forEach { walk(it, depth + 1) }
                is JsonObject -> {
                    val types = when (val t = element["@type"]) {
                        is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.content }
                        is JsonPrimitive -> listOf(t.content)
                        else -> emptyList()
                    }
                    if ("VideoObject" in types) {
                        val content = element.text("contentUrl")?.also(videos::add)
                        val embed = element.text("embedUrl")?.also { if (content == null) embeds.add(it) }
                        val name = element.text("name")?.let(::plainText)
                        if (name != null) clean(base, listOfNotNull(content, embed)).forEach { titles[it] = name }
                    } else if ("ImageObject" in types) {
                        // A page's logo is an ImageObject too.
                        element.text("contentUrl")?.let(images::add)
                    }
                    element.values.forEach { walk(it, depth + 1) }
                }
                is JsonPrimitive -> Unit
            }
        }

        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
    }

    private val lenient = Json { isLenient = true }

    private fun plainText(raw: String): String? = unescape(raw).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotBlank() }

    private fun extension(url: String): String =
        url.trim().substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /** HLS/DASH manifest by URL (path extension). */
    fun isManifest(url: String): Boolean {
        val ext = extension(url)
        return ext == "m3u8" || ext == "mpd"
    }

    /** HLS/DASH manifest by Content-Type. */
    fun isManifestType(mime: String?): Boolean =
        mime?.lowercase()?.substringBefore(';')?.trim() in streamTypes

    private val templateMarks = listOf("\${", "{{", "<%")

    private fun clean(base: okhttp3.HttpUrl?, raw: List<String>): List<String> = raw
        .map { unescape(it.trim()) }
        .filter { it.isNotBlank() && !it.startsWith("blob:") && !it.startsWith("data:") && !it.startsWith("javascript:") }
        // Left over from a script's template, not an address.
        .filter { raw -> templateMarks.none { it in raw } }
        .mapNotNull { r -> base?.resolve(r)?.toString() ?: r.toHttpUrlOrNull()?.toString() }
        .filter { it.startsWith("http://") || it.startsWith("https://") }
        .distinct()

    private fun unescape(s: String) = s
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")
}
