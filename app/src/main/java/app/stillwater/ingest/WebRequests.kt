package app.stillwater.ingest

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * Requests for pages, and for the files found on them, as a browser on this phone would send them. Many sites answer
 * 403 to an unknown client, or to a file asked for without the page it is on.
 */
class WebRequests(private val userAgent: () -> String? = { null }) {
    /** A GET for [url]; [referer] is the page it was found on. */
    fun request(url: String, referer: String? = null): Request.Builder = Request.Builder().url(url).apply {
        userAgent()?.takeIf { it.isNotBlank() }?.let { header("User-Agent", it) }
        refererFor(url, referer)?.let { header("Referer", it) }
    }

    companion object {
        const val MAX_HTML_BYTES = 5L * 1024 * 1024

        /** What a browser sends: no fragment or sign-in details, only the site for another site, nothing from https to http. */
        fun refererFor(url: String, page: String?): String? {
            val from = page?.toHttpUrlOrNull() ?: return null
            val to = url.toHttpUrlOrNull() ?: return null
            if (from.isHttps && !to.isHttps) return null
            val clean = from.newBuilder().username("").password("").fragment(null)
            val sameSite = from.host == to.host && from.port == to.port && from.scheme == to.scheme
            return (if (sameSite) clean else clean.encodedPath("/").query(null)).build().toString()
        }
    }
}
