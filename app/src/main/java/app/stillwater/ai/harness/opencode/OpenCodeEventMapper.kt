package app.stillwater.ai.harness.opencode

import app.stillwater.ai.harness.HarnessDecision
import app.stillwater.ai.harness.HarnessEvent
import app.stillwater.ai.harness.HarnessToolCall
import app.stillwater.ai.harness.HarnessToolKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One permission request from `GET /api/session/{id}/permission`. */
data class OpenCodePermission(val id: String, val action: String, val resources: List<String>, val callId: String?)

/**
 * Turns one OpenCode session's durable events (`GET /api/session/{id}/event`, numbered `durable.seq` from 1) and its
 * permission requests into [HarnessEvent]s. Formats were recorded from OpenCode 1.19.6 (`src/test/resources/opencode`).
 *
 * Numbering: durable event `n` becomes `n * STRIDE`, and anything derived between durable events (a second event
 * from the same durable event, an approval request, the end of a turn) takes the next free number below the next
 * durable event's; the end of a turn takes the last number in that gap. Numbers only grow and never fall at or below [after]. The session always replays OpenCode's
 * stream from its start (so tool inputs are known again) and this mapper drops what the client already handled.
 * An approval answered before a process death isn't listed by OpenCode any more, so a tool that then runs under it
 * looks unapproved and `HarnessRun` stops the session: the safe direction.
 *
 * Tool calls: OpenCode reports `tool.called` before it asks for permission, and asks nothing for tools its config
 * allows. So [HarnessEvent.ToolCallStarted] is emitted when the tool has actually run (`tool.progress` or
 * `tool.success`), naming the approval granted for that call; a call that ran without one is a self-approval that
 * `HarnessRun` stops. A `tool.failed` that Wave Pool denied (or that was interrupted before running) only finishes.
 */
class OpenCodeEventMapper(
    /** The session's folder on the host, to make absolute paths in tool input relative. */
    private val workingDir: String,
    /** The last number the client handled. */
    after: Long = 0,
) {
    private var last = after
    private var turnOpen = false
    private var lastDurable = 0L
    private val inputs = HashMap<String, Pair<String, JsonObject>>() // callId -> tool, input
    private val started = HashSet<String>()
    private val approvalForCall = HashMap<String, String>()
    private val decisions = HashMap<String, HarnessDecision>()
    private val seenApprovals = HashSet<String>()

    /** True while a prompt is being answered (from `prompted` until the turn ends). */
    val busy: Boolean get() = turnOpen

    /** The decision Wave Pool sent for an approval, so a later `tool.failed` can tell a denial from a failure. */
    fun recordDecision(approvalId: String, decision: HarnessDecision) {
        decisions[approvalId] = decision
    }

    /** Maps one durable event (the SSE `data` object). Events already passed on map to nothing. */
    fun onDurable(event: JsonObject): List<HarnessEvent> {
        val durableSeq = ((event["durable"] as? JsonObject)?.get("seq") as? JsonPrimitive)?.content?.toLongOrNull() ?: return emptyList()
        val base = durableSeq * STRIDE
        lastDurable = maxOf(lastDurable, durableSeq)
        val type = event.string("type") ?: return emptyList()
        val data = event["data"] as? JsonObject ?: return emptyList()
        var next = base
        val out = mutableListOf<HarnessEvent>()
        fun seq(): Long? = next.takeIf { it > last }.also { next++ }
        val callId = data.string("callID")
        when (type) {
            "session.next.prompted", "session.next.step.started" -> turnOpen = true
            "session.next.text.ended" -> data.string("text")?.takeIf { it.isNotEmpty() }?.let { text ->
                seq()?.let { out += HarnessEvent.TextDelta(it, text) }
            }
            "session.next.tool.called" -> if (callId != null) {
                val input = data["input"] as? JsonObject ?: JsonObject(emptyMap())
                inputs[callId] = (data.string("tool") ?: "unknown") to input
            }
            "session.next.tool.progress", "session.next.tool.success" -> if (callId != null) {
                if (started.add(callId)) {
                    val call = callFor(callId)
                    seq()?.let { out += HarnessEvent.ToolCallStarted(it, callId, call, approvalForCall[callId]) }
                }
                if (type == "session.next.tool.success") {
                    seq()?.let { out += HarnessEvent.ToolCallFinished(it, callId, ok = true, summary = summary(data)) }
                }
            }
            "session.next.tool.failed" -> if (callId != null) {
                val approval = approvalForCall[callId]
                val ran = approval != null && decisions[approval] == HarnessDecision.ALLOW_ONCE
                if (ran && started.add(callId)) {
                    seq()?.let { out += HarnessEvent.ToolCallStarted(it, callId, callFor(callId), approval) }
                }
                val message = ((data["error"] as? JsonObject)?.string("message")).orEmpty()
                seq()?.let { out += HarnessEvent.ToolCallFinished(it, callId, ok = false, summary = message) }
            }
            "session.next.step.failed" -> {
                val message = (data["error"] as? JsonObject)?.string("message") ?: "OpenCode stopped with an error."
                seq()?.let { out += HarnessEvent.Error(it, message, recoverable = true) }
            }
        }
        last = maxOf(last, base, out.lastOrNull()?.seq ?: 0)
        return out
    }

    /** An approval request for a permission OpenCode is waiting on; null if it was already passed on. */
    fun onPermission(permission: OpenCodePermission): HarnessEvent.ApprovalRequested? {
        if (!seenApprovals.add(permission.id)) return null
        permission.callId?.let { approvalForCall[it] = permission.id }
        val call = permissionCall(permission)
        last += 1
        return HarnessEvent.ApprovalRequested(last, permission.id, call)
    }

    /** The end of the current turn, once OpenCode reports the session idle; null when no turn is open. */
    fun onIdle(ok: Boolean = true): HarnessEvent.TurnEnded? {
        if (!turnOpen) return null
        turnOpen = false
        // The last number below the next durable event, so a replayed turn ends at the same number and is dropped.
        val seq = lastDurable * STRIDE + STRIDE - 1
        if (seq <= last) return null
        last = seq
        return HarnessEvent.TurnEnded(seq, ok)
    }

    /** A number for an event the session makes up itself (its end after a cancel). */
    fun nextLocalSeq(): Long = ++last

    private fun callFor(callId: String): HarnessToolCall {
        val (tool, input) = inputs[callId] ?: ("unknown" to JsonObject(emptyMap()))
        val kind = kindOf(tool)
        val paths = listOfNotNull(input.string("path") ?: input.string("filePath")).map(::relative)
        val filePaths = if (kind == HarnessToolKind.READ_FILE || kind == HarnessToolKind.WRITE_FILE) paths else emptyList()
        return HarnessToolCall(tool, guarded(kind, filePaths), input.toString(), filePaths)
    }

    private fun permissionCall(permission: OpenCodePermission): HarnessToolCall {
        val known = permission.callId?.let { inputs[it] }
        val kind = kindOf(permission.action)
        val paths = if (kind == HarnessToolKind.READ_FILE || kind == HarnessToolKind.WRITE_FILE) permission.resources.map(::relative) else emptyList()
        val arguments = known?.second?.toString() ?: buildJsonObject {
            put("action", permission.action)
            putJsonArray("resources") { permission.resources.forEach { add(JsonPrimitive(it)) } }
        }.toString()
        return HarnessToolCall(known?.first ?: permission.action, guarded(kind, paths), arguments, paths)
    }

    /**
     * A change to OpenCode's own config in the folder could loosen its permissions, and one inside `.git` could name a
     * command for Git to run (#164), so neither is ever allowed.
     */
    private fun guarded(kind: HarnessToolKind, paths: List<String>): HarnessToolKind =
        if (kind == HarnessToolKind.WRITE_FILE && paths.any { isConfig(it) || isGitInternal(it) }) HarnessToolKind.OTHER else kind

    /** `.git` anywhere in the path: the folder's, a nested repository's, or a worktree's `.git` file. Case doesn't matter on some hosts. */
    private fun isGitInternal(path: String) = path.split('/', '\\').any { it.equals(".git", ignoreCase = true) }

    private fun isConfig(path: String): Boolean {
        val first = path.trimStart('.', '/').let { if (path.startsWith(".opencode")) ".opencode" else it }.substringBefore('/')
        return first == ".opencode" || first.startsWith("opencode.json") || path.substringAfterLast('/').startsWith("opencode.json")
    }

    /** Absolute paths inside the working folder become relative; anything else is left for the sandbox check to refuse. */
    private fun relative(path: String): String {
        val root = workingDir.trimEnd('/')
        return when {
            path == root -> "."
            path.startsWith("$root/") -> path.removePrefix("$root/")
            else -> path
        }
    }

    private fun summary(data: JsonObject): String =
        (data["content"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.string("text") }?.joinToString("\n").orEmpty().take(2_000)

    companion object {
        /** Room for derived events between two durable ones. */
        const val STRIDE = 1_000L

        /** OpenCode's tool or permission name → the kind Wave Pool checks. Anything unknown is [HarnessToolKind.OTHER]. */
        fun kindOf(tool: String): HarnessToolKind = when (tool) {
            in OpenCodePermissions.READ_ONLY_TOOLS -> HarnessToolKind.READ_FILE
            "edit", "write", "apply_patch", "patch", "multiedit" -> HarnessToolKind.WRITE_FILE
            "bash" -> HarnessToolKind.SHELL
            "webfetch", "websearch" -> HarnessToolKind.NETWORK
            "task" -> HarnessToolKind.SUBAGENT
            else -> HarnessToolKind.OTHER
        }

        fun parsePermission(element: JsonElement, sessionId: String): OpenCodePermission? {
            val row = element as? JsonObject ?: return null
            if (row.string("sessionID") != sessionId) return null
            val id = row.string("id")?.takeIf { it.startsWith("per") } ?: return null
            val action = row.string("action") ?: return null
            val resources = (row["resources"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
            val callId = (row["source"] as? JsonObject)?.string("callID")
            return OpenCodePermission(id, action, resources, callId)
        }

        private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
