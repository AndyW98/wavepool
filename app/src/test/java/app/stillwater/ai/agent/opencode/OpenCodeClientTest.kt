package app.stillwater.ai.agent.opencode

import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeClientTest {
    @Test fun `session and prompt IDs stay stable across retries and permission is scoped to the session`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(MockResponse.Builder().body("""{"data":[]}""").build())
            repeat(2) { server.enqueue(MockResponse.Builder().body("""{"data":{"id":"ses_test"}}""").build()) }
            repeat(2) { server.enqueue(MockResponse.Builder().body("""{"data":{"id":"msg_test"}}""").build()) }
            server.enqueue(MockResponse.Builder().code(204).build())

            val client = OpenCodeClient(server.url("/").toString(), OkHttpClient()) { "test-password" }
            client.verifyHost()
            repeat(2) { assertEquals("ses_test", client.openSession("ses_test")) }
            repeat(2) { client.prompt("ses_test", "msg_test", "Hello", steer = false) }
            client.resolvePermission("ses_test", "per_test", allow = true)

            assertNull(server.takeRequest().headers["Authorization"])
            assertEquals(Credentials.basic("opencode", "test-password"), server.takeRequest().headers["Authorization"])
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("/api/session", request.target)
                assertEquals("ses_test", Json.parseToJsonElement(request.body!!.utf8()).jsonObject["id"]?.jsonPrimitive?.content)
            }
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("/api/session/ses_test/prompt", request.target)
                val payload = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
                assertEquals("msg_test", payload["id"]?.jsonPrimitive?.content)
                assertEquals("queue", payload["delivery"]?.jsonPrimitive?.content)
            }
            val permission = server.takeRequest()
            assertEquals("/api/session/ses_test/permission/per_test/reply", permission.target)
            assertEquals("once", Json.parseToJsonElement(permission.body!!.utf8()).jsonObject["decision"]?.jsonPrimitive?.content)
        }
    }

    @Test fun `a host that accepts anonymous calls is refused before credentials are sent`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            server.enqueue(MockResponse.Builder().body("""{"data":[]}""").build())
            val client = OpenCodeClient(server.url("/").toString(), OkHttpClient()) { error("Must not load credentials") }
            val failure = runCatching { client.verifyHost() }.exceptionOrNull()
            assertTrue(failure is AiProviderException)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `a permission from another session is rejected before it reaches approval UI`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(MockResponse.Builder().body("""{"data":[]}""").build())
            server.enqueue(MockResponse.Builder().body("""
                {"data":[{"id":"per_test","sessionID":"ses_other","action":"edit","resources":["file.txt"]}]}
            """.trimIndent()).build())
            val client = OpenCodeClient(server.url("/").toString(), OkHttpClient()) { "test-password" }
            assertTrue(runCatching { client.openSession("ses_test") }.exceptionOrNull() is AiProviderException)
            assertEquals(0, server.requestCount)
            client.verifyHost()
            assertTrue(runCatching { client.pendingPermissions("ses_test") }.exceptionOrNull() is AiProviderException)
        }
    }

    @Test fun `the event stream exposes only the selected session and supported event kinds`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(MockResponse.Builder().body("""{"data":[]}""").build())
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                """
                event: session.text.delta
                data: {"type":"session.text.delta","data":{"sessionID":"ses_other","delta":"other chat"}}

                event: credential.updated
                data: {"type":"credential.updated","data":{"sessionID":"ses_test"}}

                event: session.text.delta
                data: {"id":"event_1","type":"session.text.delta","data":{"sessionID":"ses_test","delta":"Hello"}}

                event: session.idle
                data: {"id":"event_2","type":"session.idle","data":{"sessionID":"ses_test"}}


                """.trimIndent(),
            ).build())
            val client = OpenCodeClient(server.url("/").toString(), OkHttpClient()) { "test-password" }
            client.verifyHost()
            val events = withTimeout(5_000) { client.events("ses_test").toList() }
            assertEquals(listOf("session.text.delta", "session.idle"), events.map { it.type })
            assertEquals("Hello", events.first().data["delta"]?.jsonPrimitive?.content)
        }
    }

    @Test fun `remote cleartext and credentials in the URL are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenCodeClient("http://192.168.1.10:4096", OkHttpClient()) { "test-password" }
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenCodeClient("https://opencode:password@host.example.com", OkHttpClient()) { "test-password" }
        }
    }

    @Test fun `requests do not follow redirects to another host`() = runBlocking {
        MockWebServer().apply { start() }.use { host ->
            MockWebServer().apply { start() }.use { redirected ->
                host.enqueue(MockResponse.Builder().code(401).build())
                host.enqueue(MockResponse.Builder().body("""{"data":[]}""").build())
                host.enqueue(MockResponse.Builder().code(302).addHeader("Location", redirected.url("/")).build())
                val client = OpenCodeClient(host.url("/").toString(), OkHttpClient()) { "test-password" }
                client.verifyHost()
                val failure = runCatching { client.openSession("ses_test") }.exceptionOrNull()
                assertTrue(failure is AiProviderException)
                assertEquals(0, redirected.requestCount)
            }
        }
    }
}
