package app.stillwater.ai.workspace

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

@Serializable
internal data class SandboxHttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

@Serializable
internal data class SandboxHttpResult(
    val status: Int? = null,
    val headers: Map<String, List<String>> = emptyMap(),
    val body: String = "",
    val error: String? = null,
)

/**
 * A dedicated client with no connection keys, cookies or browser data. It makes any valid request it is
 * given: whether code may use the network is decided before, by the chat's sandbox (`SandboxCall`).
 */
internal class SandboxHttp {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun request(input: SandboxHttpRequest): SandboxHttpResult {
        val url = input.url.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
            ?: return SandboxHttpResult(error = "Use an HTTP or HTTPS URL.")
        val method = input.method.uppercase()
        if (method !in methods || input.headers.keys.any { it.lowercase() in managedHeaders }) {
            return SandboxHttpResult(error = "Invalid HTTP method or headers.")
        }
        val body = input.body?.toRequestBody() ?: if (method in bodyRequired) "".toRequestBody() else null
        val request = try {
            Request.Builder().url(url).method(method, body).apply {
                input.headers.forEach { (key, value) -> header(key, value) }
            }.build()
        } catch (_: IllegalArgumentException) {
            return SandboxHttpResult(error = "Invalid HTTP method, headers or body.")
        }
        return suspendCancellableCoroutine { result ->
            val call = client.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resume(SandboxHttpResult(error = "Couldn't reach the HTTP server."))
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use {
                            val preview = it.peekBody(MAX_RESPONSE + 1)
                            if (preview.contentLength() > MAX_RESPONSE) {
                                SandboxHttpResult(error = "The HTTP response exceeded 256 KiB.")
                            } else {
                                SandboxHttpResult(it.code, it.headers.toMultimap(), preview.string())
                            }
                        }
                    } catch (_: IOException) {
                        SandboxHttpResult(error = "Couldn't read the HTTP response.")
                    }
                    result.resume(reply)
                }
            })
        }
    }

    private companion object {
        const val MAX_RESPONSE = 256L * 1024
        val methods = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
        val bodyRequired = setOf("POST", "PUT", "PATCH")
        val managedHeaders = setOf(
            "connection", "content-length", "host", "keep-alive", "proxy-authenticate",
            "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade",
        )
    }
}
