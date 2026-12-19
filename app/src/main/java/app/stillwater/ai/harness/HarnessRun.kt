package app.stillwater.ai.harness

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where a client is in a session, so a reconnect continues without repeating work: the last event handled, the
 * approvals already answered (a re-delivered request isn't asked again) and the granted approvals already used by
 * a tool call (an approval allows one call). Serializable so a later ticket can keep it with the chat.
 */
@Serializable
data class ResumeCursor(
    val sessionId: String,
    val lastSeq: Long = 0,
    val answered: Map<String, HarnessDecision> = emptyMap(),
    val used: Set<String> = emptySet(),
) {
    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): ResumeCursor? = runCatching { Json.decodeFromString(serializer(), text) }.getOrNull()
    }
}

/**
 * Drives one harness session for a chat: follows its events from [cursor], answers approval requests through
 * [gate], and stops the session if the harness acts without approval. Events are passed on exactly once across
 * reconnects: start a new [HarnessRun] with the previous run's [cursor] on the session from [HarnessAdapter.attach].
 */
class HarnessRun(
    private val session: HarnessSession,
    private val gate: HarnessApprovalGate,
    cursor: ResumeCursor = ResumeCursor(session.id),
) {
    init {
        require(cursor.sessionId == session.id) { "Cursor belongs to session ${cursor.sessionId}" }
    }

    /** Advanced after each event is fully handled; save it to resume later. */
    @Volatile
    var cursor: ResumeCursor = cursor
        private set

    /**
     * The session's events after [cursor], each once, ending with [HarnessEvent.SessionEnded]. Approval requests
     * are answered before the flow moves on. A tool call that runs without the approval it needs is a self-approval:
     * the session is cancelled and an unrecoverable [HarnessEvent.Error] is emitted before its end.
     */
    fun events(): Flow<HarnessEvent> = session.events(after = cursor.lastSeq).transformWhile { event ->
        if (event.seq <= cursor.lastSeq) return@transformWhile true // a duplicate after reconnect
        when (event) {
            is HarnessEvent.ApprovalRequested -> {
                emit(event)
                val known = cursor.answered[event.approvalId]
                val decision = known ?: gate.decide(event.call)
                session.respond(event.approvalId, decision)
                cursor = cursor.copy(lastSeq = event.seq, answered = cursor.answered + (event.approvalId to decision))
                true
            }
            is HarnessEvent.ToolCallStarted -> {
                val violation = violation(event)
                if (violation != null) {
                    withContext(NonCancellable) { session.cancel() }
                    cursor = cursor.copy(lastSeq = event.seq)
                    emit(HarnessEvent.Error(event.seq, violation))
                    emit(HarnessEvent.SessionEnded(event.seq, EndReason.FAILED, violation))
                    false
                } else {
                    val approval = event.approvalId
                    cursor = cursor.copy(lastSeq = event.seq, used = if (approval != null) cursor.used + approval else cursor.used)
                    emit(event)
                    true
                }
            }
            else -> {
                cursor = cursor.copy(lastSeq = event.seq)
                emit(event)
                event !is HarnessEvent.SessionEnded
            }
        }
    }

    /** Asks the harness to stop; the flow from [events] then ends with [EndReason.CANCELLED]. */
    suspend fun cancel() = session.cancel()

    /** Why [event] isn't allowed to run, or null when it is. */
    private suspend fun violation(event: HarnessEvent.ToolCallStarted): String? {
        val approval = event.approvalId
        return when (val preflight = gate.preflight(event.call)) {
            is HarnessPreflight.Refuse -> "${event.call.name} ran although this sandbox refuses it. ${preflight.reason}"
            HarnessPreflight.Allow -> null
            is HarnessPreflight.Ask -> when {
                approval == null || cursor.answered[approval] != HarnessDecision.ALLOW_ONCE ->
                    "${event.call.name} ran without the owner's approval; the harness was stopped."
                approval in cursor.used -> "${event.call.name} reused an approval; the harness was stopped."
                else -> null
            }
        }
    }
}
