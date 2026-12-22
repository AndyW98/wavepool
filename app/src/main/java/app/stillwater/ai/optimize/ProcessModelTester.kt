package app.stillwater.ai.optimize

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.actions.toolSpec
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.models.ModelPool
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.AiToolSpec
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException

/** One [ModelTestResult] as sent back by the test process: [metrics], or why there are none. */
@Serializable
internal data class TestReport(val metrics: ModelMetrics? = null, val reason: String? = null) {
    fun result() = metrics?.let { ModelTestResult.Measured(it) } ?: ModelTestResult.Failed(reason ?: "The test gave no result.")

    companion object {
        fun of(result: ModelTestResult) = when (result) {
            is ModelTestResult.Measured -> TestReport(metrics = result.metrics)
            is ModelTestResult.Failed -> TestReport(reason = result.reason)
        }
    }
}

internal val testJson = Json { ignoreUnknownKeys = true }

internal sealed interface TestEvent {
    /** Some work was done. */
    data object Step : TestEvent
    data class Done(val reports: String) : TestEvent
}

/** A test process that has accepted its one command. */
internal interface TestConnection {
    /** Closed when the process dies. */
    val events: ReceiveChannel<TestEvent>

    /** Ends the process whatever it is doing, and returns once it's gone. */
    suspend fun end()
}

/** Starts test processes: [BoundTestProcess] on a device, fakes in tests. */
internal fun interface TestProcess {
    /** Starts a new process on [command], a [TestCommand] as JSON. */
    @Throws(IOException::class)
    suspend fun start(command: String): TestConnection
}

/** The built-in tools a text-only chat model can get, as a sandbox that allows everything offers them. */
internal fun List<AiAction>.toolTestSpecs(): List<AiToolSpec> =
    filter { it !is AiActionSequence && (it !is BrowserAction || !it.imageOutput) }.map { it.toolSpec() }

/**
 * Tests models in a process of their own, a new one for every test: a model that crashes, hangs or runs out of memory takes
 * only that process with it. Before a test it waits for the device to cool, for the person to stop using voice, the
 * on-device chat model or the microphone, and frees the models the app itself has loaded.
 */
internal class ProcessModelTester(
    private val process: TestProcess,
    private val heat: HeatGate,
    private val enabled: Flow<Boolean>,
    /** True while the person uses voice, on-device chat or the microphone. */
    private val busy: Flow<Boolean>,
    /** Frees the app's own loaded models, and returns when they're gone. */
    private val freeModels: suspend () -> Unit,
    private val tools: () -> List<AiToolSpec>,
) : ModelTester {
    private val oneAtATime = Mutex()

    override val cooling: Flow<Boolean> get() = heat.cooling

    override suspend fun test(request: ModelTestRequest): ModelTestResult = run(listOf(request), together = false).single()

    override suspend fun testTogether(requests: List<ModelTestRequest>): List<ModelTestResult> =
        if (requests.isEmpty()) emptyList() else run(requests, together = true)

    private suspend fun run(requests: List<ModelTestRequest>, together: Boolean): List<ModelTestResult> = oneAtATime.withLock {
        try {
            whileEnabled {
                heat.awaitCool()
                busy.first { !it }
                freeModels()
                val connection = start(testJson.encodeToString(TestCommand.serializer(), command(requests, together)))
                try {
                    follow(connection, requests)
                } finally {
                    withContext(NonCancellable) { connection.end() }
                }
            }
        } catch (e: IOException) {
            requests.map { ModelTestResult.Failed(e.message ?: START_FAILED) }
        }
    }

    /** Runs [block] unless AI is off, and stops it when AI is turned off. */
    private suspend fun <T> whileEnabled(block: suspend () -> T): T = coroutineScope {
        if (!enabled.first()) throw IOException(AI_OFF)
        val watcher = launch { enabled.first { !it }; throw IOException(AI_OFF) }
        block().also { watcher.cancel() }
    }

    private fun command(requests: List<ModelTestRequest>, together: Boolean) = TestCommand(
        requests.map { r ->
            TestJob(
                r.job, r.file.path, r.threads,
                listener = r.listener?.path?.takeUnless { together }, // it would add to the memory and the load
                quick = r.quick,
                voice = if (r.job == OptimizerJob.READ_ALOUD) voiceModel(r.spec) else null,
            )
        },
        together,
        tools = if (requests.any { it.job == OptimizerJob.CHAT }) tools().map { TestTool(it.name, it.description, it.parametersJsonSchema) } else emptyList(),
    )

    private fun voiceModel(spec: ModelSpec): UseCase? =
        ModelPool.candidates(OptimizerJob.READ_ALOUD).firstOrNull { it.spec.id == spec.id }?.useCase

    /** Android can hold back a process that has crashed repeatedly, which isn't the next model's fault: wait and try again. */
    private suspend fun start(command: String): TestConnection = try {
        process.start(command)
    } catch (_: IOException) {
        delay(START_RETRY_MS)
        process.start(command)
    }

    private suspend fun follow(connection: TestConnection, requests: List<ModelTestRequest>): List<ModelTestResult> {
        fun all(result: ModelTestResult) = requests.map { result }
        val stepMs = if (requests.any { it.job == OptimizerJob.ISOLATE_PART }) ISOLATE_STEP_MS else STEP_MS
        return withTimeoutOrNull(if (requests.all { it.quick }) QUICK_LIMIT_MS else LIMIT_MS) {
            while (true) {
                val received = withTimeoutOrNull(stepMs) { connection.events.receiveCatching() }
                    ?: return@withTimeoutOrNull all(ModelTestResult.Failed(STUCK))
                when (val event = received.getOrNull()) {
                    null -> return@withTimeoutOrNull all(ModelTestResult.Failed(DIED, crashed = true))
                    TestEvent.Step -> Unit
                    is TestEvent.Done -> return@withTimeoutOrNull testJson.decodeFromString<List<TestReport>>(event.reports).map { it.result() }
                }
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        } ?: all(ModelTestResult.Failed(TOO_SLOW))
    }

    companion object {
        const val LIMIT_MS = 30 * 60_000L
        const val QUICK_LIMIT_MS = 10 * 60_000L

        /** The longest one piece of work may take: loading a model, a sentence, a recording's half minute, a reply's next word. */
        const val STEP_MS = 4 * 60_000L

        /** Part isolation does its whole test in one piece. */
        const val ISOLATE_STEP_MS = 15 * 60_000L
        const val START_RETRY_MS = 60_000L

        const val AI_OFF = "AI is off."
        const val START_FAILED = "Android didn't start the test."
        const val DIED = "It crashed or ran out of memory."
        const val STUCK = "It stopped responding."
        const val TOO_SLOW = "It took too long."
    }
}
