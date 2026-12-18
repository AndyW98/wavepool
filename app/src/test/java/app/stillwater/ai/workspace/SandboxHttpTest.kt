package app.stillwater.ai.workspace

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SandboxHttpTest {
    @Test fun `an allowed request sends its body and receives the status and text without retaining cookies`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(201).addHeader("Set-Cookie", "session=test").body("created").build())
            server.enqueue(MockResponse.Builder().body("found").build())
            val http = SandboxHttp()
            val url = server.url("/endpoint").toString()

            val post = http.request(SandboxHttpRequest(url, "POST", mapOf("Content-Type" to "text/plain"), "hello"))
            assertEquals(201, post.status)
            assertEquals("created", post.body)
            assertEquals(listOf("session=test"), post.headers["set-cookie"])
            assertEquals("found", http.request(SandboxHttpRequest(url)).body)

            val first = server.takeRequest()
            assertEquals("POST", first.method)
            assertEquals("hello", first.body?.utf8())
            assertEquals("text/plain", first.headers["Content-Type"])
            assertNull(first.headers["Authorization"])
            val second = server.takeRequest()
            assertEquals("GET", second.method)
            assertNull(second.headers["Cookie"])
        }
    }

    @Test fun `non-web addresses, bad methods and managed headers never issue a request`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val http = SandboxHttp()
            val url = server.url("/endpoint").toString()
            assertNotNull(http.request(SandboxHttpRequest("file:///some/path")).error)
            assertNotNull(http.request(SandboxHttpRequest(url, method = "CONNECT")).error)
            assertNotNull(http.request(SandboxHttpRequest(url, headers = mapOf("Host" to "another.test"))).error)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `a redirect reaches no second destination and proxy headers are rejected`() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                first.start()
                second.start()
                first.enqueue(MockResponse.Builder().code(307).addHeader("Location", second.url("/elsewhere")).build())
                val http = SandboxHttp()
                val url = first.url("/start").toString()

                assertEquals(307, http.request(SandboxHttpRequest(url)).status)
                assertEquals(0, second.requestCount)
                val proxy = SandboxHttpRequest(url, headers = mapOf("Proxy-Authorization" to "Basic test"))
                assertNotNull(http.request(proxy).error)
                assertEquals(1, first.requestCount)
            }
        }
    }

    @Test fun `oversize responses are rejected without delivering a partial body`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("x".repeat(256 * 1024 + 1)).build())
            val response = SandboxHttp().request(SandboxHttpRequest(server.url("/").toString()))
            assertEquals("", response.body)
            assertEquals("The HTTP response exceeded 256 KiB.", response.error)
        }
    }
}
