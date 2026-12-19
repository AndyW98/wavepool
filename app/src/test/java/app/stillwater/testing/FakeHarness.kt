package app.stillwater.testing

import app.stillwater.ai.harness.EndReason
import app.stillwater.ai.harness.ExecutionHost
import app.stillwater.ai.harness.HarnessAdapter
import app.stillwater.ai.harness.HarnessDecision
import app.stillwater.ai.harness.HarnessEvent
import app.stillwater.ai.harness.HarnessFileEntry
import app.stillwater.ai.harness.HarnessFiles
import app.stillwater.ai.harness.HarnessSession
import app.stillwater.ai.harness.HarnessStart
import app.stillwater.ai.harness.HostCapabilities
import app.stillwater.ai.harness.HostConstraint
import app.stillwater.ai.harness.HostIdentity
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.HostProbe
import app.stillwater.ai.harness.ProtocolRange
import app.stillwater.ai.harness.SessionRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow

/**
 * A scriptable [ExecutionHost] for tests (#74; reused by #77, #78, #128, #75, #76, #130). Change [capabilities],
 * [reachable] or [failure] between calls; [probes] counts probes.
 */
class FakeExecutionHost(
    override val id: String = "fake-host",
    override val kind: HostKind = HostKind.REMOTE,
    override val displayName: String = "Fake host",
    override val pinnedFingerprint: String? = null,
    var capabilities: HostCapabilities = capabilities(id),
    var reachable: Boolean = true,
    /** Thrown by [probe] when set. */
    var failure: Exception? = null,
    /** The folder that holds a folder per sandbox; null for a host with none. */
    private val workingRoot: String? = "/work",
) : ExecutionHost {
    override fun workingDirFor(sandboxId: String): String? = workingRoot?.let { "$it/$sandboxId" }

    var probes = 0
        private set

    override suspend fun probe(): HostProbe {
        probes++
        failure?.let { throw it }
        return if (reachable) HostProbe.Reachable(capabilities) else HostProbe.Unreachable("no route to host")
    }

    companion object {
        fun capabilities(
            id: String,
            harnesses: Map<String, String> = mapOf(FakeHarnessAdapter.ID to "1.0.0"),
            protocol: ProtocolRange = ProtocolRange.exactly(1, 0),
            enforces: Set<HostConstraint> = HostConstraint.entries.toSet(),
            fingerprint: String? = null,
        ) = HostCapabilities(HostIdentity(id, fingerprint), "host-1.0", protocol, harnesses, enforces)
    }
}

/** A [HarnessAdapter] whose sessions are [FakeHarnessSession]s; [sessions] keeps every one it started. */
class FakeHarnessAdapter(
    override val id: String = ID,
    override val displayName: String = "Fake harness",
    override val protocol: ProtocolRange = ProtocolRange.exactly(1, 0),
    override val hostKinds: Set<HostKind> = setOf(HostKind.REMOTE, HostKind.TERMUX),
    /** Harness versions this adapter accepts; null accepts every version. */
    private val versions: Set<String>? = null,
    /** Called for each new (not repeated) prompt, to script the session's reply. */
    private val onPrompt: suspend FakeHarnessSession.(String) -> Unit = {},
) : HarnessAdapter {
    val sessions = mutableMapOf<String, FakeHarnessSession>()
    val requests = mutableListOf<SessionRequest>()

    override fun supportsVersion(version: String) = versions == null || version in versions

    override suspend fun start(host: ExecutionHost, request: SessionRequest): HarnessStart {
        requests += request
        val session = FakeHarnessSession("session-${sessions.size + 1}", onPrompt)
        sessions[session.id] = session
        return HarnessStart.Started(session)
    }

    override suspend fun attach(host: ExecutionHost, sessionId: String, request: SessionRequest): HarnessStart =
        sessions[sessionId]?.let { HarnessStart.Started(it) } ?: HarnessStart.Refused("No session $sessionId")

    companion object {
        const val ID = "fake"
    }
}

/**
 * An in-memory [HarnessSession] that keeps the contract: numbered events replayed after a cursor, prompts
 * deduplicated by request id ([work] counts the prompts that did work), one answer per approval ([responses]),
 * and a single [EndReason.CANCELLED] end however often [cancel] is called.
 */
class FakeHarnessSession(
    override val id: String,
    private val onPrompt: suspend FakeHarnessSession.(String) -> Unit = {},
) : HarnessSession {
    private val log = MutableStateFlow<List<HarnessEvent>>(emptyList())
    private val requestIds = mutableSetOf<String>()
    val work = mutableListOf<String>()
    val responses = linkedMapOf<String, HarnessDecision>()
    var cancels = 0
        private set
    val fileStore = mutableMapOf<String, ByteArray>()
    val fileCalls = mutableListOf<String>()

    val events: List<HarnessEvent> get() = log.value
    val ended: Boolean get() = log.value.any { it is HarnessEvent.SessionEnded }
    private val nextSeq: Long get() = (log.value.maxOfOrNull { it.seq } ?: 0) + 1

    /** Appends an event, numbered with the next sequence number. Nothing is added after the session ended. */
    fun push(make: (seq: Long) -> HarnessEvent): HarnessEvent? {
        if (ended) return null
        val event = make(nextSeq)
        log.value = log.value + event
        return event
    }

    /** Re-delivers events already sent (a misbehaving transport after reconnect); the run must drop them. */
    fun duplicate(vararg seqs: Long) {
        log.value = log.value + log.value.filter { it.seq in seqs }
    }

    override fun events(after: Long): Flow<HarnessEvent> = flow {
        var sent = 0
        log.collect { list ->
            // Emit only what is new in the log since the last snapshot, and only past the cursor.
            for (event in list.drop(sent)) if (event.seq > after) emit(event)
            sent = list.size
        }
    }

    override suspend fun send(prompt: String, requestId: String) {
        if (!requestIds.add(requestId) || ended) return
        work += prompt
        onPrompt(prompt)
    }

    override suspend fun respond(approvalId: String, decision: HarnessDecision) {
        responses.putIfAbsent(approvalId, decision)
    }

    override suspend fun cancel() {
        cancels++
        push { HarnessEvent.SessionEnded(it, EndReason.CANCELLED) }
    }

    override val files: HarnessFiles = object : HarnessFiles {
        override suspend fun list(path: String) = fileStore.keys.filter { path.isEmpty() || it.startsWith("$path/") }
            .map { HarnessFileEntry(it, false, fileStore.getValue(it).size.toLong()) }.also { fileCalls += "list:$path" }

        override suspend fun read(path: String): ByteArray {
            fileCalls += "read:$path"
            return fileStore[path] ?: error("No file $path")
        }

        override suspend fun write(path: String, bytes: ByteArray) {
            fileCalls += "write:$path"
            fileStore[path] = bytes
        }

        override suspend fun delete(path: String) {
            fileCalls += "delete:$path"
            fileStore.remove(path)
        }
    }
}
