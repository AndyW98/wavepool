package app.stillwater.recording

import app.stillwater.data.local.LocalFile
import app.stillwater.ingest.IngestRequest
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
class BackgroundRecordingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var lib: TestLibrary
    private lateinit var score: LocalFile
    private lateinit var recorder: TakeRecorder
    private lateinit var store: TakeStore
    private val mic = FakeMic()
    private val finalizer = AudioFinalizer { adts, out -> out.writeBytes(adts.readBytes()); true }

    @Before fun setup() = runBlocking {
        lib = TestLibrary(tmp.newFolder("library"))
        store = TakeStore(tmp.newFolder("in-progress"))
        val id = lib.add(IngestRequest.File("file:///Etude.pdf", keepInPlace = false, folderId = lib.library.createFolder("Scores")))
        score = checkNotNull(lib.library.get(id))
        recorder = TakeRecorder(mic, lib.library, lib.storage, scope, store, finalizer, clock = { 0L }, zone = ZoneOffset.UTC)
    }

    @After fun tearDown() { scope.cancel(); lib.close() }

    @Test fun `notification shows the score and elapsed time`() {
        assertEquals("0:05", RecordingNotification.elapsed(5_400))
        assertEquals("12:09", RecordingNotification.elapsed(729_000))
        assertEquals("1:02:03", RecordingNotification.elapsed(3_723_000))
        val c = RecordingNotification.content(Recording("a", 61_000, title = "Sonata"), interrupted = false)
        assertEquals("Sonata", c.title)
        assertEquals("Recording 1:01", c.text)
        assertTrue(RecordingNotification.content(Recording("a", 0, "Sonata"), interrupted = true).text.contains("may be silent"))
        assertEquals("Saving the recording…", RecordingNotification.content(null, false, "Sonata").text)
        assertEquals("Recording", RecordingNotification.content(Recording("a"), false).title)
    }

    @Test fun `a background take is flagged and the session stops from the notification then reports done`() = runBlocking {
        val contents = CopyOnWriteArrayList<NotificationContent>()
        var done = 0
        recorder.start(score, microphoneAllowed = true, background = true)
        assertTrue(recorder.state.value!!.background)
        val session = BackgroundRecordingSession(recorder, scope, score.title, { contents += it }, { done++ })
        session.begin()
        withTimeout(5_000) { while (contents.isEmpty()) delay(10) }
        assertEquals(score.title, contents.first().title)
        assertEquals(0, done)

        session.stop() // the notification's Stop action
        withTimeout(10_000) { while (done == 0) delay(10) }
        assertNull(recorder.state.value)
        assertEquals(1, mic.stops)
        assertEquals(1, lib.db.versions().linkedFrom(score.id, "recording_of").size) // finished exactly as the in-app Stop
        assertTrue(store.list().isEmpty()) // recovery markers go only after admission
        assertFalse(recorder.busy.first())
    }

    @Test fun `busy stays true from the end of the take until it is saved, whatever order its collectors run in`() = runBlocking {
        val saving = CompletableDeferred<Unit>()
        val slow = AudioFinalizer { adts, out -> saving.await(); out.writeBytes(adts.readBytes()); true }
        val slowRecorder = TakeRecorder(mic, lib.library, lib.storage, scope, store, slow, clock = { 0L }, zone = ZoneOffset.UTC)
        val newestFirst = NewestFirstDispatcher()
        val seen = CopyOnWriteArrayList<Boolean>()
        slowRecorder.start(score, microphoneAllowed = true, background = true)
        CoroutineScope(newestFirst + scope.coroutineContext[Job]!!).launch { slowRecorder.busy.collect { seen += it } }
        newestFirst.runAll()
        assertEquals(listOf(true), seen)

        val saved = slowRecorder.stop(score.id)
        newestFirst.runAll()
        assertEquals("still saving", listOf(true), seen)

        saving.complete(Unit)
        saved!!.join()
        newestFirst.runAll()
        assertEquals(listOf(true, false), seen)
    }

    /** Runs the task queued last first: the least helpful order several threads could produce. */
    private class NewestFirstDispatcher : CoroutineDispatcher() {
        private val tasks = ConcurrentLinkedDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) = tasks.addLast(block)
        fun runAll() { while (true) (tasks.pollLast() ?: return).run() }
    }

    @Test fun `stopping in the app also ends the session once the take is saved`() = runBlocking {
        var done = 0
        recorder.start(score, microphoneAllowed = true, background = true)
        BackgroundRecordingSession(recorder, scope, "", { }, { done++ }).begin()
        recorder.stop(score.id)
        withTimeout(10_000) { while (done == 0) delay(10) }
        assertEquals(1, lib.db.versions().linkedFrom(score.id, "recording_of").size)
    }

    @Test fun `a take that never started ends the session at once`() = runBlocking {
        mic.fail = true
        var done = 0
        recorder.start(score, microphoneAllowed = true, background = true)
        assertNull(recorder.state.value)
        BackgroundRecordingSession(recorder, scope, "", { }, { done++ }).begin()
        withTimeout(5_000) { while (done == 0) delay(10) }
        assertTrue(store.list().isEmpty())
    }

    @Test fun `an interruption is shown without ending the take`() = runBlocking {
        val contents = CopyOnWriteArrayList<NotificationContent>()
        recorder.start(score, microphoneAllowed = true, background = true)
        val session = BackgroundRecordingSession(recorder, scope, "", { contents += it }, { })
        session.begin()
        session.setInterrupted(true)
        withTimeout(5_000) { while (contents.none { it.text.contains("may be silent") }) delay(10) }
        assertEquals(score.id, recorder.state.value?.fileId)
        recorder.stop(score.id)?.join()
        Unit
    }

    @Test fun `a foreground only take is not flagged and a killed process leaves the take for recovery`() = runBlocking {
        recorder.start(score, microphoneAllowed = true)
        assertFalse(recorder.state.value!!.background)
        assertEquals(1, store.list().size) // the marker stays until admission, so the next launch recovers it (#30)
        mic.output!!.writeBytes(Adts.frame(100) + Adts.frame(100))
        val fresh = TakeRecorder(FakeMic(), lib.library, lib.storage, scope, store, finalizer, clock = { 0L }, zone = ZoneOffset.UTC)
        assertEquals(1, fresh.recoverUnfinished().size)
    }

    @Test fun `keep recording with the screen off is off by default and remembered`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = RecordingPrefs(context)
        assertFalse(prefs.keepRunning.value)
        prefs.setKeepRunning(true)
        assertTrue(RecordingPrefs(context).keepRunning.value)
    }

    private class FakeMic : Recorder {
        var output: File? = null
        var stops = 0
        var fail = false
        override fun start(out: File, config: RecordingConfig) {
            if (fail) throw IllegalStateException("no microphone")
            output = out
        }
        override fun peak(): LevelReading? = LevelReading(0f)
        override fun stop() { stops++; checkNotNull(output).writeBytes(Adts.frame(100) + Adts.frame(100)) }
    }
}
