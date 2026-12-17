package app.stillwater.ai.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal const val LOCAL_CONTEXT_TOKENS = 4_096

internal interface LocalTextEngine : AutoCloseable {
    /** Reads the model into memory (blocking); [stop] aborts it. */
    fun load()

    /** Clears an earlier [stop]; called before each reply, so a stop sent while it starts still counts. */
    fun reset()

    /** One reply (blocking); [stop] ends it early. */
    fun generate(request: AiRequest, emit: (AiEvent) -> Unit)

    fun stop()
}

/**
 * Keeps at most one on-device chat model in memory between replies, so a conversation doesn't reload it each turn.
 * The chat panel calls [releaseSoon] when it closes or the app goes to the background, and [keep] when it shows
 * again; turning AI off calls [releaseNow]. A release waits for a reply in progress, then frees the memory.
 */
internal class LocalChatModel(
    private val create: (File) -> LocalTextEngine,
    private val checkMemory: (File) -> Unit,
    private val scope: CoroutineScope,
    private val graceMs: Long = RELEASE_GRACE_MS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Loaded(val key: String, val engine: LocalTextEngine)

    private val lock = Mutex()
    @Volatile private var loaded: Loaded? = null
    private val releaseLock = Any()
    private var pendingRelease: Job? = null

    val isLoaded: Boolean get() = loaded != null

    /** Runs [block] with [file] loaded (loading it, or swapping out another model, first). */
    suspend fun <T> use(file: File, block: suspend (LocalTextEngine) -> T): T {
        keep()
        return lock.withLock {
            val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
            val engine = loaded?.takeIf { it.key == key }?.engine ?: run {
                unload()
                checkMemory(file)
                val fresh = withContext(io) { create(file) }
                loadOrClose(fresh)
                loaded = Loaded(key, fresh)
                fresh
            }
            engine.reset()
            block(engine)
        }
    }

    /** Cancels a pending [releaseSoon]. */
    fun keep() = synchronized(releaseLock) {
        pendingRelease?.cancel()
        pendingRelease = null
    }

    /** Frees the model after a short grace period (so turning the phone doesn't reload it). */
    fun releaseSoon() = schedule(graceMs)

    fun releaseNow() = schedule(0)

    private fun schedule(afterMs: Long) = synchronized(releaseLock) {
        pendingRelease?.cancel()
        pendingRelease = scope.launch {
            if (afterMs > 0) delay(afterMs)
            lock.withLock { unload() }
        }
    }

    private suspend fun loadOrClose(engine: LocalTextEngine) {
        try {
            coroutineScope {
                val work = launch(io) { engine.load() }
                try {
                    work.join()
                } catch (e: CancellationException) {
                    engine.stop()
                    throw e
                }
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + io) { engine.close() }
            throw e
        }
    }

    private suspend fun unload() {
        val current = loaded ?: return
        loaded = null
        withContext(NonCancellable + io) { current.engine.close() }
    }

    companion object {
        const val RELEASE_GRACE_MS = 15_000L
    }
}

/**
 * Text and tool calls use the same chat, sandbox and approvals pipeline as server models: the on-device model is
 * offered whatever the chat's sandbox allows (#21), fitted to its small context by [LocalToolSchemas]. A model
 * whose chat template can't call tools gets none (the engine checks the template's capabilities).
 */
internal class LocalModelProvider(
    private val modelName: () -> String,
    private val modelFile: () -> File,
    private val model: LocalChatModel,
) : AiProvider {
    override suspend fun listModels(): List<String> = listOf(modelName())

    override fun chat(request: AiRequest) = channelFlow {
        if (request.messages.any { it.images.isNotEmpty() }) {
            send(AiEvent.Failed("On-device chat supports text. Remove the images and try again."))
            return@channelFlow
        }
        try {
            val file = modelFile()
            model.use(file) { engine ->
                coroutineScope {
                    val work = launch(Dispatchers.Default) {
                        val localRequest = AiRequest(request.model, request.messages, LocalToolSchemas.fit(request.tools))
                        val offered = request.tools.mapTo(HashSet()) { it.name }
                        engine.generate(localRequest) { event ->
                            // Only calls to tools this request offered reach the agent (which checks them again).
                            val safeEvent = when (event) {
                                is AiEvent.ToolCalls -> AiEvent.ToolCalls(event.calls.filter { it.name in offered })
                                else -> event
                            }
                            if (safeEvent !is AiEvent.ToolCalls || safeEvent.calls.isNotEmpty()) trySendBlocking(safeEvent)
                        }
                    }
                    try {
                        work.join()
                    } catch (e: CancellationException) {
                        engine.stop()
                        throw e
                    }
                }
            }
            send(AiEvent.Done)
        } catch (e: IOException) {
            send(AiEvent.Failed(e.message ?: "The on-device model couldn't reply."))
        }
    }
}
