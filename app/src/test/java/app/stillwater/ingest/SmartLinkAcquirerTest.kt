package app.stillwater.ingest

import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.StorageMode
import app.stillwater.extract.LinkExtractor
import app.stillwater.extract.LinkInfo
import app.stillwater.extract.Quality
import app.stillwater.extract.UnsupportedLinkByExtractorException
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SmartLinkAcquirerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var storage: LibraryStorage
    private val client = OkHttpClient()
    private val bytes = ByteArray(50_000) { (it % 200).toByte() }

    /** Fake yt-dlp: writes [bytes] as <baseName>.webm and records calls. */
    private inner class FakeExtractor(
        val info: LinkInfo? = null,
        val fail: Exception? = null,
    ) : LinkExtractor {
        val downloads = mutableListOf<Pair<String, Quality>>()
        var subtitleRequest: List<String> = emptyList()
        override suspend fun inspect(url: String, referer: String?) = info ?: throw IOException("no info")
        override suspend fun download(
            url: String, quality: Quality, outDir: File, baseName: String, subtitleLangs: List<String>, referer: String?, onProgress: suspend (Float?) -> Unit,
        ): app.stillwater.extract.Downloaded {
            fail?.let { throw it }
            downloads += url to quality
            subtitleRequest = subtitleLangs
            onProgress(0.5f); onProgress(0.501f); onProgress(1f)
            val subs = subtitleLangs.associateWith { File(outDir, "$baseName.$it.srt").apply { writeText("1\n00:00:00,000 --> 00:00:01,000\n$it\n") } }
            return app.stillwater.extract.Downloaded(File(outDir, "$baseName.webm").apply { writeBytes(bytes) }, subs)
        }
        override suspend fun version() = "test"
        override suspend fun update() = false
    }

    @Before fun setUp() { server.start(); storage = LibraryStorage(tmp.root) }
    @After fun tearDown() = server.close()

    private fun acquirer(ex: LinkExtractor?) = SmartLinkAcquirer(HttpLinkAcquirer(client, storage), ex, client, storage)

    @Test fun `direct media skips the extractor`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "video/mp4").build()) // HEAD
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "video/mp4").body(Buffer().write(bytes)).build())
        val ex = FakeExtractor()
        val a = acquirer(ex).acquire(AcquireJob("v1", server.url("/clip.mp4").toString(), StorageMode.MANAGED, null)) {}
        assertTrue(ex.downloads.isEmpty())
        assertArrayEquals(bytes, storage.resolve((a.location as MediaLocation.Managed).relativePath).readBytes())
    }

    @Test fun `pages go through the extractor with the requested quality, title and site thumbnail`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").build()) // HEAD
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body("JPEGDATA").build()) // thumbnail
        val info = LinkInfo.Single("How tides work", "https://site/watch", "Ocean", 212.0, server.url("/t.jpg").toString(), "Youtube", listOf(1080))
        val ex = FakeExtractor(info)
        val progress = mutableListOf<Float?>()
        val a = acquirer(ex).acquire(
            AcquireJob("v2", server.url("/watch?v=1").toString(), StorageMode.MANAGED, 4, quality = "P720"),
        ) { progress += it }

        assertEquals(Quality.P720, ex.downloads.single().second)
        assertEquals("library/f4/v2.webm", (a.location as MediaLocation.Managed).relativePath)
        assertEquals("video/webm", a.mimeType)
        assertEquals("How tides work", a.titleHint)
        assertTrue(a.wroteThumbnail)
        assertEquals("JPEGDATA", storage.thumbnailFile("v2").readText())
        assertEquals(listOf(0.5f, 1f), progress) // throttled to whole-percent changes
    }

    @Test fun `subtitles are requested and stored with the video`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").build()) // HEAD
        val ex = FakeExtractor(LinkInfo.Single("T", "u", null, null, null, null, emptyList()))
        acquirer(ex).acquire(AcquireJob("v9", server.url("/w").toString(), StorageMode.MANAGED, null, subtitleLangs = listOf("de", "en"))) {}
        assertEquals(listOf("de", "en"), ex.subtitleRequest)
        assertEquals(setOf("de", "en"), storage.subtitles("v9").keys)
        assertTrue(storage.subtitles("v9").getValue("de").readText().contains("de"))
    }

    @Test fun `unsupported by the extractor falls back to the built-in page parser`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").build()) // HEAD
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").body("""<meta property="og:video" content="/v.mp4">""").build())
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "video/mp4").body(Buffer().write(bytes)).build())
        val ex = FakeExtractor(fail = UnsupportedLinkByExtractorException("No video found at that link."))
        val a = acquirer(ex).acquire(AcquireJob("v3", server.url("/page").toString(), StorageMode.MANAGED, null)) {}
        assertEquals("library/unsorted/v3.mp4", (a.location as MediaLocation.Managed).relativePath)
    }

    @Test fun `other extractor errors are reported as-is`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").build())
        val ex = FakeExtractor(fail = IOException("Video unavailable. This video is private"))
        val e = runCatching {
            acquirer(ex).acquire(AcquireJob("v4", server.url("/watch").toString(), StorageMode.MANAGED, null)) {}
        }.exceptionOrNull()
        assertEquals("Video unavailable. This video is private", e?.message)
    }

    @Test fun `a direct PDF link skips the extractor`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/pdf").build()) // HEAD
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/pdf").body(Buffer().write(bytes)).build())
        val ex = FakeExtractor()
        val a = acquirer(ex).acquire(AcquireJob("p1", server.url("/papers/score").toString(), StorageMode.MANAGED, null)) {}
        assertTrue(ex.downloads.isEmpty())
        assertEquals("library/unsorted/p1.pdf", (a.location as MediaLocation.Managed).relativePath)
    }

    @Test fun `without an extractor everything uses plain http`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "video/mp4").body(Buffer().write(bytes)).build())
        val a = acquirer(null).acquire(AcquireJob("v5", server.url("/a.mp4").toString(), StorageMode.MANAGED, null)) {}
        assertTrue(a.location is MediaLocation.Managed)
    }

    @Test fun `streaming playlists go to the extractor, not a plain download`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/vnd.apple.mpegurl").build()) // HEAD
        val ex = FakeExtractor(LinkInfo.Single("Live", "u", null, null, null, "Generic", emptyList()))
        val a = acquirer(ex).acquire(AcquireJob("v6", server.url("/hls/master.m3u8").toString(), StorageMode.MANAGED, null)) {}
        assertEquals(server.url("/hls/master.m3u8").toString(), ex.downloads.single().first)
        assertTrue(a.location is MediaLocation.Managed)
    }

    @Test fun `a file picked from a page is asked for with that page`() = runTest {
        val page = server.url("/gallery").toString()
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest) =
                if (request.headers["Referer"] != page) MockResponse.Builder().code(403).build()
                else MockResponse.Builder().addHeader("Content-Type", "image/webp").apply { if (request.method != "HEAD") body("pixels") }.build()
        }
        val job = AcquireJob("i1", server.url("/img/photo.jpg").toString(), StorageMode.MANAGED, null, referer = page)
        val got = acquirer(FakeExtractor()).acquire(job) {}
        assertEquals("image/webp", got.mimeType)
        assertTrue((got.location as MediaLocation.Managed).relativePath.endsWith(".webp"))
    }
}
