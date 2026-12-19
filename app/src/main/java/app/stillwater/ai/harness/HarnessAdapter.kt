package app.stillwater.ai.harness

import app.stillwater.ai.sandbox.SandboxSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * The kind of a harness tool call, as the adapter classifies the harness's own tool. Wave Pool decides with
 * [HarnessToolPolicy] from the kind, never from the harness's tool name; [OTHER] is always denied (fail closed).
 */
enum class HarnessToolKind(val readOnly: Boolean) {
    /** Read or list files in the sandbox's working directory. */
    READ_FILE(true),

    /** Create, change, move or delete files in the working directory. */
    WRITE_FILE(false),

    /** Run a command or code. */
    SHELL(false),

    /** Fetch from the network (a web fetch tool, a package install). */
    NETWORK(false),

    /** Start a subagent; its own tool calls are checked one by one like any other. */
    SUBAGENT(false),

    /** Anything the adapter can't classify. Denied. */
    OTHER(false),
}

/**
 * One tool call a harness wants to make. [name] is the harness's own tool name (shown to the owner); [paths] are the
 * files it touches, relative to the working directory: an absolute path or one with `..` is refused.
 */
data class HarnessToolCall(
    val name: String,
    val kind: HarnessToolKind,
    val argumentsJson: String = "{}",
    val paths: List<String> = emptyList(),
)

/** Wave Pool's answer to a harness approval request. There is no "always": a harness call can't get a standing approval. */
@Serializable
enum class HarnessDecision { ALLOW_ONCE, DENY }

/** Why a session ended. */
enum class EndReason { COMPLETED, CANCELLED, FAILED }

/**
 * What a harness session streams. [seq] numbers events within a session, from 1, strictly increasing and never
 * reused: a client that resumes after [seq] N gets exactly the events after N (see [HarnessSession.events]).
 */
sealed interface HarnessEvent {
    val seq: Long

    data class TextDelta(override val seq: Long, val text: String) : HarnessEvent

    /**
     * A tool call began. [approvalId] names the approval it runs under; it must be one Wave Pool granted (and not
     * used before) unless [HarnessToolPolicy] allows the call without asking. Anything else is a self-approval and
     * ends the session (see [HarnessRun]).
     */
    data class ToolCallStarted(
        override val seq: Long, val callId: String, val call: HarnessToolCall, val approvalId: String? = null,
    ) : HarnessEvent

    data class ToolCallFinished(override val seq: Long, val callId: String, val ok: Boolean, val summary: String = "") : HarnessEvent

    /** The harness waits for Wave Pool's decision on [call]; answer with [HarnessSession.respond]. */
    data class ApprovalRequested(override val seq: Long, val approvalId: String, val call: HarnessToolCall) : HarnessEvent

    data class SubagentStarted(
        override val seq: Long, val subagentId: String, val label: String, val parentCallId: String? = null,
    ) : HarnessEvent

    data class SubagentFinished(override val seq: Long, val subagentId: String, val ok: Boolean) : HarnessEvent

    /**
     * The harness finished answering the latest prompt and is idle; the session stays open for the next [HarnessSession.send].
     * [ok] is false when the turn stopped on an error or was interrupted.
     */
    data class TurnEnded(override val seq: Long, val ok: Boolean = true) : HarnessEvent

    /** A problem; [recoverable] errors don't end the session. */
    data class Error(override val seq: Long, val message: String, val recoverable: Boolean = false) : HarnessEvent

    /** The last event of a session. Nothing follows it. */
    data class SessionEnded(override val seq: Long, val reason: EndReason, val message: String? = null) : HarnessEvent
}

/** What a session works on. [workingDir] is the sandbox's folder on the host; the harness never sees beyond it. */
data class SessionRequest(
    val chatId: String,
    val sandboxId: String,
    val workingDir: String,
    /** The sandbox's settings when the session starts; [HarnessRun] reads them again for every decision. */
    val settings: SandboxSettings,
    /** The protocol version negotiated during resolution ([HarnessResolution.Available.protocol]). */
    val protocol: ProtocolVersion,
)

/** A file or folder in a session's working directory; [path] is relative to it. */
data class HarnessFileEntry(val path: String, val folder: Boolean, val size: Long)

/**
 * File operations on a session's working directory. Paths are relative to it and use `/`. Callers in Wave Pool use
 * [ScopedHarnessFiles], which refuses paths that would leave it before the adapter sees them; a host with
 * [HostConstraint.FILE_BOUNDARY] enforces the same boundary on its side.
 */
interface HarnessFiles {
    suspend fun list(path: String): List<HarnessFileEntry>
    suspend fun read(path: String): ByteArray
    suspend fun write(path: String, bytes: ByteArray)
    suspend fun delete(path: String)
}

/**
 * A running harness session. Every method is safe to call again after a reconnect:
 * - [events] replays events after a sequence number, then follows live ones; it completes after [HarnessEvent.SessionEnded].
 * - [send] is idempotent per `requestId`: sending the same request id again (a retry after a lost connection) does
 *   no new work.
 * - [respond] answers an approval once; a repeated answer to the same id is ignored.
 * - [cancel] stops the work; the session then ends with [EndReason.CANCELLED] exactly once. Cancelling again does nothing.
 */
interface HarnessSession {
    val id: String
    val files: HarnessFiles
    fun events(after: Long = 0): Flow<HarnessEvent>
    suspend fun send(prompt: String, requestId: String)
    suspend fun respond(approvalId: String, decision: HarnessDecision)
    suspend fun cancel()
}

/** The result of starting or attaching to a session. */
sealed interface HarnessStart {
    data class Started(val session: HarnessSession) : HarnessStart

    /** No session: [reason] is shown to the owner. */
    data class Refused(val reason: String) : HarnessStart
}

/**
 * An agent runtime Wave Pool can drive: the built-in [NativeWavepoolHarness], OpenCode (#75), Claude Code (#76).
 * The adapter translates the harness's own sessions, tools and permission prompts into this contract and keeps their
 * semantics; it never approves anything itself.
 */
interface HarnessAdapter {
    /** Stable id, stored in `SandboxEntity.harnessId` / `AiChatEntity.harnessId`. */
    val id: String
    val displayName: String

    /** The built-in harness: its chats run through `AiAgent` in `ChatSession`, not through [start]. */
    val isNative: Boolean get() = false

    /** The protocol versions this adapter speaks; negotiated against [HostCapabilities.protocol]. */
    val protocol: ProtocolRange

    /** The kinds of host this adapter can drive the harness on. */
    val hostKinds: Set<HostKind>

    /** Whether this adapter supports the harness [version] a host reports; an unsupported one is rejected. */
    fun supportsVersion(version: String): Boolean = true

    suspend fun start(host: ExecutionHost, request: SessionRequest): HarnessStart

    /**
     * Reattaches to session [sessionId], started earlier with [request] (after a lost connection or process death).
     * The request's settings are the sandbox's current ones; an adapter checks them again as in [start].
     */
    suspend fun attach(host: ExecutionHost, sessionId: String, request: SessionRequest): HarnessStart
}
