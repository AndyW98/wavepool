package app.stillwater.ai.harness.opencode

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.sse.EventSources

/** A failed OpenCode request; [message] is shown to the owner. [status] is the HTTP status, when there was one. */
class OpenCodeException(message: String, val status: Int? = null) : IOException(message)

/**
 * The parts of OpenCode's HTTP API (`opencode serve`) Wave Pool uses, checked against OpenCode 1.19.6's OpenAPI
 * document (`GET /doc`) and a running server. Other versions are accepted when their `/doc` lists every
 * [REQUIRED_OPERATIONS] entry ([missingOperations]). The server's password (`OPENCODE_SERVER_PASSWORD`) goes in a Basic
 * header with the user name `opencode`; requests never follow redirects, so the header can't leak to another host.
 *
 * [baseUrl] must be HTTPS, except for a server on this device (127.0.0.1, `localhost`, `::1`). The HTTPS identity is
 * checked by [http] (a pinned client from `PinnedTls` for a paired remote host).
 */
class OpenCodeApi(
    baseUrl: String,
    http: OkHttpClient,
    private val password: suspend () -> String?,
) {
    val base: HttpUrl = baseUrl.toHttpUrl().also {
        require(it.isHttps || it.host in LOCAL_HOSTS) { "Use https:// for an OpenCode server on another machine." }
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null) {
            "Enter the OpenCode address without a user name, password, query or fragment."
        }
    }

    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** For PTY WebSockets: no read timeout (a quiet shell is fine), pings so a dropped connection is noticed. */
    private val socketClient by lazy {
        client.newBuilder().readTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .pingInterval(PTY_PING_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS).build()
    }

    /** `GET /global/health`: the server's version. */
    suspend fun version(): String =
        (get(listOf("global", "health")) as? JsonObject)?.string("version") ?: throw OpenCodeException("OpenCode didn’t report its version.")

    /** Whether the server refuses requests without the password (it must, before Wave Pool uses it). */
    suspend fun requiresPassword(): Boolean = call(request(url(listOf("api", "health")), authenticated = false)).status == 401

    /**
     * The operations Wave Pool uses that this server's OpenAPI document (`GET /doc`) doesn't list, as `METHOD path`.
     * Empty means the server speaks the API this adapter needs, whatever its version number.
     */
    suspend fun missingOperations(required: List<Pair<String, String>> = REQUIRED_OPERATIONS): List<String> {
        val paths = ((get(listOf("doc")) as? JsonObject)?.get("paths") as? JsonObject)
            ?: throw OpenCodeException("OpenCode didn’t describe its API (GET /doc).")
        return required.filter { (method, path) -> (paths[path] as? JsonObject)?.containsKey(method) != true }
            .map { (method, path) -> "${method.uppercase()} $path" }
    }

    /** `GET /api/agent` for [directory]: the [OpenCodePermissions.AGENT] agent's rules in evaluation order. */
    suspend fun agentRules(directory: String): List<OpenCodePermissions.Rule>? {
        repeat(AGENT_ATTEMPTS) { attempt ->
            val answer = get(listOf("api", "agent"), mapOf("location[directory]" to directory))
            // Right after start-up OpenCode answers with no agents while it loads the folder's config.
            val empty = ((answer as? JsonObject)?.get("data") as? kotlinx.serialization.json.JsonArray)?.isEmpty() == true
            if (!empty) return OpenCodePermissions.parseAgentRules(answer)
            if (attempt < AGENT_ATTEMPTS - 1) kotlinx.coroutines.delay(AGENT_RETRY_MILLIS)
        }
        return null
    }

    /**
     * Creates [directory] (and its parents) on the host. OpenCode has no folder API and can't run a session in a
     * missing folder, so this starts `mkdir -p -- <directory>` as a one-off process (`POST /api/pty`: a fixed program
     * and argument list, no shell), waits until the folder answers, and removes the process.
     */
    suspend fun ensureFolder(parent: String, directory: String) {
        val body = """{"command":"mkdir","args":["-p","--",${JsonPrimitive(directory)}],"cwd":${JsonPrimitive(parent)},"title":"Wave Pool sandbox folder"}"""
        val created = call(request(url(listOf("api", "pty"), mapOf("location[directory]" to parent)), body)).json()
        val ptyId = ((created as? JsonObject)?.get("data") as? JsonObject)?.string("id")
        try {
            repeat(20) {
                if (call(request(url(listOf("api", "agent"), mapOf("location[directory]" to directory)))).status == 200) return
                kotlinx.coroutines.delay(250)
            }
            throw OpenCodeException("OpenCode couldn’t create $directory.")
        } finally {
            if (ptyId != null) runCatching { call(request(url(listOf("api", "pty", segment(ptyId)))).newBuilder().delete().build()) }
        }
    }

    /** `POST /api/session` in [directory]; returns the new session's id. The host's own model settings apply. */
    suspend fun createSession(directory: String): String {
        val body = """{"agent":"${OpenCodePermissions.AGENT}","location":{"directory":${JsonPrimitive(directory)}}}"""
        val id = ((post(listOf("api", "session"), body) as? JsonObject)?.get("data") as? JsonObject)?.string("id")
        return id?.takeIf { it.startsWith("ses") } ?: throw OpenCodeException("OpenCode didn’t return a session.")
    }

    /** `GET /api/session/{id}`; false when the session doesn't exist (any more). */
    suspend fun sessionExists(sessionId: String): Boolean {
        val reply = call(request(url(listOf("api", "session", segment(sessionId)))))
        if (reply.status == 404) return false
        reply.requireSuccess()
        return true
    }

    /** `POST /api/session/{id}/prompt`. OpenCode admits a message id once, so a retry with the same [messageId] does nothing new. */
    suspend fun prompt(sessionId: String, messageId: String, text: String) {
        require(messageId.startsWith("msg_"))
        val body = """{"id":${JsonPrimitive(messageId)},"prompt":{"text":${JsonPrimitive(text)}},"delivery":"queue"}"""
        post(listOf("api", "session", segment(sessionId), "prompt"), body)
    }

    /** `GET /api/session/{id}/permission`: the requests OpenCode is waiting on. */
    suspend fun permissions(sessionId: String): List<OpenCodePermission> {
        val data = (get(listOf("api", "session", segment(sessionId), "permission")) as? JsonObject)?.get("data")
        return (data as? kotlinx.serialization.json.JsonArray)?.mapNotNull { OpenCodeEventMapper.parsePermission(it, sessionId) }.orEmpty()
    }

    /** `POST /api/session/{id}/permission/{request}/reply` with `once` or `reject` (never `always`). */
    suspend fun reply(sessionId: String, permissionId: String, allow: Boolean) {
        val body = """{"reply":"${if (allow) "once" else "reject"}"}"""
        val reply = call(request(url(listOf("api", "session", segment(sessionId), "permission", segment(permissionId), "reply")), body))
        if (reply.status == 404) return // already answered or gone
        reply.requireSuccess()
    }

    /** `GET /api/session/active`: whether [sessionId] is still working. */
    suspend fun isActive(sessionId: String): Boolean {
        val data = (get(listOf("api", "session", "active")) as? JsonObject)?.get("data") as? JsonObject
        return data?.containsKey(sessionId) == true
    }

    /** `POST /api/session/{id}/interrupt`. */
    suspend fun interrupt(sessionId: String) {
        call(request(url(listOf("api", "session", segment(sessionId), "interrupt")), "")).requireSuccess()
    }

    /** `GET /api/fs/list`, relative to [directory]. */
    suspend fun list(directory: String, path: String): List<Pair<String, Boolean>> {
        val reply = get(listOf("api", "fs", "list"), mapOf("location[directory]" to directory, "path" to path)) as? JsonObject
        return (reply?.get("data") as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
            val row = it as? JsonObject ?: return@mapNotNull null
            val p = row.string("path") ?: return@mapNotNull null
            p.trimEnd('/') to (row.string("type") == "directory")
        }.orEmpty()
    }

    /** `GET /api/fs/read/{path}`, relative to [directory]. */
    suspend fun read(directory: String, path: String): ByteArray {
        val url = url(listOf("api", "fs", "read") + path.split('/').map(::segment), mapOf("location[directory]" to directory))
        val reply = call(request(url), raw = true)
        reply.requireSuccess()
        return reply.bytes
    }

    /**
     * `POST /api/pty` (#153): a terminal on the host in [directory], running the host user's own login shell (OpenCode
     * picks it, e.g. `/bin/bash -l`). The owner's terminal, never the assistant's: nothing in a harness calls this.
     */
    suspend fun createPty(directory: String, title: String): OpenCodePty {
        val body = """{"cwd":${JsonPrimitive(directory)},"title":${JsonPrimitive(title)}}"""
        val created = call(request(url(listOf("api", "pty"), location(directory)), body)).json()
        return OpenCodePty.parse((created as? JsonObject)?.get("data")) ?: throw OpenCodeException("OpenCode didn’t return a terminal.")
    }

    /** `GET /api/pty/{id}`: the terminal, with its exit code once it ended; null when OpenCode no longer has it. */
    suspend fun pty(directory: String, ptyId: String): OpenCodePty? {
        val reply = call(request(url(listOf("api", "pty", segment(ptyId)), location(directory))))
        if (reply.status == 404) return null
        return OpenCodePty.parse((reply.json() as? JsonObject)?.get("data"))
    }

    /** `PUT /api/pty/{id}` with the terminal's size in characters. */
    suspend fun resizePty(directory: String, ptyId: String, cols: Int, rows: Int) {
        val body = """{"size":{"rows":${rows.coerceAtLeast(1)},"cols":${cols.coerceAtLeast(1)}}}"""
        val request = request(url(listOf("api", "pty", segment(ptyId)), location(directory)))
            .newBuilder().put(body.toRequestBody(JSON)).build()
        call(request).requireSuccess()
    }

    /** `DELETE /api/pty/{id}`: ends the shell. Already gone is fine. */
    suspend fun removePty(directory: String, ptyId: String) {
        val reply = call(request(url(listOf("api", "pty", segment(ptyId)), location(directory))).newBuilder().delete().build())
        if (reply.status != 404) reply.requireSuccess()
    }

    /**
     * `GET /api/pty/{id}/connect` as a WebSocket, with the password in the same Basic header (checked against OpenCode
     * 1.19.6). Text frames are output and input; OpenCode also sends a binary frame, `0x00` and `{"cursor":N}`, after
     * replaying output ([OpenCodePty.cursorOf]). [cursor] replays from that position (null: everything it kept).
     */
    suspend fun connectPty(directory: String, ptyId: String, cursor: Long?, listener: WebSocketListener): WebSocket {
        val query = location(directory) + (cursor?.let { mapOf("cursor" to it.toString()) } ?: emptyMap())
        return socketClient.newWebSocket(request(url(listOf("api", "pty", segment(ptyId), "connect"), query)), listener)
    }

    /**
     * Runs one program on the host (#164) and returns its output and exit code, over a PTY that is removed afterwards.
     *
     * OpenCode 1.19.6 drops the output of a program that ended before anyone attached (close code 4404), which over a
     * network is most of them. So the PTY runs [GATE], a constant script that waits for a line from Wave Pool and then
     * replaces itself with [command]. The command and [args] are the script's positional parameters: no shell ever
     * parses them. A PTY has one output stream, so errors are in [ProgramResult.output] too. Keeps at most [maxChars]
     * characters.
     *
     * Only Wave Pool's own code calls this, with programs it chose; nothing in a harness or a chat's tools can.
     */
    suspend fun runProgram(
        directory: String,
        command: String,
        args: List<String>,
        env: Map<String, String> = emptyMap(),
        maxChars: Int = 256 * 1024,
        timeoutMillis: Long = PROGRAM_TIMEOUT_MILLIS,
    ): ProgramResult {
        val body = buildJsonObject {
            // Not `sh` itself: OpenCode adds `-l` to a shell's arguments, which would reach the program.
            put("command", "env")
            putJsonArray("args") { (listOf("sh", "-c", GATE, "wavepool", command) + args).forEach { add(JsonPrimitive(it)) } }
            put("cwd", directory)
            put("title", "Wave Pool $command")
            if (env.isNotEmpty()) putJsonObject("env") { env.forEach { (k, v) -> put(k, v) } }
        }.toString()
        val reply = call(request(url(listOf("api", "pty"), location(directory)), body))
        val pty = OpenCodePty.parse((reply.json() as? JsonObject)?.get("data")) ?: throw OpenCodeException("OpenCode didn’t start $command.")
        try {
            return withTimeoutOrNull(timeoutMillis) {
                val output = programOutput(directory, pty.id, maxChars)
                var state = pty(directory, pty.id)
                // The socket can close a moment before OpenCode records the exit code.
                while (state != null && state.running) {
                    kotlinx.coroutines.delay(PROGRAM_POLL_MILLIS)
                    state = pty(directory, pty.id)
                }
                val code = state?.exitCode ?: throw OpenCodeException("OpenCode lost track of $command.")
                // The shell's own answer when there is no such program.
                if (code == 127) throw ProgramNotStartedException(command)
                ProgramResult(code, output)
            } ?: throw OpenCodeException("$command took too long on the host and was stopped.")
        } finally {
            withContext(NonCancellable) { runCatching { removePty(directory, pty.id) } }
        }
    }

    /** What the program behind [GATE] printed, until OpenCode closes the socket because it ended. */
    private suspend fun programOutput(directory: String, ptyId: String, maxChars: Int): String {
        val text = StringBuilder()
        val limit = maxChars + GATE_CHARS
        val asked = AtomicBoolean(false)
        val done = CompletableDeferred<Unit>()
        val socket = connectPty(directory, ptyId, 0, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, message: String) {
                val room = limit - text.length
                if (room > 0) text.append(message, 0, minOf(room, message.length))
                if (!asked.get() && text.contains(READY)) {
                    asked.set(true)
                    webSocket.send("\n")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (code == 1000) done.complete(Unit) else done.completeExceptionally(OpenCodeException(LOST))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                done.completeExceptionally(OpenCodeException(LOST, response?.code))
            }
        })
        try {
            done.await()
        } finally {
            socket.cancel()
        }
        return afterGate(text.toString())?.take(maxChars) ?: throw OpenCodeException(LOST)
    }

    private fun location(directory: String) = mapOf("location[directory]" to directory)

    /** `GET /api/session/{id}/event`: the session's durable events from the start, then live ones. */
    fun events(sessionId: String): Flow<JsonObject> = callbackFlow {
        val url = url(listOf("api", "session", segment(sessionId), "event"))
        val request = request(url).newBuilder().header("Accept", "text/event-stream").build()
        val source = EventSources.createFactory(client).newEventSource(request, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                if (data.length > MAX_EVENT_CHARS) return
                val json = runCatching { Json.parseToJsonElement(data) }.getOrNull() as? JsonObject ?: return
                val payload = json["data"] as? JsonObject
                if (payload?.string("sessionID") != sessionId) return
                trySend(json)
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                close(OpenCodeException(if (response?.code == 401) "OpenCode refused the password." else "The connection to OpenCode was lost.", response?.code))
            }

            override fun onClosed(eventSource: EventSource) {
                close(OpenCodeException("OpenCode closed the event stream."))
            }
        })
        awaitClose { source.cancel() }
    }

    private suspend fun get(path: List<String>, query: Map<String, String> = emptyMap()): JsonElement =
        call(request(url(path, query))).json()

    private suspend fun post(path: List<String>, body: String): JsonElement = call(request(url(path), body)).json()

    private fun url(path: List<String>, query: Map<String, String> = emptyMap()): HttpUrl = base.newBuilder().apply {
        path.forEach { addPathSegment(it) }
        query.forEach { (k, v) -> addQueryParameter(k, v) }
    }.build()

    private suspend fun request(url: HttpUrl, body: String? = null, authenticated: Boolean = true): Request =
        Request.Builder().url(url).apply {
            if (authenticated) {
                val secret = password()?.takeIf { it.isNotBlank() } ?: throw OpenCodeException("Set the OpenCode server password first.")
                header("Authorization", Credentials.basic("opencode", secret, Charsets.UTF_8))
            }
            if (body != null) post(body.toRequestBody(JSON))
        }.build()

    private suspend fun call(request: Request, raw: Boolean = false): Reply = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(OpenCodeException("Couldn’t reach OpenCode: ${e.message ?: e.javaClass.simpleName}"))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val source = it.body.source()
                        if (source.request(MAX_RESPONSE_BYTES + 1)) throw OpenCodeException("OpenCode’s answer was too large.")
                        cont.resume(Reply(it.code, source.readByteArray()))
                    }
                } catch (e: IOException) {
                    cont.resumeWithException(e as? OpenCodeException ?: OpenCodeException("OpenCode’s answer couldn’t be read."))
                }
            }
        })
    }

    private class Reply(val status: Int, val bytes: ByteArray) {
        fun requireSuccess() {
            when {
                status == 401 -> throw OpenCodeException("OpenCode refused the password.", status)
                status !in 200..299 -> throw OpenCodeException("OpenCode answered HTTP $status.", status)
            }
        }

        fun json(): JsonElement {
            requireSuccess()
            if (bytes.isEmpty()) return JsonObject(emptyMap())
            return runCatching { Json.parseToJsonElement(bytes.decodeToString()) }.getOrElse {
                throw OpenCodeException("OpenCode’s answer wasn’t JSON.")
            }
        }
    }

    private fun segment(value: String): String {
        require(value.isNotEmpty() && value != "." && value != ".." && '/' !in value) { "Invalid OpenCode path segment" }
        return value
    }

    companion object {
        val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1", "[::1]")

        /** Every operation this class calls, as OpenCode's OpenAPI document names them (method, path template). */
        val REQUIRED_OPERATIONS = listOf(
            "get" to "/global/health",
            "get" to "/api/health",
            "get" to "/api/agent",
            "post" to "/api/pty",
            "delete" to "/api/pty/{ptyID}",
            "post" to "/api/session",
            "get" to "/api/session/{sessionID}",
            "post" to "/api/session/{sessionID}/prompt",
            "get" to "/api/session/{sessionID}/permission",
            "post" to "/api/session/{sessionID}/permission/{requestID}/reply",
            "get" to "/api/session/active",
            "post" to "/api/session/{sessionID}/interrupt",
            "get" to "/api/fs/list",
            "get" to "/api/fs/read/*",
            "get" to "/api/session/{sessionID}/event",
        )
        /**
         * What the terminal (#153) uses besides [REQUIRED_OPERATIONS]. Not required for chats: a host without them still
         * runs chats, and its terminal says why it can't open.
         */
        val TERMINAL_OPERATIONS = listOf(
            "post" to "/api/pty",
            "get" to "/api/pty/{ptyID}",
            "put" to "/api/pty/{ptyID}",
            "delete" to "/api/pty/{ptyID}",
            "get" to "/api/pty/{ptyID}/connect",
        )
        const val PROGRAM_TIMEOUT_MILLIS = 30_000L
        private const val PROGRAM_POLL_MILLIS = 100L
        private const val LOST = "The connection to OpenCode was lost."
        private const val READY = "wavepool-ready"
        private const val START = "wavepool-start"
        private const val GATE_CHARS = 256

        /**
         * Turns off echo and the terminal's changes to line ends, says it's ready, waits for a line, says the output
         * starts, and becomes the program given as its parameters. Constant: nothing is ever put into this text.
         */
        internal const val GATE = "stty -echo -opost 2>/dev/null; printf $READY; read -r _; printf '$START\\n'; exec \"\$@\""

        /** The program's own output after [GATE]'s, with line ends as the program wrote them; null if it never started. */
        internal fun afterGate(raw: String): String? {
            val at = raw.indexOf(START).takeIf { it >= 0 } ?: return null
            val rest = raw.substring(at + START.length)
            // Where `stty` is missing the terminal still turns each line end into CR LF.
            return if (rest.startsWith("\r\n")) rest.substring(2).replace("\r\n", "\n") else rest.removePrefix("\n")
        }

        internal var PTY_PING_MILLIS = 20_000L
        private const val AGENT_ATTEMPTS = 5
        internal var AGENT_RETRY_MILLIS = 1_000L
        private val JSON = "application/json".toMediaType()
        private const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024
        private const val MAX_EVENT_CHARS = 1_000_000

        private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/** What [OpenCodeApi.runProgram] got: the exit code and everything printed, errors included. */
data class ProgramResult(val exitCode: Int, val output: String)

/** The host couldn't start a program at all. */
class ProgramNotStartedException(val program: String) : IOException("$program couldn’t be started on the host. Is it installed there?")

/** One terminal on an OpenCode host (OpenCode's `Pty`). */
data class OpenCodePty(
    val id: String,
    val command: String,
    val args: List<String>,
    val cwd: String,
    val running: Boolean,
    val exitCode: Int? = null,
) {
    /** The shell as the host started it, e.g. `/bin/bash -l`. */
    val shell: String get() = (listOf(command) + args).joinToString(" ")

    companion object {
        fun parse(element: JsonElement?): OpenCodePty? {
            val o = element as? JsonObject ?: return null
            fun str(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = str("id")?.takeIf { it.startsWith("pty") } ?: return null
            return OpenCodePty(
                id = id,
                command = str("command").orEmpty(),
                args = (o["args"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
                    (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                }.orEmpty(),
                cwd = str("cwd").orEmpty(),
                running = str("status") != "exited",
                exitCode = (o["exitCode"] as? JsonPrimitive)?.content?.toIntOrNull(),
            )
        }

        /** The replay position in OpenCode's binary metadata frame (`0x00` then `{"cursor":N}`); null for anything else. */
        fun cursorOf(frame: ByteArray): Long? {
            if (frame.isEmpty() || frame[0] != 0.toByte()) return null
            val json = runCatching { Json.parseToJsonElement(frame.copyOfRange(1, frame.size).decodeToString()) }.getOrNull()
            return ((json as? JsonObject)?.get("cursor") as? JsonPrimitive)?.content?.toLongOrNull()
        }
    }
}
