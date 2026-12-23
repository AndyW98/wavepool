package app.stillwater.ingest

import app.stillwater.extract.Downloaded
import app.stillwater.extract.LinkExtractor
import app.stillwater.extract.LinkInfo
import app.stillwater.extract.Quality
import app.stillwater.extract.UnsupportedLinkByExtractorException
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PageScanningExtractorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val client = OkHttpClient()

    /** Fake yt-dlp: knows only the URLs in [known]; everything else is "Unsupported URL". */
    private class FakeYtDlp(val known: Map<String, LinkInfo> = emptyMap(), val inspectError: Exception? = null) : LinkExtractor {
        val downloads = mutableListOf<String>()
        override suspend fun inspect(url: String, referer: String?): LinkInfo =
            known[url] ?: throw (inspectError ?: UnsupportedLinkByExtractorException("No video found at that link."))
        override suspend fun download(
            url: String, quality: Quality, outDir: File, baseName: String, subtitleLangs: List<String>, referer: String?, onProgress: suspend (Float?) -> Unit,
        ): Downloaded {
            if (url !in known) throw UnsupportedLinkByExtractorException("No video found at that link.")
            downloads += url
            return Downloaded(File(outDir, "$baseName.mp4").apply { writeText("video") })
        }
        override suspend fun version() = "test"
        override suspend fun update() = false
    }

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.close()

    private fun page(html: String) =
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html; charset=utf-8").body(html).build())

    private fun single(title: String?, url: String) = LinkInfo.Single(title, url, "Uploader", 30.0, null, "Vimeo", listOf(720))

    @Test fun `what yt-dlp recognises is returned unchanged, without fetching the page`() = runTest {
        val url = server.url("/watch").toString()
        val info = single("Known", url)
        assertSame(info, PageScanningExtractor(FakeYtDlp(mapOf(url to info)), client).inspect(url))
        assertEquals(0, server.requestCount)
    }

    @Test fun `a page with one direct file becomes a single video found on the page`() = runTest {
        page("""<title>Garden tour</title><meta property="og:image" content="/t.jpg"><video src="/media/tour.mp4"></video>""")
        val url = server.url("/blog/tour").toString()
        val info = PageScanningExtractor(FakeYtDlp(), client).inspect(url) as LinkInfo.Single
        assertEquals("Garden tour", info.title)
        assertEquals(url, info.webpageUrl)
        assertEquals(PageScanningExtractor.SITE, info.site)
        assertEquals(server.url("/t.jpg").toString(), info.thumbnailUrl)
    }

    @Test fun `a page with several videos becomes a list found on the page`() = runTest {
        page(
            """
            <title>Trip</title>
            <video src="/a.mp4"></video>
            <source src="/b/master.m3u8" type="application/x-mpegURL">
            <iframe src="https://player.vimeo.com/video/42"></iframe>
            """.trimIndent(),
        )
        val info = PageScanningExtractor(FakeYtDlp(), client).inspect(server.url("/trip").toString()) as LinkInfo.Playlist
        assertTrue(info.foundOnPage)
        assertEquals(
            listOf(server.url("/a.mp4").toString(), server.url("/b/master.m3u8").toString(), "https://player.vimeo.com/video/42"),
            info.entries.map { it.url },
        )
        assertEquals(listOf("Trip (1)", "Trip (2)", "Trip (3)"), info.entries.map { it.title })
    }

    @Test fun `a single embed is described by yt-dlp, keeping the page title if it has none`() = runTest {
        page("""<title>My post</title><iframe src="https://player.vimeo.com/video/7"></iframe>""")
        val embed = "https://player.vimeo.com/video/7"
        val ex = PageScanningExtractor(FakeYtDlp(mapOf(embed to single(null, embed))), client)
        val info = ex.inspect(server.url("/post").toString()) as LinkInfo.Single
        assertEquals("My post", info.title)
        assertEquals(listOf(720), info.heights) // from yt-dlp, so quality choices still work
    }

    @Test fun `yt-dlp's own error is kept when the page has no video either`() = runTest {
        page("<title>Nothing here</title><p>text</p>")
        val err = IOException("Unable to extract video data")
        val e = runCatching {
            PageScanningExtractor(FakeYtDlp(inspectError = err), client).inspect(server.url("/x").toString())
        }.exceptionOrNull()
        assertSame(err, e)
    }

    @Test fun `downloading a page yt-dlp rejects uses its stream through yt-dlp`() = runTest {
        page("""<source src="/hls/index.m3u8" type="application/vnd.apple.mpegurl">""")
        val stream = server.url("/hls/index.m3u8").toString()
        val yt = FakeYtDlp(mapOf(stream to single("S", stream)))
        val out = PageScanningExtractor(yt, client).download(server.url("/live").toString(), Quality.BEST, tmp.root, "v1") {}
        assertEquals(listOf(stream), yt.downloads)
        assertTrue(out.video.exists())
    }

    @Test fun `downloading a page with only direct files is left to plain http`() = runTest {
        page("""<video src="/a.mp4"></video>""")
        val e = runCatching {
            PageScanningExtractor(FakeYtDlp(), client).download(server.url("/p").toString(), Quality.BEST, tmp.root, "v2") {}
        }.exceptionOrNull()
        assertTrue(e is UnsupportedLinkByExtractorException) // SmartLinkAcquirer then uses HttpLinkAcquirer
    }

    private fun loader(html: String, media: List<LoadedPage.Request> = emptyList()) = object : PageLoader {
        override suspend fun load(url: String) = LoadedPage(url, html, media)
    }

    /** Answers by path, so order doesn't matter. */
    private fun pages(vararg html: Pair<String, String>) {
        val byPath = html.toMap()
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                byPath[request.url.encodedPath]?.let { MockResponse.Builder().addHeader("Content-Type", "text/html").body(it).build() }
                    ?: MockResponse.Builder().code(404).build()
        }
    }

    @Test fun `images come with the video, unselected, and on their own, selected`() = runTest {
        page("""<title>Trip</title><video src="/a.mp4"></video><img src="/1.jpg" alt="Pier"><img src="/2.jpg">""")
        val url = server.url("/trip").toString()
        val both = PageScanningExtractor(FakeYtDlp(), client).inspect(url) as LinkInfo.Playlist
        assertEquals(listOf("Trip", "Pier", "Trip (image 2)"), both.entries.map { it.title })
        assertEquals(listOf(true, false, false), both.entries.map { it.suggested })
        assertTrue(both.entries.all { it.referer == url })

        page("""<img src="/1.jpg">""")
        val only = PageScanningExtractor(FakeYtDlp(), client).inspect(url) as LinkInfo.Playlist
        assertEquals(listOf(LinkInfo.MediaType.IMAGE to true), only.entries.map { it.media to it.suggested })
    }

    @Test fun `a site's own reason isn't hidden by the page's images`() = runTest {
        page("""<img src="/1.jpg">""")
        val err = IOException("Private video")
        assertSame(err, runCatching { PageScanningExtractor(FakeYtDlp(inspectError = err), client).inspect(server.url("/x").toString()) }.exceptionOrNull())
    }

    @Test fun `a frame that isn't a known player is looked into`() = runTest {
        pages(
            "/post" to """<title>Post</title><iframe src="/frame"></iframe><iframe src="/newsletter"></iframe><video src="/a.mp4"></video>""",
            "/frame" to """<title>Inside</title><video src="/inner.mp4"></video>""",
            "/newsletter" to "<form></form>",
        )
        val info = PageScanningExtractor(FakeYtDlp(), client).inspect(server.url("/post").toString()) as LinkInfo.Playlist
        assertEquals(listOf("/a.mp4", "/inner.mp4", "/newsletter").map { server.url(it).toString() }, info.entries.map { it.url })
        assertEquals(listOf(true, true, false), info.entries.map { it.suggested })
        assertEquals(server.url("/frame").toString(), info.entries[1].referer)
    }

    @Test fun `a frame that never answers doesn't hold up the rest`() = runTest {
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                if (request.url.encodedPath == "/slow") MockResponse.Builder().headersDelay(30, java.util.concurrent.TimeUnit.SECONDS).build()
                else MockResponse.Builder().addHeader("Content-Type", "text/html").body("""<video src="/a.mp4"></video><iframe src="/slow"></iframe>""").build()
        }
        val started = System.nanoTime()
        val info = PageScanningExtractor(FakeYtDlp(), client, scanTimeoutMillis = 500).inspect(server.url("/p").toString()) as LinkInfo.Playlist
        assertEquals(listOf(true, false), info.entries.map { it.suggested })
        assertTrue(System.nanoTime() - started < 10_000_000_000)
    }

    @Test fun `looking closer adds what the page asked for once its scripts ran`() = runTest {
        pages("/app" to "<title>App</title><div id=root></div>")
        val live = loader("""<img src="/late.jpg" width="900" height="600">""", listOf(LoadedPage.Request("https://cdn.example/live.m3u8", "https://frame.example/")))
        val ex = PageScanningExtractor(FakeYtDlp(), client, loader = live)
        val url = server.url("/app").toString()
        assertTrue(runCatching { ex.inspect(url) }.exceptionOrNull() is UnsupportedLinkByExtractorException)
        val info = ex.lookCloser(url) as LinkInfo.Playlist
        assertTrue(info.foundOnPage)
        assertEquals(listOf("https://cdn.example/live.m3u8", server.url("/late.jpg").toString()), info.entries.map { it.url })
        assertEquals(listOf("https://frame.example/", url), info.entries.map { it.referer })
        assertEquals("App (1)", info.entries.first().title)
    }

    @Test fun `looking closer puts yt-dlp's video first and leaves the rest unselected`() = runTest {
        val url = server.url("/watch").toString()
        pages("/watch" to """<video src="/a.mp4"></video><img src="/1.jpg">""")
        val info = PageScanningExtractor(FakeYtDlp(mapOf(url to single("Known", url))), client).lookCloser(url) as LinkInfo.Playlist
        assertEquals(listOf(true, false, false), info.entries.map { it.suggested })
        assertEquals("Known", info.entries.first().title)
    }

    @Test fun `looking closer at an empty page says so`() = runTest {
        pages("/x" to "<p>text</p>")
        val e = runCatching { PageScanningExtractor(FakeYtDlp(), client).lookCloser(server.url("/x").toString()) }.exceptionOrNull()
        assertEquals("No videos or images found on that page.", e?.message)
    }

    @Test fun `a link to an image is an image`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body("x").build())
        val info = PageScanningExtractor(FakeYtDlp(), client).inspect(server.url("/boat.jpg").toString()) as LinkInfo.Single
        assertEquals(LinkInfo.MediaType.IMAGE, info.media)
        assertEquals("boat", info.title)
    }

    @Test fun `the browser's name is sent and a page is only named where a browser would`() = runTest {
        page("<p></p>")
        runCatching { PageScanningExtractor(FakeYtDlp(), client, web = WebRequests { "Phone/1" }).inspect(server.url("/x").toString()) }
        assertEquals("Phone/1", server.takeRequest().headers["User-Agent"])
        assertEquals("https://a.example/p?q=1", WebRequests.refererFor("https://a.example/v.mp4", "https://me:pw@a.example/p?q=1#top"))
        assertEquals("https://a.example/", WebRequests.refererFor("https://cdn.example/v.mp4", "https://a.example/p?q=1"))
        assertEquals(null, WebRequests.refererFor("http://cdn.example/v.mp4", "https://a.example/p"))
        assertEquals(null, WebRequests.refererFor("https://cdn.example/v.mp4", null))
    }

    @Test fun `only whole videos and stream lists count as media requests`() {
        assertTrue(WebViewPageLoader.isMedia("https://c.example/a/master.m3u8?t=1"))
        assertTrue(!WebViewPageLoader.isMedia("https://c.example/a/seg-1.ts") && !WebViewPageLoader.isMedia("https://c.example/a.mp4.js"))
    }
}
