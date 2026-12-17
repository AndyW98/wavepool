package app.stillwater.ai.connect

import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Socket

class OpenRouterSignInTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.close()

    @Test fun `PKCE matches the RFC 7636 example`() {
        val pkce = Pkce.of("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", pkce.challenge)
        val fresh = Pkce.create()
        assertEquals(43, fresh.verifier.length)
        assertTrue(fresh.verifier.none { it == '=' || it == '+' || it == '/' })
    }

    @Test(timeout = 20_000) fun `the browser comes back to localhost and the code is exchanged for a key`() = runBlocking {
        server.enqueue(MockResponse.Builder().body("""{"key":"sk-or-v1-new","user_id":"u1"}""").build())
        val signIn = OpenRouterSignIn(http, authPage = "https://openrouter.example/auth", exchangeUrl = server.url("/api/v1/auth/keys").toString())
        val attempt = signIn.start(Pkce.of("verifier-123"), state = "s1")
        val url = attempt.browserUrl.toHttpUrl()
        assertEquals("s1", url.queryParameter("state"))
        assertEquals("Wave Pool", url.queryParameter("key_label"))
        assertEquals("openrouter.example", url.host)
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(Pkce.of("verifier-123").challenge, url.queryParameter("code_challenge"))
        val callback = url.queryParameter("callback_url")!!.toHttpUrl()
        assertEquals("localhost", callback.host)
        assertEquals("/callback", callback.encodedPath)

        val key = async { attempt.awaitKey(timeoutMs = 10_000) }
        // What the browser does after the person approves (127.0.0.1: the listener binds there).
        val base = callback.newBuilder().host("127.0.0.1").addQueryParameter("code", "abc")
        val forged = http.newCall(Request.Builder().url(base.build()).build()).execute()
        assertEquals("a reply without our state is ignored", 400, forged.code)
        forged.close()
        val page = http.newCall(Request.Builder().url(base.addQueryParameter("state", "s1").build()).build()).execute()
        assertEquals(200, page.code)
        page.close()
        assertEquals("sk-or-v1-new", key.await())

        val sent = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals("abc", sent["code"]!!.jsonPrimitive.content)
        assertEquals("verifier-123", sent["code_verifier"]!!.jsonPrimitive.content)
        assertEquals("S256", sent["code_challenge_method"]!!.jsonPrimitive.content)
    }

    @Test fun `a refused exchange is reported in plain words`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(400).body("""{"error":"bad"}""").build())
        val signIn = OpenRouterSignIn(http, exchangeUrl = server.url("/k").toString())
        try {
            signIn.exchange("c", "v")
            fail()
        } catch (e: AiProviderException) {
            assertTrue(e.message!!.contains("didn't accept"))
        }
    }

    @Test(timeout = 10_000) fun `no browser return times out and stops listening`() = runBlocking {
        val attempt = OpenRouterSignIn(http).start()
        val port = attempt.browserUrl.toHttpUrl().queryParameter("callback_url")!!.toHttpUrl().port
        try {
            attempt.awaitKey(timeoutMs = 50)
            fail()
        } catch (e: AiProviderException) {
            assertTrue(e.message!!.contains("timed out"))
        }
        assertListenerClosed(port)
    }

    @Test(timeout = 10_000) fun `cancelling the wait closes the listener`() = runBlocking {
        val attempt = OpenRouterSignIn(http).start()
        val port = attempt.browserUrl.toHttpUrl().queryParameter("callback_url")!!.toHttpUrl().port
        val wait = async(start = CoroutineStart.UNDISPATCHED) { attempt.awaitKey() }
        wait.cancelAndJoin()
        assertListenerClosed(port)
    }

    private fun assertListenerClosed(port: Int) {
        val reachable = runCatching {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1_000) }
        }.isSuccess
        assertTrue("the listener should be closed", !reachable)
    }
}
