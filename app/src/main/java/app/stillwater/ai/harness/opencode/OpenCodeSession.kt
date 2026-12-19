package app.stillwater.ai.harness.opencode

import app.stillwater.ai.harness.EndReason
import app.stillwater.ai.harness.HarnessDecision
import app.stillwater.ai.harness.HarnessEvent
import app.stillwater.ai.harness.HarnessFileEntry
import app.stillwater.ai.harness.HarnessFiles
import app.stillwater.ai.harness.HarnessSession
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One OpenCode session driven through [OpenCodeApi]. [events] merges OpenCode's durable event stream with its
 * pending permission requests (which aren't durable events) and the end of each turn (OpenCode reports a session
 * idle by dropping it from `/api/session/active`). A lost stream is reopened from the start up to [reconnects] times;
 * the mapper drops what was already passed on.
 */
class OpenCodeSession(
    private val api: OpenCodeApi,
    override val id: String,
    private val workingDir: String,
    private val pollMillis: Long = 500,
    private val quietMillis: Long = 400,
    private val reconnects: Int = 3,
    private val clock: () -> Long = System::currentTimeMillis,
) : HarnessSession {
    private val cancelled = MutableStateFlow(false)
    private val decisions = HashMap<String, HarnessDecision>()

    @Volatile private var mapper: OpenCodeEventMapper? = null

    override val files: HarnessFiles = OpenCodeFiles(api, workingDir)

    override fun events(after: Long): Flow<HarnessEvent> = channelFlow {
        val lock = Mutex()
        val mapper = OpenCodeEventMapper(workingDir, after).also { m ->
            synchronized(decisions) { decisions.forEach { (k, v) -> m.recordDecision(k, v) } }
            this@OpenCodeSession.mapper = m
        }
        var lastEvent = clock()
        suspend fun end(event: HarnessEvent) {
            send(event)
            close()
        }

        launch {
            cancelled.first { it }
            lock.withLock { end(HarnessEvent.SessionEnded(mapper.nextLocalSeq(), EndReason.CANCELLED)) }
        }
        launch {
            while (true) {
                delay(pollMillis)
                try {
                    val pending = api.permissions(id)
                    lock.withLock { pending.forEach { p -> mapper.onPermission(p)?.let { send(it) } } }
                    val idle = lock.withLock { mapper.busy && pending.isEmpty() && clock() - lastEvent >= quietMillis }
                    if (idle && !api.isActive(id)) lock.withLock { mapper.onIdle()?.let { send(it) } }
                } catch (_: OpenCodeException) {
                    // The event stream's reconnects decide when the host is gone; a missed poll is retried.
                }
            }
        }
        var failures = 0
        while (true) {
            try {
                api.events(id).collect { json ->
                    failures = 0
                    lock.withLock {
                        lastEvent = clock()
                        mapper.onDurable(json).forEach { send(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OpenCodeException) {
                if (e.status == 401 || ++failures > reconnects) {
                    lock.withLock { end(HarnessEvent.Error(mapper.nextLocalSeq(), e.message ?: "OpenCode failed", recoverable = false)) }
                    return@channelFlow
                }
                delay(500L * failures)
            }
        }
    }

    override suspend fun send(prompt: String, requestId: String) {
        check(!cancelled.value) { "The session was cancelled" }
        api.prompt(id, messageId(requestId), prompt)
    }

    override suspend fun respond(approvalId: String, decision: HarnessDecision) {
        synchronized(decisions) { decisions[approvalId] = decision }
        mapper?.recordDecision(approvalId, decision)
        api.reply(id, approvalId, allow = decision == HarnessDecision.ALLOW_ONCE)
    }

    override suspend fun cancel() {
        if (cancelled.value) return
        try {
            api.interrupt(id)
        } finally {
            cancelled.value = true
        }
    }

    companion object {
        /** OpenCode message ids start with `msg_`; the same request id always gives the same message id. */
        fun messageId(requestId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(requestId.toByteArray())
            return "msg_wp" + digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}

/** A session's folder through OpenCode's file API, which only reads: changes go through the harness's own tools. */
class OpenCodeFiles(private val api: OpenCodeApi, private val workingDir: String) : HarnessFiles {
    override suspend fun list(path: String): List<HarnessFileEntry> =
        api.list(workingDir, path).map { (p, folder) -> HarnessFileEntry(p, folder, size = 0) }

    override suspend fun read(path: String): ByteArray = api.read(workingDir, path)

    override suspend fun write(path: String, bytes: ByteArray) =
        throw UnsupportedOperationException("OpenCode’s file API is read-only; ask OpenCode to change the file.")

    override suspend fun delete(path: String) =
        throw UnsupportedOperationException("OpenCode’s file API is read-only; ask OpenCode to delete the file.")
}
