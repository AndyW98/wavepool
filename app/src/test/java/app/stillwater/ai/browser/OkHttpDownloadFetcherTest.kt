package app.stillwater.ai.browser

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OkHttpDownloadFetcherTest {
    @get:Rule val temp = TemporaryFolder()

    private fun target(): File = temp.newFile()

    @Test fun `a redirect is checked per host and each host gets only its own cookies`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start()
            val first = "http://127.0.0.1:${server.port}/get"
            val second = "http://localhost:${server.port}/file.pdf"
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", second).build())
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "application/pdf; charset=binary")
                    .addHeader("Content-Disposition", "attachment; filename=\"a.pdf\"").body("PDF!").build(),
            )
            val hosts = mutableListOf<String>()
            val file = target()
            val got = OkHttpDownloadFetcher().fetch(
                BrowserDownloadRequest(first, userAgent = "UA/1", cookies = { url -> if ("127.0.0.1" in url) "sid=one" else null }),
                file, 1024,
            ) { host -> hosts += host; null }

            assertEquals(listOf("127.0.0.1", "localhost"), hosts)
            assertEquals(FetchedDownload(second, "attachment; filename=\"a.pdf\"", "application/pdf", 4), got)
            assertEquals("PDF!", file.readText())
            val a = server.takeRequest()
            assertEquals("sid=one", a.headers["Cookie"])
            assertEquals("UA/1", a.headers["User-Agent"])
            val b = server.takeRequest()
            assertNull("the next host never sees the first host's cookies", b.headers["Cookie"])
        }
    }

    @Test fun `a refused host is never requested`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://localhost:${server.port}/x").build())
            try {
                OkHttpDownloadFetcher().fetch(BrowserDownloadRequest("http://127.0.0.1:${server.port}/"), target(), 1024) { host ->
                    if (host == "localhost") "no" else null
                }
                fail("expected a refusal")
            } catch (e: DownloadRefusedException) {
                assertEquals("no", e.message)
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `bodies over the limit, error statuses and non-web URLs are refused`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start()
            val url = server.url("/").toString()
            server.enqueue(MockResponse.Builder().body("x".repeat(100)).build())
            server.enqueue(MockResponse.Builder().code(404).build())
            val fetcher = OkHttpDownloadFetcher()
            suspend fun refusal(raw: String) = try {
                fetcher.fetch(BrowserDownloadRequest(raw), target(), 10) { null }
                null
            } catch (e: DownloadRefusedException) {
                e.message
            }
            assertTrue(refusal(url)!!.contains("bigger than"))
            assertTrue(refusal(url)!!.contains("404"))
            assertTrue(refusal("file:///etc/passwd")!!.contains("HTTP"))
            assertEquals(2, server.requestCount)
        }
    }
}
