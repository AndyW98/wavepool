package app.stillwater.ai.agent.opencode

import app.stillwater.ai.provider.AiProviderException
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

/** Client for OpenCode's v2 API. Authentication stays in the header and never follows a redirect. */
internal class OpenCodeClient(
    address: String,
    http: OkHttpClient,
    private val password: suspend () -> String,
) {
    private val base = address.toHttpUrl().also {
        require(it.isHttps || it.host in setOf("localhost", "127.0.0.1", "::1")) { "Remote OpenCode hosts require HTTPS." }
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null) {
            "Enter an OpenCode base address without credentials, query parameters or a fragment."
        }
    }
    private val client = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    @Volatile private var verified = false

    /** A successful probe requires a protected API and working credentials. */
    suspend fun verifyHost() {
        verified = false
        val path = listOf("session")
        if (request(path, authenticated = false).status != 401) {
            throw AiProviderException("OpenCode must require authentication before Wave Pool can use it.")
        }
        requireArray(request(path, verify = false).json())
        verified = true
    }

    /** Supplying an existing ID attaches to the same server-side session. */
    suspend fun openSession(sessionId: String): String {
        require(sessionId.startsWith("ses"))
        val payload = buildJsonObject { put("id", sessionId) }
        val result = request(listOf("session"), payload).json()
        val id = ((result["data"] as? JsonObject)?.get("id") as? JsonPrimitive)?.content
        if (id != sessionId) throw AiProviderException("OpenCode returned a different session.")
        return id
    }

    /** Reuse the ID after a connection failure so OpenCode deduplicates the prompt. */
    suspend fun prompt(sessionId: String, promptId: String, text: String, steer: Boolean) {
        require(promptId.startsWith("msg_") && text.isNotBlank())
        request(listOf("session", sessionId, "prompt"), buildJsonObject {
            put("id", promptId)
            put("text", text)
            put("delivery", if (steer) "steer" else "queue")
        }).json()
    }

    suspend fun messages(sessionId: String): JsonArray = requireArray(request(listOf("session", sessionId, "message")).json())

    suspend fun pendingPermissions(sessionId: String): List<OpenCodePermission> =
        requireArray(request(listOf("session", sessionId, "permission")).json()).map { element ->
            val row = element as? JsonObject ?: throw AiProviderException("OpenCode returned an invalid permission.")
            val scopedSession = row["sessionID"].stringValue()
            val id = row["id"].stringValue()?.takeIf { it.matches(PATH_SEGMENT) }
            val action = row["action"].stringValue()
            val resources = (row["resources"] as? JsonArray)?.map {
                it.stringValue() ?: throw AiProviderException("OpenCode returned an invalid permission resource.")
            }
            if (scopedSession != sessionId || id == null || action.isNullOrBlank() || resources == null) {
                throw AiProviderException("OpenCode returned an invalid permission for this session.")
            }
            OpenCodePermission(id, action, resources)
        }

    suspend fun interrupt(sessionId: String) {
        request(listOf("session", sessionId, "interrupt"), buildJsonObject {}).requireSuccess()
    }

    /** A single approval is scoped to the explicit server session and permission request. */
    suspend fun resolvePermission(sessionId: String, permissionId: String, allow: Boolean) {
        request(listOf("session", sessionId, "permission", permissionId, "reply"), buildJsonObject {
            put("decision", if (allow) "once" else "reject")
        }).requireSuccess()
    }

    /** OpenCode streams instance-wide events. Only expose the selected session and requested event kinds. */
    fun events(sessionId: String): Flow<OpenCodeEvent> = callbackFlow {
        require(sessionId.matches(PATH_SEGMENT))
        if (!verified) throw AiProviderException("Verify the OpenCode host before starting a session.")
        val url = base.newBuilder().addPathSegment("api").addPathSegment("event").apply {
            OpenCodeEvent.KINDS.forEach { addQueryParameter("types", it) }
        }.build()
        val request = Request.Builder().url(url)
            .header("Authorization", authorization())
            .header("Accept", "text/event-stream")
            .build()
        val source = EventSources.createFactory(client).newEventSource(request, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val event = OpenCodeEvent.parse(sessionId, type, data) ?: return
                if (trySend(event).isFailure) {
                    close(AiProviderException("OpenCode events could not keep up. Reconnect to the saved session."))
                }
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (response?.code == 401) verified = false
                close(AiProviderException("The OpenCode event connection was interrupted."))
            }

            override fun onClosed(eventSource: EventSource) { close() }
        })
        awaitClose { source.cancel() }
    }

    private suspend fun authorization(): String {
        val secret = password()
        if (secret.isBlank()) throw AiProviderException("Set a password or a paired OpenCode token.")
        return Credentials.basic("opencode", secret, Charsets.UTF_8)
    }

    private suspend fun request(
        path: List<String>,
        payload: JsonObject? = null,
        authenticated: Boolean = true,
        verify: Boolean = authenticated,
    ): Reply {
        if (verify && !verified) throw AiProviderException("Verify the OpenCode host before starting a session.")
        val url = base.newBuilder().addPathSegment("api").apply {
            path.forEach {
                require(it.matches(PATH_SEGMENT)) { "Invalid OpenCode resource ID." }
                addPathSegment(it)
            }
            if (path == listOf("session") && payload == null) addQueryParameter("limit", "1")
        }.build()
        val request = Request.Builder().url(url).apply {
            if (authenticated) header("Authorization", authorization())
            if (payload != null) post(payload.toString().toRequestBody(JSON))
        }.build()
        return suspendCancellableCoroutine { result ->
            val call = client.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(AiProviderException("Couldn’t connect to OpenCode."))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        result.resume(response.use {
                            val body = if (it.isSuccessful) {
                                val source = it.body.source()
                                if (source.request(MAX_RESPONSE_BYTES + 1)) throw AiProviderException("The OpenCode response was too large.")
                                source.readUtf8()
                            } else ""
                            if (authenticated && it.code == 401) verified = false
                            Reply(it.code, body)
                        })
                    } catch (e: IOException) {
                        result.resumeWithException(
                            if (e is AiProviderException) e else AiProviderException("The OpenCode response could not be read."),
                        )
                    }
                }
            })
        }
    }

    private fun kotlinx.serialization.json.JsonElement?.stringValue(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun requireArray(json: JsonObject): JsonArray =
        json["data"] as? JsonArray ?: throw AiProviderException("OpenCode returned an unexpected response.")

    private data class Reply(val status: Int, val body: String) {
        fun requireSuccess() {
            if (status !in 200..299) throw AiProviderException("OpenCode returned HTTP $status.")
        }

        fun json(): JsonObject {
            requireSuccess()
            return runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
                ?: throw AiProviderException("OpenCode returned an unexpected response.")
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        val PATH_SEGMENT = Regex("[A-Za-z0-9_-]{1,128}")
        const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024
    }
}

internal data class OpenCodePermission(val id: String, val action: String, val resources: List<String>)
