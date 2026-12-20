package app.stillwater.ai.sandbox

import android.util.Log
import app.stillwater.ai.workspace.SandboxFileReadAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/** Something the assistant did in a chat's sandbox, as `AiAgent` and the workspace report it to the log. */
sealed interface SandboxActivity {
    /** One tool call; [arguments] is the raw JSON (summarized and redacted before it is stored). */
    data class ToolCall(val toolId: String, val arguments: String, val outcome: ActivityOutcome, val result: String) : SandboxActivity

    /** One network request from Python ([url] is stored as host and path only). */
    data class NetworkRequest(val method: String, val url: String, val outcome: ActivityOutcome, val result: String) : SandboxActivity

    /** One Python run. */
    data class PythonRun(val durationMs: Long, val filesChanged: Int, val outcome: ActivityOutcome, val result: String) : SandboxActivity

    /** #27: one file the browser downloaded into the sandbox ([url] is stored as host and path only), by the owner or the assistant. */
    data class BrowserDownload(val url: String, val byOwner: Boolean, val outcome: ActivityOutcome, val result: String) : SandboxActivity
}

/**
 * Each sandbox's activity log (#20): what the assistant read, wrote, ran and fetched there, and what the owner did to
 * its files by hand. Rows live in `ai_sandbox_activity` ([SandboxActivityEntity]).
 *
 * - Nothing is recorded while [enabled] (the AI master switch) is off.
 * - Arguments and results are summarized and redacted here, in one place ([summarizeArguments], [summarizeResult]):
 *   content arguments (text, code, body, …) are reduced to their length, secret-looking keys and values are hidden,
 *   URLs lose their query, and everything is cut short. File contents and API keys never reach the database.
 * - Each sandbox keeps its newest [KEEP_ENTRIES] rows, none older than [KEEP_DAYS] days (pruned on every insert,
 *   and [pruneOld] at start-up).
 * - Recording never breaks the action it records: a database error is logged and dropped.
 */
class SandboxActivityLog(
    private val dao: SandboxActivityDao,
    private val enabled: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun observe(sandboxId: String): Flow<List<SandboxActivityEntity>> = dao.observe(sandboxId)

    suspend fun clear(sandboxId: String) = dao.clear(sandboxId)

    /** Drops rows older than [KEEP_DAYS] days in every sandbox. */
    suspend fun pruneOld() = dao.pruneAll(clock() - KEEP_MILLIS)

    /** Records what the assistant did in [sandboxId] from chat [chatId]. */
    suspend fun record(sandboxId: String, chatId: String?, activity: SandboxActivity) {
        val entry = when (activity) {
            is SandboxActivity.ToolCall -> entry(
                sandboxId, ActivityActor.ASSISTANT, ActivityKind.TOOL, chatId, activity.toolId,
                if (activity.toolId.removePrefix("permission_") in PHONE_ACT_TOOLS) phoneArguments(activity.arguments) else summarizeArguments(activity.arguments),
                activity.outcome,
                summarizeResult(activity.toolId, activity.outcome, activity.result),
            )
            is SandboxActivity.NetworkRequest -> entry(
                sandboxId, ActivityActor.ASSISTANT, ActivityKind.NETWORK, chatId, activity.method.uppercase().take(10),
                hostAndPath(activity.url), activity.outcome, line(activity.result),
            )
            is SandboxActivity.PythonRun -> entry(
                sandboxId, ActivityActor.ASSISTANT, ActivityKind.PYTHON_RUN, chatId, PYTHON, "", activity.outcome,
                line(activity.result), activity.durationMs, activity.filesChanged,
            )
            is SandboxActivity.BrowserDownload -> entry(
                sandboxId, if (activity.byOwner) ActivityActor.OWNER else ActivityActor.ASSISTANT, ActivityKind.DOWNLOAD,
                chatId, BROWSER_DOWNLOAD, hostAndPath(activity.url), activity.outcome, line(activity.result),
            )
        }
        insert(entry)
    }

    /** Records something the owner did by hand to [path] (a sandbox path or a file's title) in [sandboxId]. */
    suspend fun owner(sandboxId: String, action: String, path: String, outcome: ActivityOutcome, result: String) =
        insert(entry(sandboxId, ActivityActor.OWNER, ActivityKind.FILE, null, action, clip(redact(path), PATH_CHARS), outcome, line(result)))

    private fun entry(
        sandboxId: String, actor: ActivityActor, kind: ActivityKind, chatId: String?, action: String, summary: String,
        outcome: ActivityOutcome, result: String, durationMs: Long? = null, filesChanged: Int? = null,
    ) = SandboxActivityEntity(
        sandboxId = sandboxId, at = clock(), actor = actor, kind = kind, chatId = chatId, action = action,
        summary = summary, outcome = outcome, result = result, durationMs = durationMs, filesChanged = filesChanged,
    )

    private suspend fun insert(entry: SandboxActivityEntity) {
        if (!enabled()) return
        try {
            withContext(NonCancellable) { dao.record(entry, entry.at - KEEP_MILLIS, KEEP_ENTRIES) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't record sandbox activity", e)
        }
    }

    companion object {
        const val KEEP_ENTRIES = 1_000
        const val KEEP_DAYS = 90
        private const val KEEP_MILLIS = KEEP_DAYS * 24L * 60 * 60 * 1000
        const val PYTHON = "python"
        /** #27: a file the browser downloaded into the sandbox. */
        const val BROWSER_DOWNLOAD = "browser_download"
        /** #86: the phone-control read tool (`PhoneReadScreenAction.ID`) and its outline's first words. */
        private const val PHONE_READ_SCREEN = "phone_read_screen"
        private const val SCREEN_HEADER = "Screen of "
        /**
         * #87: the phone act tools (`PHONE_ACT_TOOL_IDS`). Their log keeps the tool, the item number, direction or
         * button, the app's package (in the result's first line), the category and the outcome; never typed text, a
         * link's address or screen text.
         */
        private val PHONE_ACT_TOOLS = setOf("phone_open_app", "phone_open_link", "phone_tap", "phone_type", "phone_scroll", "phone_navigate")
        private val PHONE_KEPT_ARGUMENTS = setOf("target", "direction", "action", "app")
        const val OWNER_DELETE = "delete"
        const val OWNER_COPY_TO_LIBRARY = "copy_to_library"
        const val OWNER_COPY_TO_SANDBOX = "copy_to_sandbox"
        private const val TAG = "SandboxActivity"

        private const val SUMMARY_CHARS = 200
        private const val VALUE_CHARS = 60
        private const val PATH_CHARS = 120
        private const val RESULT_CHARS = 120
        private const val MAX_ARGUMENTS = 6
        private const val HIDDEN = "(hidden)"

        /** Arguments that carry content rather than a name: only their length is kept. */
        private val contentKeys = setOf(
            "text", "code", "content", "contents", "body", "data", "markdown", "html", "note", "value", "headers", "script",
        )

        /** Argument names whose values are never kept. */
        private val secretKey = Regex("(?i)(key|token|secret|password|passwd|passphrase|auth|cookie|credential|session)")

        /** Values that look like keys or tokens. */
        private val secretValues = listOf(
            Regex("(?i)\\bbearer\\s+\\S+"),
            Regex("(?i)\\b(api[_-]?key|access[_-]?token|token|secret|password|passwd|key)\\s*[=:]\\s*\\S+"),
            Regex("\\bsk-[A-Za-z0-9_-]{8,}"),
            Regex("\\bgh[pousr]_[A-Za-z0-9]{10,}"),
            Regex("\\bAIza[0-9A-Za-z_-]{20,}"),
            Regex("\\bxox[abprs]-[A-Za-z0-9-]{8,}"),
            Regex("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}(\\.[A-Za-z0-9_-]+)?"),
            Regex("[A-Za-z0-9_]{32,}"),
        )

        /**
         * Tools whose successful result is content (a file's text, search results, a page, Python's output): only its
         * length is kept.
         */
        private val contentResults = setOf(
            "read_sandbox_file", SandboxFileReadAction.ID, "list_sandbox_files", "run_python", "open_library_file", "search_library",
        )

        /** Hides anything in [text] that looks like a key, token or password. */
        fun redact(text: String): String = secretValues.fold(text) { acc, pattern -> pattern.replace(acc, "•••") }

        /** A short, redacted summary of a tool call's JSON arguments, such as `path: notes/a.md, text: (1,204 chars)`. */
        fun summarizeArguments(json: String): String {
            val args = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject
                ?: return "(unreadable arguments)"
            if (args.isEmpty()) return ""
            val parts = args.entries.take(MAX_ARGUMENTS).map { (key, value) -> "${clip(key, 30)}: ${summarizeValue(key, value)}" }
            val more = if (args.size > MAX_ARGUMENTS) ", …" else ""
            return clip(parts.joinToString(", ") + more, SUMMARY_CHARS)
        }

        private fun summarizeValue(key: String, value: JsonElement): String = when {
            secretKey.containsMatchIn(key) -> HIDDEN
            key.lowercase() in contentKeys -> when (value) {
                is JsonPrimitive -> if (value.isString) "(${"%,d".format(value.content.length)} chars)" else "(…)"
                is JsonArray -> "(${value.size} items)"
                is JsonObject -> "(${value.size} items)"
            }
            value is JsonNull -> "null"
            value is JsonPrimitive && !value.isString -> clip(value.content, VALUE_CHARS)
            value is JsonPrimitive -> stringValue(value.content)
            value is JsonArray -> "[${value.size} items]"
            else -> "{…}"
        }

        private fun stringValue(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                return clip(redact(hostAndPath(trimmed)), VALUE_CHARS)
            }
            return clip(redact(trimmed.replace(Regex("\\s+"), " ")), VALUE_CHARS)
        }

        /** A URL as host and path, without scheme, user info, query or fragment: `example.com/a/b`. */
        fun hostAndPath(url: String): String {
            val uri = runCatching { URI(url.trim()) }.getOrNull()
            val host = uri?.host ?: return clip(redact(url.substringBefore('?').substringBefore('#').substringAfter("://")), PATH_CHARS)
            val port = uri.port.takeIf { it != -1 }?.let { ":$it" }.orEmpty()
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            return clip(redact("$host$port$path"), PATH_CHARS)
        }

        /**
         * #87: a phone act's arguments: the item number, direction, button and app are kept; typed text becomes its
         * length and a link only its kind (web, tel, mailto, …).
         */
        fun phoneArguments(json: String): String {
            val args = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return "(unreadable arguments)"
            return args.entries.mapNotNull { (key, value) ->
                val content = (value as? JsonPrimitive)?.content
                when {
                    key == "text" -> "text: (${"%,d".format(content?.length ?: 0)} chars)"
                    key == "link" -> "link: ${content?.substringBefore(':', "")?.lowercase()?.take(10)?.ifEmpty { "?" } ?: "?"} link"
                    key in PHONE_KEPT_ARGUMENTS -> "$key: ${clip(redact(content ?: value.toString()), VALUE_CHARS)}"
                    else -> null
                }
            }.joinToString(", ")
        }

        /** A short result line: content tools' results become their length; others keep a redacted first line. */
        fun summarizeResult(toolId: String, outcome: ActivityOutcome, result: String): String {
            // #86: a screen read keeps only which app it read (the outline's first line), never the screen's text.
            if (toolId == PHONE_READ_SCREEN) {
                val first = result.lineSequence().firstOrNull().orEmpty().trim()
                return if (outcome == ActivityOutcome.DONE) {
                    if (first.startsWith(SCREEN_HEADER)) line(first.replaceFirst(SCREEN_HEADER, "Read the screen of ")) else "Read the screen"
                } else line(first)
            }
            // #87: a phone act's first line names the act, app and category only; the rest may quote the screen.
            if (toolId in PHONE_ACT_TOOLS) return line(result.lineSequence().firstOrNull().orEmpty())
            val contentLike = toolId in contentResults || toolId.startsWith("browser_") || result.trim().lines().size > 1 ||
                result.length > RESULT_CHARS
            if (outcome == ActivityOutcome.DONE && contentLike) {
                return "Returned ${"%,d".format(result.length)} characters"
            }
            return line(result)
        }

        /** The first non-blank line of [text], redacted and cut short. */
        fun line(text: String): String =
            clip(redact(text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()), RESULT_CHARS)

        private fun clip(text: String, max: Int): String = if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"
    }
}
