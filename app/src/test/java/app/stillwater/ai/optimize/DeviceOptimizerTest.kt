package app.stillwater.ai.optimize

import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.models.ModelRegistry.chatModel
import app.stillwater.ai.models.ModelRegistry.compactChatModel
import app.stillwater.ai.models.ModelRegistry.isolatePart
import app.stillwater.ai.models.ModelRegistry.kokoro
import app.stillwater.ai.models.ModelRegistry.pocketTts
import app.stillwater.ai.models.ModelRegistry.supertonic
import app.stillwater.ai.models.ModelRegistry.whisperBase
import app.stillwater.ai.models.ModelRegistry.whisperSmall
import app.stillwater.ai.models.ModelSetupException
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.speech.OnDeviceVoice
import app.stillwater.ai.speech.SpeechBackend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceOptimizerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var f: OptimizerFixture

    @Before fun setUp() { f = OptimizerFixture(tmp.newFolder()) }
    @After fun tearDown() = f.close()

    private fun test(block: suspend TestScope.() -> Unit) = runTest(timeout = 3.minutes) {
        f.launch(this)
        block()
    }

    /** Starts a run and does the background job's part. */
    private suspend fun TestScope.optimize(accepted: Set<String> = emptySet()): RunEnd {
        f.optimizer.start(accepted)
        return f.optimizer.run()
    }

    private val summary get() = when (val s = f.optimizer.state.value) {
        is OptimizerState.Finished -> s.summary
        is OptimizerState.Idle -> s.last!!
        else -> throw AssertionError("$s")
    }

    private fun verdicts() = summary.outcomes.associate { it.job to (it.verdict to it.model) }
    private fun outcome(job: OptimizerJob) = summary.outcomes.single { it.job == job }
    private fun ready(useCase: UseCase) = f.store.readyFile(useCase)?.readText()
    private suspend fun default() = f.dao.getDefaultConnection()

    // ---- Choosing ----

    @Test fun `a fast device gets the best of each job and everything switches over`() = test {
        f.usedBefore()
        assertEquals(RunEnd.DONE, optimize(setOf(supertonic.id)))
        assertEquals(
            mapOf(
                OptimizerJob.CHAT to (JobVerdict.WORKS to chatModel.name),
                OptimizerJob.SPEAK_TO_ASSISTANT to (JobVerdict.WORKS to whisperSmall.name),
                OptimizerJob.TRANSCRIBE_RECORDINGS to (JobVerdict.WORKS to whisperSmall.name),
                OptimizerJob.READ_ALOUD to (JobVerdict.WORKS to supertonic.name),
                OptimizerJob.ISOLATE_PART to (JobVerdict.WORKS to isolatePart.name),
            ),
            verdicts(),
        )
        assertEquals(chatModel.id, ready(UseCase.CHAT_ON_DEVICE))
        assertEquals(whisperSmall.id, ready(UseCase.SPEAK_TO_ASSISTANT))
        assertEquals(SpeechBackend.ON_DEVICE, f.settings.speech.value.output)
        assertEquals(UseCase.VOICE_SUPERTONIC, OnDeviceVoice.parse(f.settings.speech.value.onDeviceVoice).model)
        assertEquals(1.25f, f.settings.speech.value.speechRate)
        assertEquals(AiProviderType.ON_DEVICE, default()!!.providerType)
        assertEquals(listOf("Cloud", "On this device"), f.dao.connections().map { it.name })
        // Later candidates weren't needed, and what was replaced is gone.
        assertFalse(pocketTts.id in f.downloaded)
        assertEquals(setOf(chatModel.id, whisperSmall.id, supertonic.id, isolatePart.id), f.installed())
        assertEquals(emptySet<String>(), f.staged())
        assertTrue(summary.canUndo)
    }

    @Test fun `every voice is checked by the speech model that was chosen`() = test {
        optimize()
        val voice = f.tester.tested.first { it.job == OptimizerJob.READ_ALOUD }
        assertEquals(whisperSmall.installedFileName, voice.listener!!.name)
        assertNull(f.tester.tested.first { it.job == OptimizerJob.CHAT }.listener)
    }

    @Test fun `a slow device steps down to what is comfortable`() = test {
        f.tester.slowness = 3.0
        optimize()
        assertEquals(JobVerdict.WORKS to compactChatModel.name, verdicts()[OptimizerJob.CHAT]) // Gemma writes 6.7 tokens a second
        assertEquals(JobVerdict.WORKS to whisperBase.name, verdicts()[OptimizerJob.SPEAK_TO_ASSISTANT])
        assertEquals(JobVerdict.WORKS to whisperSmall.name, verdicts()[OptimizerJob.TRANSCRIBE_RECORDINGS])
        // No voice is comfortable: the fastest of those that work.
        assertEquals(JobVerdict.SLOW to pocketTts.name, verdicts()[OptimizerJob.READ_ALOUD])
        assertEquals(setOf(compactChatModel, whisperBase, whisperSmall, pocketTts, isolatePart).map { it.id }.toSet(), f.installed())
    }

    @Test fun `the fastest slow model goes by its total time, not by its ratio to the audio's length`() = test {
        f.tester.broken = setOf(chatModel, whisperSmall)
        f.tester.slowness = 10.0
        optimize(setOf(supertonic.id))
        assertEquals(JobVerdict.SLOW to pocketTts.name, verdicts()[OptimizerJob.READ_ALOUD])
        assertEquals(listOf(kokoro.name, supertonic.name, pocketTts.name), outcome(OptimizerJob.READ_ALOUD).tried.map { it.name })
    }

    @Test fun `a model that is far too large for the device's speed isn't downloaded`() = test {
        f.tester.slowness = 20.0
        optimize()
        assertFalse(chatModel.id in f.downloaded)
        val tried = outcome(OptimizerJob.CHAT).tried
        assertEquals("Too large for this device's speed, so it wasn't tested", (tried.first().result as ModelTestResult.Failed).reason)
        assertEquals(JobVerdict.SLOW to compactChatModel.name, verdicts()[OptimizerJob.CHAT])
    }

    @Test fun `a very limited device turns off what can't run and says why`() = test {
        f.usedBefore()
        f.device.totalMemoryBytes = 1_400_000_000L
        f.device.unsupported = setOf(OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.TRANSCRIBE_RECORDINGS, OptimizerJob.ISOLATE_PART)
        optimize()
        assertEquals(JobVerdict.OFF to null, verdicts()[OptimizerJob.SPEAK_TO_ASSISTANT])
        assertEquals(JobVerdict.OFF to null, verdicts()[OptimizerJob.CHAT])
        assertEquals(JobVerdict.OFF to null, verdicts()[OptimizerJob.ISOLATE_PART])
        assertEquals(JobVerdict.WORKS to pocketTts.name, verdicts()[OptimizerJob.READ_ALOUD])
        outcome(OptimizerJob.ISOLATE_PART).tried.single().result.let {
            assertEquals("This device's processor can't run it", (it as ModelTestResult.Failed).reason)
        }
        assertEquals(listOf(pocketTts.id), f.downloaded)
        assertEquals(SpeechBackend.OFF, f.settings.speech.value.input)
        assertNull(f.tester.tested.first().listener)
        assertEquals("cloud", default()!!.id) // no on-device chat to switch to; the connection stays as it was
    }

    @Test fun `a chat model the app would refuse to load isn't chosen`() = test {
        f.device.freeMemory = 3_000_000_000L
        optimize()
        assertEquals(JobVerdict.WORKS to compactChatModel.name, verdicts()[OptimizerJob.CHAT])
        assertFalse(chatModel in f.tester.full(OptimizerJob.CHAT))
    }

    @Test fun `there's no English voice for another language, but chat and speech recognition work`() = test {
        f.device.language = "de"
        f.settings.setSpeech(f.settings.speech.value.copy(output = SpeechBackend.ELEVENLABS))
        optimize()
        assertEquals(JobVerdict.OFF to null, verdicts()[OptimizerJob.READ_ALOUD])
        assertEquals(SpeechBackend.OFF, f.settings.speech.value.output)
        assertEquals(JobVerdict.WORKS, verdicts().getValue(OptimizerJob.SPEAK_TO_ASSISTANT).first)
    }

    @Test fun `Android's own voice stays when none of the app's suits the language, and gives way when one does`() = test {
        f.settings.setSpeech(f.settings.speech.value.copy(output = SpeechBackend.ANDROID))
        f.device.language = "de"
        optimize()
        assertEquals(JobVerdict.KEPT_ANDROID, outcome(OptimizerJob.READ_ALOUD).verdict)
        assertEquals(SpeechBackend.ANDROID, f.settings.speech.value.output)
        f.device.language = "en"
        optimize()
        assertEquals(JobVerdict.WORKS, outcome(OptimizerJob.READ_ALOUD).verdict)
        assertEquals(SpeechBackend.ON_DEVICE, f.settings.speech.value.output)
    }

    @Test fun `terms have to be accepted and left-out models are never touched`() = test {
        assertEquals(listOf(supertonic), f.optimizer.plan().needsAcceptance)
        optimize()
        assertEquals(JobVerdict.WORKS to pocketTts.name, verdicts()[OptimizerJob.READ_ALOUD])
        assertFalse(supertonic.id in f.downloaded)
        assertEquals(
            setOf(kokoro, pocketTts, chatModel, compactChatModel, whisperSmall, whisperBase, isolatePart).map { it.id }.toSet(),
            f.downloaded.toSet(),
        )
        val names = outcome(OptimizerJob.READ_ALOUD).tried.map { it.name }
        assertEquals(setOf(supertonic.name, kokoro.name, pocketTts.name), names.toSet())
    }

    @Test fun `a model the person added is left alone`() = test {
        f.usedBefore()
        assertNull(f.store.useCustom(UseCase.CHAT_ON_DEVICE, "content://mine"))
        val before = f.store.savedUse(UseCase.CHAT_ON_DEVICE)
        assertEquals(listOf(OptimizerJob.CHAT), f.optimizer.plan().keptCustom)
        optimize()
        assertEquals(JobVerdict.KEPT_CUSTOM, outcome(OptimizerJob.CHAT).verdict)
        assertEquals("GGUF-mine", ready(UseCase.CHAT_ON_DEVICE))
        assertEquals(before, f.store.savedUse(UseCase.CHAT_ON_DEVICE))
        assertEquals("cloud", default()!!.id)
        assertFalse(chatModel.id in f.downloaded)
        assertTrue(f.optimizer.undo().isNotEmpty())
        f.optimizer.undo(downloadMissing = true)
        assertEquals("GGUF-mine", ready(UseCase.CHAT_ON_DEVICE))
    }

    @Test fun `a faster thread count is kept, and can bring a slow model within the limits`() = test {
        f.device.threadOptions = listOf(2, 6)
        f.tester.slowness = 3.0
        optimize()
        assertEquals(JobVerdict.WORKS to pocketTts.name, verdicts()[OptimizerJob.READ_ALOUD]) // 1.98 s, or 0.99 s with 2 threads
        assertEquals(2, f.store.threads(UseCase.VOICE_POCKET))
        assertEquals(2, f.store.threads(UseCase.CHAT_ON_DEVICE))
        assertEquals(setOf(2), f.tester.testedTogether.last().map { it.threads }.toSet())
        assertTrue(f.tester.tested.filter { it.threads == 6 }.all { it.quick })
    }

    @Test fun `when the models don't keep up together the heaviest steps down`() = test {
        f.tester.together = { team ->
            if (team.any { it.spec == chatModel }) team.map { ModelTestResult.Failed("Out of memory", crashed = true) } else null
        }
        optimize()
        assertEquals(JobVerdict.WORKS to compactChatModel.name, verdicts()[OptimizerJob.CHAT])
        assertEquals(JobVerdict.WORKS to whisperSmall.name, verdicts()[OptimizerJob.SPEAK_TO_ASSISTANT])
        assertEquals(2, f.tester.testedTogether.size)
        assertFalse(chatModel.id in f.installed())
    }

    @Test fun `with nothing lighter left the ones that fall behind together are called slow`() = test {
        f.tester.together = { team ->
            team.map { if (it.job == OptimizerJob.READ_ALOUD) ModelTestResult.Measured(ModelMetrics(waitMs = 9_000)) else f.tester.result(it) }
        }
        optimize()
        assertEquals(JobVerdict.SLOW to pocketTts.name, verdicts()[OptimizerJob.READ_ALOUD])
        assertEquals(JobVerdict.WORKS to compactChatModel.name, verdicts()[OptimizerJob.CHAT])
        assertEquals(JobVerdict.WORKS to whisperBase.name, verdicts()[OptimizerJob.SPEAK_TO_ASSISTANT])
    }

    @Test fun `the plan counts what is missing`() = test {
        val all = f.optimizer.plan()
        assertEquals(listOf(chatModel, compactChatModel, whisperSmall, whisperBase, kokoro, supertonic, pocketTts, isolatePart).sumOf { it.downloadBytes }, all.maxDownloadBytes)
        assertTrue(all.hasRoom)
        f.install(chatModel, isolatePart)
        val rest = f.optimizer.plan()
        assertEquals(all.maxDownloadBytes - chatModel.downloadBytes - isolatePart.downloadBytes, rest.maxDownloadBytes)
        assertTrue(rest.freeSpaceNeededBytes < all.freeSpaceNeededBytes)
        f.device.freeSpace = 1_000_000L
        assertFalse(f.optimizer.plan().hasRoom)
    }

    // ---- Stopping, failing, waiting ----

    @Test fun `stopping changes nothing and the next start carries on`() = test {
        f.usedBefore()
        val before = f.setup()
        val reached = CompletableDeferred<Unit>()
        f.tester.onTest = { if (it.job == OptimizerJob.CHAT && !it.quick) { reached.complete(Unit); awaitCancellation() } }
        f.optimizer.start()
        val job = backgroundScope.async { f.optimizer.run() }
        reached.await()
        f.optimizer.stop()
        assertEquals(RunEnd.STOPPED, job.await())
        testScheduler.runCurrent()
        assertEquals(OptimizerState.Idle(), f.optimizer.state.value)
        assertEquals(before, f.setup())
        assertEquals("cancel", f.jobs.asked.last())
        assertEquals("a job Android starts anyway does nothing", RunEnd.STOPPED, f.optimizer.run())

        f.tester.onTest = {}
        val tested = f.tester.tested.map { listOf(it.job, it.spec, it.quick) }
        assertEquals(RunEnd.DONE, optimize())
        val all = f.tester.tested.map { listOf(it.job, it.spec, it.quick) }
        assertEquals(tested, all.take(tested.size))
        assertEquals(all.distinct(), all)
        assertEquals(f.downloaded.distinct(), f.downloaded)
    }

    @Test fun `Android stopping the job is a pause`() = test {
        val reached = CompletableDeferred<Unit>()
        f.tester.onTest = { reached.complete(Unit); awaitCancellation() }
        f.optimizer.start()
        repeat(4) { // more often than a test may be begun without an end
            val job = backgroundScope.launch { f.optimizer.run() }
            reached.await()
            testScheduler.runCurrent()
            job.cancelAndJoin()
            assertEquals(OptimizerPause.APP_CLOSED, (f.optimizer.state.value as OptimizerState.Running).pause)
        }
        f.tester.onTest = {}
        assertEquals(RunEnd.DONE, f.optimizer.run())
        assertEquals(JobVerdict.WORKS, outcome(OptimizerJob.SPEAK_TO_ASSISTANT).verdict)
    }

    @Test fun `it waits for Wi-Fi and may use mobile data once that's allowed`() = test {
        f.device.metered = true
        assertEquals(RunEnd.WAITING_FOR_NETWORK, optimize())
        assertEquals(OptimizerPause.WIFI, (f.optimizer.state.value as OptimizerState.Running).pause)
        assertEquals("online wifiOnly=true replace=false", f.jobs.asked.last())
        testScheduler.runCurrent()
        f.store.setWifiOnly(false)
        testScheduler.runCurrent()
        assertEquals("online wifiOnly=false replace=true", f.jobs.asked.last())
        assertEquals(RunEnd.DONE, f.optimizer.run())
    }

    @Test fun `losing the network in a download waits, and a server that keeps failing ends the run unchanged`() = test {
        f.usedBefore()
        val before = f.setup()
        f.onFetch = { f.device.online = false; throw IOException("reset") }
        assertEquals(RunEnd.WAITING_FOR_NETWORK, optimize())
        f.device.online = true
        f.onFetch = { throw IOException("HTTP 500") }
        assertEquals(RunEnd.FAILED, f.optimizer.run())
        val failed = f.optimizer.state.value as OptimizerState.Failed
        assertEquals("Download failed: HTTP 500. Your setup is as it was.", failed.message)
        assertEquals(before, f.setup())
        f.optimizer.dismiss()
        testScheduler.runCurrent()
        assertEquals(OptimizerState.Idle(), f.optimizer.state.value)
        f.onFetch = {}
        assertEquals(RunEnd.DONE, optimize())
    }

    @Test fun `a full disk doesn't turn a job off`() = test {
        f.usedBefore()
        val before = f.setup()
        f.onFetch = { if (it == pocketTts) throw ModelSetupException("Not enough space") }
        f.tester.broken = setOf(kokoro)
        assertEquals(RunEnd.FAILED, optimize())
        assertEquals(before, f.setup())
        f.onFetch = {}
        assertEquals(RunEnd.DONE, optimize())
        assertEquals(JobVerdict.WORKS to pocketTts.name, verdicts()[OptimizerJob.READ_ALOUD])
    }

    @Test fun `a test Android didn't start isn't held against the model, and the next run repeats it`() = test {
        val before = f.setup()
        f.tester.failed = ModelTestResult.Failed(ProcessModelTester.START_FAILED)
        assertEquals(RunEnd.FAILED, optimize())
        assertEquals(before, f.setup())
        f.tester.failed = null
        assertEquals(RunEnd.DONE, optimize())
        assertEquals(JobVerdict.WORKS, outcome(OptimizerJob.SPEAK_TO_ASSISTANT).verdict)
    }

    @Test fun `it lets the device cool, and steps aside while the person uses a model`() = test {
        val seen = mutableSetOf<OptimizerPause?>()
        backgroundScope.launch { f.optimizer.state.collect { seen += (it as? OptimizerState.Running)?.pause } }
        var interrupted = false
        f.tester.onTest = {
            if (!interrupted) {
                interrupted = true
                f.tester.cooling.value = true
                kotlinx.coroutines.delay(1_000)
                f.tester.cooling.value = false
                f.busy.value = true
                backgroundScope.launch { kotlinx.coroutines.delay(5_000); f.busy.value = false }
                awaitCancellation()
            }
        }
        assertEquals(RunEnd.DONE, optimize())
        assertTrue("$seen", seen.containsAll(listOf(OptimizerPause.COOLING, OptimizerPause.BUSY)))
        assertEquals(JobVerdict.WORKS, outcome(OptimizerJob.SPEAK_TO_ASSISTANT).verdict)
    }

    @Test fun `progress only goes forward and names the job`() = test {
        val seen = mutableListOf<OptimizerState.Running>()
        val watch = backgroundScope.launch { f.optimizer.state.collect { (it as? OptimizerState.Running)?.let(seen::add) } }
        f.tester.onTest = { testScheduler.runCurrent() }
        optimize()
        watch.cancel()
        assertEquals(seen.map { it.progress }.sorted(), seen.map { it.progress })
        assertTrue(seen.any { it.job == OptimizerJob.CHAT && it.model == 1 && it.models == 2 && it.done.size == 3 && it.remainingMs != null })
    }

    // ---- Turning AI off ----

    @Test fun `turning AI off mid-run stops first, then forgets the run and its downloads`() = test {
        f.usedBefore()
        val before = f.setup()
        val reached = CompletableDeferred<Unit>()
        f.tester.onTest = { if (it.job == OptimizerJob.CHAT) { reached.complete(Unit); awaitCancellation() } }
        f.optimizer.start()
        val job = backgroundScope.async { f.optimizer.run() }
        reached.await()
        assertTrue(f.staged().isNotEmpty())
        f.settings.setEnabled(false)
        assertEquals(RunEnd.STOPPED, job.await())
        testScheduler.runCurrent()
        assertEquals(before, f.setup())
        assertEquals(emptySet<String>(), f.staged())
        assertNull(OptimizerFiles(f.dir).run)
        assertEquals(OptimizerState.Idle(), f.optimizer.state.value)
        f.optimizer.start()
        testScheduler.runCurrent()
        assertEquals("nothing starts while AI is off", OptimizerState.Idle(), f.optimizer.state.value)
    }

    @Test fun `deleting all AI data forgets the finished run too`() = test {
        optimize()
        f.optimizer.deleteAll()
        assertFalse(f.dir.exists())
        assertEquals(OptimizerState.Idle(), f.optimizer.state.value)
        assertEquals(emptyList<ModelSpec>(), f.optimizer.undo())
    }

    // ---- Undo ----

    @Test fun `undo asks before it downloads a removed model again and then restores everything`() = test {
        f.usedBefore()
        f.store.setSelected(UseCase.READ_ALOUD, true)
        val before = f.setup()
        optimize()
        val after = f.setup()
        assertEquals(setOf(kokoro, whisperBase), f.optimizer.undo().toSet())
        assertEquals("asking changed nothing", after, f.setup())
        f.downloaded.clear()
        assertEquals(emptyList<ModelSpec>(), f.optimizer.undo(downloadMissing = true))
        assertEquals(setOf(kokoro.id, whisperBase.id), f.downloaded.toSet())
        assertEquals(before, f.setup())
        assertEquals(OptimizerState.Idle(), f.optimizer.state.value)
        assertEquals("there's one undo", emptyList<ModelSpec>(), f.optimizer.undo(downloadMissing = true))
        assertEquals(before, f.setup())
    }

    @Test fun `undo needs no question when nothing was removed`() = test {
        val before = f.setup()
        optimize()
        assertEquals(emptyList<ModelSpec>(), f.optimizer.undo())
        assertEquals(before, f.setup())
        assertEquals(emptySet<String>(), f.installed())
    }

    @Test fun `undo without a network says what's still missing and leaves the setup`() = test {
        f.usedBefore()
        optimize()
        val after = f.setup()
        f.device.metered = true
        assertEquals(setOf(kokoro, whisperBase), f.optimizer.undo(downloadMissing = true).toSet())
        assertEquals(after, f.setup())
    }

    @Test fun `a second run starts afresh and its undo leads back to the first`() = test {
        f.usedBefore()
        optimize()
        val first = f.setup()
        f.optimizer.dismiss()
        testScheduler.runCurrent()
        f.tester.tested.clear()
        f.tester.slowness = 3.0
        assertEquals(RunEnd.DONE, optimize())
        assertTrue(f.tester.tested.isNotEmpty())
        assertEquals(JobVerdict.WORKS to compactChatModel.name, verdicts()[OptimizerJob.CHAT])
        assertEquals(1, f.dao.connections().count { it.providerType == AiProviderType.ON_DEVICE })
        f.optimizer.undo(downloadMissing = true)
        assertEquals(first, f.setup())
    }

    // ---- The end of the process ----

    @Test fun `ending the process at any step of a run leaves the old setup or the new one, and it carries on`() = test {
        f.usedBefore()
        f.device.threadOptions = listOf(2)
        val before = f.setup()
        optimize()
        val after = f.setup()
        val steps = f.steps
        assertTrue("$steps", steps > 40)
        for (n in 1..steps) {
            f.close()
            f = OptimizerFixture(tmp.newFolder())
            f.device.threadOptions = listOf(2)
            f.launch(this)
            f.usedBefore()
            assertEquals(before, f.setup())
            f.dieAt = n
            f.optimizer.start()
            val died = runCatching { f.optimizer.run() }.exceptionOrNull()
            assertTrue("$n: $died", died is ProcessDeath)

            f.launch(this)
            f.optimizer.recover()
            val recovered = f.setup()
            assertTrue("$n: $recovered", recovered == before || recovered == after)
            assertNull(OptimizerFiles(f.dir).journal)
            if (recovered == before) {
                assertTrue("$n", f.optimizer.state.value is OptimizerState.Running)
                assertEquals("$n", RunEnd.DONE, f.optimizer.run())
            }
            assertEquals("$n", after, f.setup())
            assertTrue("$n", f.optimizer.state.value is OptimizerState.Finished)
            assertEquals("$n", emptySet<String>(), f.staged())
            assertNull(OptimizerFiles(f.dir).run)
            // Only the test the process ended in or right after may run twice.
            val tested = f.tester.tested.map { listOf(it.job, it.spec, it.threads, it.quick) }
            assertTrue("$n", tested.size - tested.distinct().size <= 1)
            assertEquals("$n", f.downloaded.distinct(), f.downloaded)
        }
    }

    @Test fun `ending the process at any step of an undo leaves one setup or the other`() = test {
        f.usedBefore()
        val before = f.setup()
        optimize()
        val after = f.setup()
        f.steps = 0
        f.optimizer.undo(downloadMissing = true)
        val steps = f.steps
        assertTrue("$steps", steps > 10)
        for (n in 1..steps) {
            f.close()
            f = OptimizerFixture(tmp.newFolder())
            f.launch(this)
            f.usedBefore()
            optimize()
            f.steps = 0
            f.dieAt = n
            val died = runCatching { f.optimizer.undo(downloadMissing = true) }.exceptionOrNull()
            assertTrue("$n: $died", died is ProcessDeath)
            f.launch(this)
            f.optimizer.recover()
            val recovered = f.setup()
            assertTrue("$n", recovered == before || recovered == after)
            assertNull(OptimizerFiles(f.dir).journal)
            f.optimizer.undo(downloadMissing = true)
            assertEquals("$n", before, f.setup())
        }
    }

    @Test fun `a switch that can't be completed is taken back`() = test {
        f.usedBefore()
        val before = f.setup()
        // The last model to move into place goes missing.
        f.onStep = { if (it == "journal") java.io.File(f.root, ".candidates/${isolatePart.id}").deleteRecursively() }
        assertEquals(RunEnd.FAILED, optimize())
        assertTrue(f.optimizer.state.value is OptimizerState.Failed)
        assertEquals(before, f.setup())
        assertNull(OptimizerFiles(f.dir).journal)
    }

    @Test fun `a test that takes the app down each time is given up`() = test {
        f.optimizer.start()
        testScheduler.runCurrent()
        f.tester.onTest = { if (it.spec == whisperSmall) throw ProcessDeath() }
        repeat(2) {
            assertTrue(runCatching { f.optimizer.run() }.exceptionOrNull() is ProcessDeath)
            f.launch(this)
        }
        // Whisper small has now failed one job; the other gives it its own two tries.
        repeat(2) {
            assertTrue(runCatching { f.optimizer.run() }.exceptionOrNull() is ProcessDeath)
            f.launch(this)
        }
        assertEquals(RunEnd.DONE, f.optimizer.run())
        assertEquals(JobVerdict.WORKS to whisperBase.name, verdicts()[OptimizerJob.SPEAK_TO_ASSISTANT])
        assertTrue((outcome(OptimizerJob.SPEAK_TO_ASSISTANT).tried.first().result as ModelTestResult.Failed).crashed)
    }

    @Test fun `the result is shown until it's closed, also after a restart, and new models are noticed`() = test {
        optimize()
        f.launch(this).recover()
        assertTrue(f.optimizer.state.value is OptimizerState.Finished)
        f.optimizer.dismiss()
        testScheduler.runCurrent()
        f.launch(this).recover()
        assertFalse((f.optimizer.state.value as OptimizerState.Idle).betterModels)
        val files = OptimizerFiles(f.dir)
        files.last = files.last!!.let { it.copy(known = it.known - chatModel.id) }
        f.launch(this).recover()
        assertTrue((f.optimizer.state.value as OptimizerState.Idle).betterModels)
    }

    @Test fun `a run stopped long ago isn't continued`() = test {
        f.device.metered = true
        optimize()
        f.optimizer.stop()
        testScheduler.runCurrent()
        assertTrue(OptimizerFiles(f.dir).run != null)
        f.clock += 8L * 24 * 60 * 60_000
        f.launch(this).recover()
        assertNull(OptimizerFiles(f.dir).run)
        assertEquals(OptimizerState.Idle(), f.optimizer.state.value)
    }
}
