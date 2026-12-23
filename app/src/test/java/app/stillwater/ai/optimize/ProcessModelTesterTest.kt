package app.stillwater.ai.optimize

import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ProcessModelTesterTest {
    private val log = mutableListOf<String>()
    private val commands = mutableListOf<TestCommand>()
    private val enabled = MutableStateFlow(true)
    private val busy = MutableStateFlow(false)
    private val ok = ModelMetrics(waitMs = 5, wordErrorRate = 0.1, spokenInFull = true, tasksCorrect = 12, tasksTotal = 13)

    /** Each started process runs the next of [scripts]; when a script returns, the process has died. */
    private fun TestScope.tester(vararg scripts: suspend Channel<TestEvent>.() -> Unit): ProcessModelTester {
        val left = scripts.toMutableList()
        val process = TestProcess { command ->
            log += "start"
            commands += testJson.decodeFromString(TestCommand.serializer(), command)
            val script = left.removeAt(0)
            val events = Channel<TestEvent>(Channel.UNLIMITED)
            if (script === refuses) throw IOException("refused")
            val work = backgroundScope.launch { script(events); events.close() }
            object : TestConnection {
                override val events = events
                override suspend fun end() { work.cancelAndJoin(); log += "end" }
            }
        }
        return ProcessModelTester(
            process, HeatGate({ null }, { 0 }, { currentTime }), enabled, busy, freeModels = { log += "free" }, tools = { emptyList() },
        )
    }

    private val refuses: suspend Channel<TestEvent>.() -> Unit = {}
    private fun works(vararg metrics: ModelMetrics): suspend Channel<TestEvent>.() -> Unit = {
        send(TestEvent.Step)
        delay(1_000)
        send(TestEvent.Done(testJson.encodeToString(ListSerializer(TestReport.serializer()), metrics.map { TestReport(it) })))
        awaitCancellation()
    }
    private val crashes: suspend Channel<TestEvent>.() -> Unit = { send(TestEvent.Step); delay(1_000) }
    private val hangs: suspend Channel<TestEvent>.() -> Unit = { send(TestEvent.Step); awaitCancellation() }

    private fun request(job: OptimizerJob = OptimizerJob.CHAT, spec: ModelSpec = ModelRegistry.chatModel, quick: Boolean = false) =
        ModelTestRequest(job, spec, File("/models/m"), threads = 6, listener = File("/models/ears"), quick = quick)

    @Test fun `a test frees the app's models, runs in a process of its own and ends it`() = runTest {
        val tester = tester(works(ok), works(ok))
        assertEquals(ModelTestResult.Measured(ok), tester.test(request()))
        tester.test(request())
        assertEquals(listOf("free", "start", "end", "free", "start", "end"), log)
        assertEquals(TestJob(OptimizerJob.CHAT, "/models/m", 6, "/models/ears"), commands.first().jobs.single())
    }

    @Test fun `a voice is sent with the engine that runs it`() = runTest {
        tester(works(ok)).test(request(OptimizerJob.READ_ALOUD, ModelRegistry.pocketTts))
        assertEquals(UseCase.VOICE_POCKET, commands.single().jobs.single().voice)
    }

    @Test fun `a process that dies fails the model and the next test gets a new one`() = runTest {
        val tester = tester(crashes, works(ok))
        assertEquals(ModelTestResult.Failed(ProcessModelTester.DIED, crashed = true), tester.test(request()))
        assertEquals(ModelTestResult.Measured(ok), tester.test(request()))
        assertEquals(2, log.count { it == "start" })
    }

    @Test fun `a hung model is ended and failed`() = runTest {
        assertEquals(ModelTestResult.Failed(ProcessModelTester.STUCK), tester(hangs).test(request()))
        assertEquals(ProcessModelTester.STEP_MS, currentTime)
        assertEquals("end", log.last())
    }

    @Test fun `a model that keeps working for too long is ended and failed`() = runTest {
        val slow: suspend Channel<TestEvent>.() -> Unit = { while (true) { delay(60_000); send(TestEvent.Step) } }
        val tester = tester(slow, slow)
        assertEquals(ModelTestResult.Failed(ProcessModelTester.TOO_SLOW), tester.test(request()))
        assertEquals(ProcessModelTester.LIMIT_MS, currentTime)
        tester.test(request(quick = true))
        assertTrue(currentTime < ProcessModelTester.LIMIT_MS + ProcessModelTester.QUICK_LIMIT_MS + HeatGate.ASK_EVERY_MS)
        assertEquals("end", log.last())
    }

    @Test fun `cancelling a test ends its process`() = runTest {
        val tester = tester(hangs, works(ok))
        val test = launch { tester.test(request()) }
        runCurrent()
        assertEquals("start", log.last())
        test.cancelAndJoin()
        assertEquals("end", log.last())
        assertEquals(ModelTestResult.Measured(ok), tester.test(request()))
    }

    @Test fun `turning AI off ends the test and none starts while it's off`() = runTest {
        val tester = tester(hangs)
        val test = async { tester.test(request()) }
        runCurrent()
        enabled.value = false
        assertEquals(ModelTestResult.Failed(ProcessModelTester.AI_OFF), test.await())
        assertEquals("end", log.last())
        assertEquals(ModelTestResult.Failed(ProcessModelTester.AI_OFF), tester.test(request()))
        assertEquals(1, log.count { it == "start" })
    }

    @Test fun `a test waits while the person uses a model or the microphone`() = runTest {
        busy.value = true
        val test = async { tester(works(ok)).test(request()) }
        delay(100_000)
        assertTrue(log.isEmpty())
        busy.value = false
        assertEquals(ModelTestResult.Measured(ok), test.await())
    }

    @Test fun `a process Android holds back is tried once more, later`() = runTest {
        val tester = tester(refuses, works(ok), refuses, refuses)
        assertEquals(ModelTestResult.Measured(ok), tester.test(request()))
        assertTrue(currentTime >= ProcessModelTester.START_RETRY_MS)
        assertEquals(ModelTestResult.Failed("refused", crashed = false), tester.test(request()))
    }

    @Test fun `models tested together share a process, their results and their crash`() = runTest {
        val other = ModelMetrics(waitMs = 9)
        val tester = tester(works(ok, other), crashes)
        val requests = listOf(request(OptimizerJob.SPEAK_TO_ASSISTANT), request())
        assertEquals(listOf(ModelTestResult.Measured(ok), ModelTestResult.Measured(other)), tester.testTogether(requests))
        assertTrue(commands.single().together)
        assertTrue(commands.single().jobs.all { it.listener == null })
        assertEquals(List(2) { ModelTestResult.Failed(ProcessModelTester.DIED, crashed = true) }, tester.testTogether(requests))
        assertEquals(emptyList<ModelTestResult>(), tester.testTogether(emptyList()))
    }

    @Test fun `only one test runs at a time`() = runTest {
        val tester = tester(works(ok), works(ok))
        listOf(async { tester.test(request()) }, async { tester.test(request()) }).forEach { it.await() }
        assertEquals(listOf("free", "start", "end", "free", "start", "end"), log)
        assertFalse(busy.value)
    }
}
