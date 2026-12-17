package app.stillwater.ai.connect

import app.stillwater.ai.provider.AiProviderException
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** A PKCE verifier and its S256 challenge (RFC 7636). */
internal data class Pkce(val verifier: String, val challenge: String) {
    companion object {
        fun create(random: SecureRandom = SecureRandom()): Pkce =
            of(base64Url(ByteArray(32).also(random::nextBytes)))

        fun of(verifier: String): Pkce =
            Pkce(verifier, base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))))

        private fun base64Url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

/**
 * OpenRouter's OAuth PKCE sign-in (https://openrouter.ai/docs/guides/overview/auth/oauth): the browser opens
 * OpenRouter's /auth page, the person approves, and OpenRouter redirects to our callback with a code that we
 * exchange for a key on their account. OpenRouter accepts https or localhost callbacks on any port, so while
 * signing in the app listens on 127.0.0.1 only, on a random port, for one request.
 *
 * Device-only: the browser round trip (Chrome reaching the app's loopback port) can't be exercised in tests.
 */
internal class OpenRouterSignIn(
    private val http: OkHttpClient,
    private val authPage: String = "https://openrouter.ai/auth",
    private val exchangeUrl: String = "https://openrouter.ai/api/v1/auth/keys",
) {
    /** One sign-in attempt; [browserUrl] is what to open. */
    inner class Attempt internal constructor(
        val browserUrl: String,
        private val pkce: Pkce,
        private val code: CompletableDeferred<String>,
        private val stop: suspend () -> Unit,
    ) {
        /** Waits for the browser to come back (up to [timeoutMs]), then exchanges the code for a key. */
        suspend fun awaitKey(timeoutMs: Long = 5 * 60_000L): String {
            val received = try {
                withTimeoutOrNull(timeoutMs) { code.await() }
                    ?: throw AiProviderException("Sign-in timed out. Try again, or paste a key instead.")
            } finally {
                stop()
            }
            return exchange(received, pkce.verifier)
        }
    }

    /** Starts listening and returns the attempt; the caller opens [Attempt.browserUrl] and then calls [Attempt.awaitKey]. */
    suspend fun start(pkce: Pkce = Pkce.create(), state: String = Pkce.create().verifier.take(22)): Attempt {
        val code = CompletableDeferred<String>()
        // The scoped Ktor factory parents its application to the receiver. A listener owned by
        // withContext would keep startup suspended until the listener stopped, before awaitKey ever ran.
        val listener = CoroutineScope(Dispatchers.IO)
        val server = listener.embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            routing {
                get(CALLBACK_PATH) {
                    val value = call.request.queryParameters["code"]
                    // OpenRouter returns our state unchanged; anything else isn't the reply to this sign-in.
                    if (value.isNullOrBlank() || call.request.queryParameters["state"] != state) {
                        call.respondText(page("Sign-in didn't finish", "Go back to Wave Pool and try again."), ContentType.Text.Html, HttpStatusCode.BadRequest)
                    } else {
                        code.complete(value)
                        call.respondText(page("Connected", "You can go back to Wave Pool now."), ContentType.Text.Html)
                    }
                }
            }
        }
        val stop: suspend () -> Unit = {
            withContext(Dispatchers.IO + NonCancellable) {
                try {
                    server.stopSuspend(200, 1_000)
                } finally {
                    listener.cancel()
                }
            }
        }
        try {
            return withContext(Dispatchers.IO) {
                server.startSuspend(wait = false)
                val port = server.engine.resolvedConnectors().first().port
                val callback = "http://localhost:$port$CALLBACK_PATH"
                val url = authPage.toHttpUrl().newBuilder()
                    .addQueryParameter("callback_url", callback)
                    .addQueryParameter("code_challenge", pkce.challenge)
                    .addQueryParameter("code_challenge_method", "S256")
                    .addQueryParameter("state", state)
                    .addQueryParameter("key_label", "Wave Pool")
                    .build().toString()
                Attempt(url, pkce, code, stop)
            }
        } catch (e: Exception) {
            runCatching { stop() }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
    }

    /** POSTs the code and verifier; returns the new key. */
    internal suspend fun exchange(code: String, verifier: String): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("code", code)
            put("code_verifier", verifier)
            put("code_challenge_method", "S256")
        }.toString().toRequestBody("application/json".toMediaType())
        val response = try {
            http.newCall(Request.Builder().url(exchangeUrl).post(body).build()).execute()
        } catch (_: java.io.IOException) {
            throw AiProviderException("Couldn't reach OpenRouter. Check your connection and try again.")
        }
        response.use {
            val text = it.body.string()
            if (!it.isSuccessful) throw AiProviderException("OpenRouter didn't accept the sign-in (${it.code}). Try again.")
            runCatching { Json.parseToJsonElement(text).jsonObject["key"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                ?.takeIf { key -> key.isNotBlank() }
                ?: throw AiProviderException("OpenRouter's reply had no key. Try again, or paste a key instead.")
        }
    }

    companion object {
        const val CALLBACK_PATH = "/callback"

        private fun page(title: String, text: String) = """<!doctype html><html><head><meta charset="utf-8">
            |<meta name="viewport" content="width=device-width,initial-scale=1"><title>$title</title></head>
            |<body style="font-family:sans-serif;padding:32px;text-align:center"><h1>$title</h1><p>$text</p></body></html>""".trimMargin()
    }
}
