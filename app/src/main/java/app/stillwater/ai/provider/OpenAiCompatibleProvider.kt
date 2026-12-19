package app.stillwater.ai.provider

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Talks to any server that follows the OpenAI Chat Completions API. [apiKey] is read per request. */
class OpenAiCompatibleProvider(
    http: OkHttpClient,
    baseUrl: String,
    private val apiKey: () -> String?,
) : AiProvider {
    private val base = baseUrl.trimEnd('/')
    private val client = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun request(path: String) = Request.Builder().url("$base/$path").apply {
        apiKey()?.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") }
    }

    override suspend fun listModels(): List<String> = modelCatalog().map { it.id }

    override suspend fun modelCatalog(): List<AiModel> = withContext(Dispatchers.IO) {
        val call = client.newCall(request("models").get().build())
        suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(AiProviderException(UNREACHABLE))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val models = response.use {
                            if (!it.isSuccessful) {
                                val body = runCatching { it.body.string() }.getOrNull()
                                throw AiProviderException(failureText(it.code, body, modelCall = false))
                            }
                            val body = it.body.string()
                            try {
                                parseModelCatalog(body)
                            } catch (_: IllegalArgumentException) {
                                throw AiProviderException("The server returned an unexpected answer")
                            }
                        }
                        result.resume(models)
                    } catch (error: AiProviderException) {
                        result.resumeWithException(error)
                    } catch (_: IOException) {
                        result.resumeWithException(AiProviderException(UNREACHABLE))
                    }
                }
            })
        }
    }

    override fun chat(request: AiRequest): Flow<AiEvent> = callbackFlow {
        val body = request.toJson().toRequestBody("application/json".toMediaType())
        val req = request("chat/completions").post(body).header("Accept", "text/event-stream").build()
        val tools = ToolCallAssembler()
        var finished = false
        var opened = false

        fun finish(failure: String? = null, retryable: Boolean = false) {
            if (finished) return
            finished = true
            if (failure != null) {
                trySend(AiEvent.Failed(failure, retryable))
            } else {
                tools.build().takeIf { it.isNotEmpty() }?.let { trySend(AiEvent.ToolCalls(it)) }
                trySend(AiEvent.Done)
            }
            close()
        }

        coroutineContext.ensureActive()
        val source = EventSources.createFactory(client).newEventSource(req, object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) { opened = true }

            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                if (finished) return
                if (data.trim() == "[DONE]") {
                    finish()
                    eventSource.cancel()
                    return
                }
                val chunk = try {
                    parseChunk(data)
                } catch (_: Exception) {
                    return // ignore keep-alives and other non-JSON lines
                }
                if (chunk.hasError) {
                    finish("The server returned an error while replying")
                    eventSource.cancel()
                    return
                }
                chunk.text?.takeIf { it.isNotEmpty() }?.let { trySend(AiEvent.Text(it)) }
                chunk.inputTokens?.let { trySend(AiEvent.InputUsage(it)) }
                chunk.toolDeltas.forEach(tools::add)
            }

            override fun onClosed(eventSource: EventSource) = finish()

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                when {
                    response == null -> finish(UNREACHABLE, retryable = true)
                    !response.isSuccessful -> {
                        val body = runCatching { response.body.string() }.getOrNull()
                        finish(failureText(response.code, body, modelCall = true), retryable = isRetryable(response.code))
                    }
                    opened -> finish("The connection closed during the reply", retryable = true)
                    else -> finish("The server did not return a chat stream")
                }
            }
        })
        awaitClose { source.cancel() }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO) // preserve all deltas for slow collectors

    /**
     * What to tell the person about a failed request: a plain explanation, then the provider's own message when it
     * sent one. Shown on screen, so never with the key in it (a server may echo it back).
     */
    private fun failureText(code: Int, body: String?, modelCall: Boolean): String {
        val key = apiKey()?.takeIf { it.isNotBlank() }
        val detail = body?.let(::providerMessage)?.let { m -> if (key != null) m.replace(key, "•••") else m }
        knownFix(detail)?.let { return it }
        return errorText(code, modelCall) + (detail?.let { ". The provider said: $it" } ?: "")
    }

    private fun errorText(code: Int, modelCall: Boolean) = when {
        code == 401 || code == 403 -> "The server rejected the API key"
        code == 402 -> "Your account with this provider needs credit. Add credit on the provider's website, then try again"
        code == 429 -> "The provider is limiting requests, or your free allowance is used up. Wait a bit, or add credit"
        code == 404 && modelCall -> "The server doesn't have this model"
        code == 500 || code == 502 || code == 503 || code == 504 ->
            "The provider is busy or having a problem right now ($code). Wait a minute and try again"
        else -> "The server returned an error ($code)"
    }

    private companion object {
        const val UNREACHABLE = "Couldn't reach the server"
    }
}

/**
 * Plain instructions for provider errors a person can fix themselves, or null. Claude: a key scoped to the whole
 * organization needs a workspace named on every request (the anthropic-workspace-id header), which this app doesn't
 * send, so the fix is a key scoped to one workspace.
 */
internal fun knownFix(providerMessage: String?): String? = when {
    providerMessage == null -> null
    providerMessage.contains("anthropic-workspace-id", ignoreCase = true) ->
        "This Claude key works across your whole organization, so Claude needs to be told which workspace to use. " +
            "In the Claude Console, create a new key and set Scope to one workspace (Default is fine), then paste that key"
    else -> null
}

/** Temporary provider problems worth retrying: rate limits and server-side overload or outages. */
internal fun isRetryable(code: Int) = code == 429 || code == 500 || code == 502 || code == 503 || code == 504

/**
 * The provider's own explanation from an error body, e.g. `{"error":{"message":"The model is overloaded."}}`
 * (OpenAI style; Gemini's compatible endpoint may wrap it in a list). Shortened; null when there's none.
 */
internal fun providerMessage(body: String): String? =
    Regex("""\"message"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(body)?.groupValues?.get(1)
        ?.replace("\\n", " ")?.replace("\\\"", "\"")?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
