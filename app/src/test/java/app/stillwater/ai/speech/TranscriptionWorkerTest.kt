package app.stillwater.ai.speech

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import app.stillwater.ai.models.JobPriority
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.stillwater.AppContainer
import app.stillwater.StillwaterApp
import app.stillwater.ai.models.UseCase
import app.stillwater.core.model.IngestStatus
import app.stillwater.ingest.IngestRequest
import app.stillwater.audio.AudioCodec
import app.stillwater.audio.Pcm16
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TranscriptionWorkerTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val c: AppContainer get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container
    private val originalCodec by lazy { c.audioCodec }
    private val originalEngines by lazy { c.speechEngines }

    /** 40 s of quiet tone at the requested rate (two chunks). */
    private class FakeCodec : AudioCodec {
        override suspend fun decodeMono(source: String, sampleRate: Int, out: File): Long {
            val n = 40 * sampleRate
            out.writeBytes(Pcm16.encode(FloatArray(n) { 0.1f }))
            return n.toLong()
        }
        override suspend fun encodeAac(pcm: File, sampleRate: Int, out: File) = error("unused")
    }

    /** Says "Hello." at 2 s into each chunk; [onTranscribe] runs first (blocking, on the engine's thread). */
    private open class FakeEngine(val onTranscribe: (FakeEngine) -> Unit = {}) : SpeechToText {
        val cancelled = CountDownLatch(1)
        var closed = 0
        override fun transcribe(pcm16kMono: FloatArray, language: String?, prompt: String?): List<TranscriptSegment> {
            onTranscribe(this)
            if (cancelled.count == 0L) throw TranscriptionCancelledException()
            return listOf(TranscriptSegment(2_000, 3_000, " Hello."))
        }
        override fun cancel() = cancelled.countDown()
        override fun close() { closed++ }
    }

    @Before fun setUp() {
        originalCodec
        originalEngines
        c.audioCodec = FakeCodec()
        c.speechEngines = SpeechEngines { FakeEngine() }
        c.aiSettings.setEnabled(true)
    }

    @After fun tearDown() {
        c.audioCodec = originalCodec
        c.speechEngines = originalEngines
        c.recordingInProgress = { MutableStateFlow(false) }
        c.aiSettings.setEnabled(false)
        TranscriptionWorker.root(context).deleteRecursively()
    }

    private suspend fun recording(title: String = "Lecture"): String {
        val id = c.localLibrary.ingest(IngestRequest.File("content://docs/$title", keepInPlace = true, title = title))
        c.db.localFiles().setStatus(id, IngestStatus.READY, null)
        c.db.localFiles().moveTo(id, null, "content://docs/$title")
        return id
    }

    private fun worker(id: String) = TestListenableWorkerBuilder<TranscriptionWorker>(context)
        .setInputData(workDataOf(TranscriptionWorker.KEY_RECORDING to id)).build()

    private fun workDir(id: String) = File(TranscriptionWorker.root(context), TranscriptionWorker.workFolderName(id, "model"))

    @Test fun `a finished job adds a timed transcript note linked to the recording`() = runBlocking {
        val id = recording()
        val result = withTimeout(20_000) { worker(id).doWork() }
        assertTrue(result is ListenableWorker.Result.Success)
        val notes = c.db.versions().linkedFrom(id, "transcript_of")
        assertEquals(1, notes.size)
        assertFalse(workDir(id).exists())
        withTimeout(20_000) {
            while (c.db.localFiles().get(notes.single())!!.file.status.let { it != IngestStatus.READY && it != IngestStatus.FAILED }) delay(50)
        }
        val row = c.db.localFiles().get(notes.single())!!.file
        assertEquals(row.error, IngestStatus.READY, row.status)
        assertEquals("Lecture — transcript", row.title)
        assertEquals(app.stillwater.core.model.FileKind.MARKDOWN, row.kind)
        assertEquals(
            "# Lecture — transcript\n\n[00:02] Hello.\n\n[00:32] Hello.\n",
            c.storage.resolve(row.location!!).readText(),
        )
    }

    @Test fun `without a set-up model the job fails cleanly and adds nothing`() = runBlocking {
        val id = recording()
        c.speechEngines = originalEngines
        c.modelStore.delete(UseCase.TRANSCRIBE_RECORDINGS)
        val before = c.db.localFiles().allIds().size
        val result = worker(id).doWork()
        assertTrue(result is ListenableWorker.Result.Failure)
        assertEquals(
            "Set up Transcribe recordings in Settings → AI first",
            (result as ListenableWorker.Result.Failure).outputData.getString(TranscriptionWorker.KEY_ERROR),
        )
        assertEquals(before, c.db.localFiles().allIds().size)
    }

    @Test fun `a job that cannot run because AI is off leaves nothing behind`() = runBlocking {
        val id = recording()
        workDir(id).apply { mkdirs(); File(this, "input.pcm").writeText("stale") }
        c.aiSettings.setEnabled(false)
        assertTrue(worker(id).doWork() is ListenableWorker.Result.Failure)
        assertFalse(workDir(id).exists())
        assertTrue(c.db.versions().linkedFrom(id, "transcript_of").isEmpty())
    }

    @Test fun `a recording in progress makes the job wait and resume afterwards`() = runBlocking {
        val id = recording()
        val recordingNow = MutableStateFlow(true)
        c.recordingInProgress = { recordingNow }
        assertTrue(worker(id).doWork() is ListenableWorker.Result.Retry)
        recordingNow.value = false
        var calls = 0
        c.speechEngines = SpeechEngines {
            FakeEngine {
                calls++
                if (calls == 1) {
                    recordingNow.value = true // the owner starts recording during the first chunk
                    Thread.sleep(200)
                }
            }
        }
        assertTrue(withTimeout(20_000) { worker(id).doWork() } is ListenableWorker.Result.Retry)
        assertTrue(File(workDir(id), "input.done").exists())
        recordingNow.value = false
        assertTrue(withTimeout(20_000) { worker(id).doWork() } is ListenableWorker.Result.Success)
        assertEquals(1, c.db.versions().linkedFrom(id, "transcript_of").size)
    }

    @Test fun `voice in use makes the job wait and a voice session stops a running job`() = runBlocking {
        val id = recording()
        val voiceOn = CompletableDeferred<Unit>()
        val voiceOff = CompletableDeferred<Unit>()
        val voice = launch(Dispatchers.Default) {
            c.onDeviceScheduler.hold(JobPriority.VOICE) { voiceOn.complete(Unit); voiceOff.await() }
        }
        voiceOn.await()
        assertTrue(worker(id).doWork() is ListenableWorker.Result.Retry)
        voiceOff.complete(Unit)
        voice.join()

        val talking = CompletableDeferred<Unit>()
        var calls = 0
        c.speechEngines = SpeechEngines {
            FakeEngine {
                calls++
                if (calls == 1) {
                    // The owner starts talking to the assistant during the first chunk.
                    CoroutineScope(Dispatchers.Default).launch { c.onDeviceScheduler.hold(JobPriority.VOICE) { talking.await() } }
                    Thread.sleep(200)
                }
            }
        }
        assertTrue(withTimeout(20_000) { worker(id).doWork() } is ListenableWorker.Result.Retry)
        assertTrue(File(workDir(id), "input.done").exists())
        talking.complete(Unit)
        withTimeout(5_000) { c.onDeviceScheduler.mustYield(JobPriority.BACKGROUND).first { !it } }
        assertTrue(withTimeout(20_000) { worker(id).doWork() } is ListenableWorker.Result.Success)
        assertEquals(1, c.db.versions().linkedFrom(id, "transcript_of").size)
    }

    @Test fun `two jobs never run a model at the same time`() = runBlocking {
        val first = recording("One")
        val second = recording("Two")
        val active = AtomicInteger()
        val most = AtomicInteger()
        c.speechEngines = SpeechEngines {
            most.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            object : FakeEngine({ Thread.sleep(20) }) {
                override fun close() { active.decrementAndGet() }
            }
        }
        val results = withTimeout(30_000) {
            listOf(first, second).map { id -> async(Dispatchers.Default) { worker(id).doWork() } }.awaitAll()
        }
        assertTrue(results.all { it is ListenableWorker.Result.Success })
        assertEquals(1, most.get())
    }

    @Test fun `cancelling a running job stops the engine, deletes its folder and adds nothing`() = runBlocking {
        val id = recording()
        val before = c.db.localFiles().allIds().size
        val entered = CompletableDeferred<Unit>()
        lateinit var engine: FakeEngine
        c.speechEngines = SpeechEngines {
            FakeEngine { e ->
                entered.complete(Unit)
                e.cancelled.await(10, TimeUnit.SECONDS)
            }.also { engine = it }
        }
        val w = worker(id)
        val job = launch(Dispatchers.Default) { w.doWork() }
        withTimeout(20_000) { entered.await() }
        w.stop(WorkInfo.STOP_REASON_CANCELLED_BY_APP)
        job.cancel()
        withTimeout(20_000) { job.join() }
        assertEquals(0L, engine.cancelled.count)
        assertEquals(1, engine.closed)
        assertFalse(workDir(id).exists())
        assertTrue(c.db.versions().linkedFrom(id, "transcript_of").isEmpty())
        assertEquals(before, c.db.localFiles().allIds().size)
    }

    @Test fun `a rerun after the note was added only cleans up`() = runBlocking {
        val id = recording()
        workDir(id).apply { mkdirs(); File(this, TranscriptionWorker.ADDED_MARKER).writeText("earlier") }
        assertTrue(withTimeout(20_000) { worker(id).doWork() } is ListenableWorker.Result.Success)
        assertTrue(c.db.versions().linkedFrom(id, "transcript_of").isEmpty())
        assertFalse(workDir(id).exists())
    }

    @Test fun `turning AI off cancels queued jobs and clears work folders`() {
        val req = androidx.work.OneTimeWorkRequestBuilder<TranscriptionWorker>()
            .setInputData(workDataOf(TranscriptionWorker.KEY_RECORDING to "rec9"))
            .setInitialDelay(1, TimeUnit.DAYS)
            .addTag(TranscriptionScheduler.TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("transcript-rec9", androidx.work.ExistingWorkPolicy.KEEP, req)
        File(TranscriptionWorker.root(context), "leftover").mkdirs()
        c.aiSettings.setEnabled(false)
        val after = WorkManager.getInstance(context).getWorkInfosByTag(TranscriptionScheduler.TAG).get()
        assertTrue(after.isNotEmpty())
        assertTrue(after.all { it.state == WorkInfo.State.CANCELLED })
        assertFalse(TranscriptionWorker.root(context).exists())
    }

    @Test fun `enqueuing the same recording twice keeps one job`() {
        val scheduler = TranscriptionScheduler(context)
        scheduler.enqueue("rec1")
        scheduler.enqueue("rec1")
        assertEquals(1, WorkManager.getInstance(context).getWorkInfosForUniqueWork("transcript-rec1").get().size)
        scheduler.cancel("rec1")
    }

    @Test fun `the progress line shows running, waiting and the latest failure`() {
        fun info(state: WorkInfo.State, out: androidx.work.Data = androidx.work.Data.EMPTY, progress: androidx.work.Data = androidx.work.Data.EMPTY) =
            WorkInfo(java.util.UUID.randomUUID(), state, emptySet(), out, progress)
        fun failed(message: String, at: Long) =
            info(WorkInfo.State.FAILED, workDataOf(TranscriptionWorker.KEY_ERROR to message, TranscriptionWorker.KEY_FAILED_AT to at))
        val running = info(WorkInfo.State.RUNNING, progress = workDataOf(TranscriptionWorker.KEY_PROGRESS to 0.35f))
        assertEquals("Transcribing… 35%", transcriptionLabel(TranscriptionScheduler.statusOf(listOf(failed("x", 1), running))!!))
        val waiting = info(WorkInfo.State.RUNNING, progress = workDataOf(TranscriptionWorker.KEY_WAITING to true))
        assertEquals(TranscriptionStatus.Waiting, TranscriptionScheduler.statusOf(listOf(waiting)))
        assertEquals("Waiting to transcribe…", transcriptionLabel(TranscriptionScheduler.statusOf(listOf(info(WorkInfo.State.ENQUEUED)))!!))
        val latest = TranscriptionScheduler.statusOf(listOf(failed("old", 1), failed("new", 2)))
        assertEquals("Couldn't transcribe: new", transcriptionLabel(latest!!))
        assertEquals(null, TranscriptionScheduler.statusOf(listOf(info(WorkInfo.State.SUCCEEDED))))
    }
}
