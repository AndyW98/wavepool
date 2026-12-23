package app.stillwater.ingest

/** A page after its scripts ran. */
data class LoadedPage(
    val url: String,
    /** The page's elements as they are now, with each picture's real size as its `width` and `height`. */
    val html: String,
    /** Videos and streams the page or a frame in it asked for, in order. */
    val media: List<Request> = emptyList(),
) {
    data class Request(val url: String, val referer: String?)
}

/** Loads a page and runs its scripts, for pages that build their player or gallery that way. */
interface PageLoader {
    /** Null when the page can't be loaded, or this phone can't load it in isolation. */
    suspend fun load(url: String): LoadedPage?
}
