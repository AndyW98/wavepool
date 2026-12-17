package app.stillwater.recording

import app.stillwater.core.model.IngestStatus
import app.stillwater.data.local.IngestScheduler
import app.stillwater.data.local.LocalFile
import app.stillwater.data.local.LocalLibrary
import app.stillwater.ingest.IngestRequest
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.net.URI
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class RecordingRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var lib: TestLibrary
    private lateinit var score: LocalFile
    private lateinit var store: TakeStore
    private var finalizerWorks = true
    private val finalizer = AudioFinalizer { adts, out ->
        if (!finalizerWorks) false else { out.writeBytes(adts.readBytes()); true }
    }

    private fun recovery(): RecordingRecovery =
        RecordingRecovery(store, TakeIngest(lib.library, lib.storage, finalizer, store, ZoneOffset.UTC))

    @Before fun setup() = runBlocking {
        lib = TestLibrary(tmp.newFolder("library"))
        store = TakeStore(tmp.newFolder("in-progress"))
        val folder = lib.library.createFolder("Scores")
        val id = lib.add(IngestRequest.File("file:///Etude.pdf", keepInPlace = false, folderId = folder))
        score = checkNotNull(lib.library.get(id))
    }

    @After fun tearDown() = lib.close()

    private fun stage(frames: Int, torn: Int = 0): PendingTake {
        val take = store.begin(score.id, score.title, score.folderId, 0L)
        val bytes = (1..frames).fold(ByteArray(0)) { acc, _ -> acc + Adts.frame(200) }
        take.audio.writeBytes(bytes + Adts.frame(200).copyOf(torn))
        return take
    }

    @Test fun `a staged partial take with a torn last frame is recovered, linked and the player is told`() = runBlocking {
        val take = stage(frames = 50, torn = 90)
        val notices = recovery().recover()
        assertEquals(1, notices.size)
        assertTrue(notices.single().contains("Recovered"))
        val linked = lib.db.versions().linkedFrom(score.id, "recording_of")
        val recording = checkNotNull(lib.library.get(linked.single()))
        assertEquals("${score.title} — recording 1970-01-01 00:00 (recovered)", recording.title)
        assertEquals(score.folderId, recording.folderId)
        lib.pipeline.process(recording.id)
        assertEquals(IngestStatus.READY, lib.library.get(recording.id)?.status)
        assertFalse(take.audio.exists())
        assertFalse(take.marker.exists())
    }

    @Test fun `a take with no audio at all is cleaned up and reported`() = runBlocking {
        val take = store.begin(score.id, score.title, score.folderId, 0L)
        take.audio.writeBytes(ByteArray(0))
        val notices = recovery().recover()
        assertTrue(notices.single().contains("nothing to recover"))
        assertTrue(lib.db.versions().linkedFrom(score.id, "recording_of").isEmpty())
        assertFalse(take.audio.exists())
        assertFalse(take.marker.exists())
    }

    @Test fun `a take whose audio is garbage is cleaned up and reported`() = runBlocking {
        val take = store.begin(score.id, score.title, score.folderId, 0L)
        take.audio.writeBytes(ByteArray(5000) { 7 })
        val notices = recovery().recover()
        assertTrue(notices.single().contains("nothing to recover"))
        assertFalse(take.audio.exists())
    }

    @Test fun `a marker whose audio file is gone is removed`() = runBlocking {
        val take = store.begin(score.id, score.title, score.folderId, 0L)
        val notices = recovery().recover()
        assertEquals(1, notices.size)
        assertFalse(take.marker.exists())
    }

    @Test fun `when the finishing step fails the audio is kept and tried again next time`() = runBlocking {
        val take = stage(frames = 10)
        finalizerWorks = false
        val notices = recovery().recover()
        assertTrue(notices.single().contains("try again"))
        assertTrue(take.audio.exists())
        assertTrue(take.marker.exists())
        assertTrue(lib.db.versions().linkedFrom(score.id, "recording_of").isEmpty())
        finalizerWorks = true
        assertTrue(recovery().recover().single().contains("Recovered"))
        assertEquals(1, lib.db.versions().linkedFrom(score.id, "recording_of").size)
    }

    @Test fun `audio left without its marker is kept and added unlinked`() = runBlocking {
        val orphan = File(tmp.root, "in-progress/lost.aac")
        orphan.writeBytes(Adts.frame(100) + Adts.frame(100))
        val notices = recovery().recover()
        assertTrue(notices.single().contains("Recovered an unfinished recording"))
        assertFalse(orphan.exists())
        assertEquals(2, lib.db.localFiles().allIds().size)
    }

    @Test fun `a take whose marker uses the old score keys is still recovered and linked`() = runBlocking {
        val take = stage(frames = 10)
        take.marker.writeText("scoreId=${score.id}\nscoreTitle=${score.title}\nstartedAt=0\n")

        assertTrue(recovery().recover().single().contains("Recovered"))

        assertEquals(1, lib.db.versions().linkedFrom(score.id, "recording_of").size)
    }

    @Test fun `playable audio with a corrupted marker is still recovered`() = runBlocking {
        val take = stage(frames = 10)
        take.marker.writeText("startedAt=0")

        val recovered = recovery().recover().single()

        assertTrue(recovered.contains("Recovered an unfinished recording"))
        assertFalse(take.audio.exists())
        assertFalse(take.marker.exists())
        assertEquals(2, lib.db.localFiles().allIds().size)
        assertTrue(lib.db.versions().linkedFrom(score.id, "recording_of").isEmpty())
    }

    @Test fun `an audio read failure preserves the take for another launch`() = runBlocking {
        val take = stage(frames = 10)
        val failing = TakeIngest(lib.library, lib.storage, finalizer, store, ZoneOffset.UTC) {
            throw IOException("Read interrupted")
        }

        val notices = RecordingRecovery(store, failing).recover()

        assertTrue(notices.single().contains("try again"))
        assertTrue(take.audio.exists())
        assertTrue(take.marker.exists())
        assertEquals(1, lib.db.localFiles().allIds().size)
        assertTrue(recovery().recover().single().contains("Recovered"))
    }

    @Test fun `restart after library admission does not add a second recording`() = runBlocking {
        val take = stage(frames = 10)
        val audio = take.audio.readBytes()
        val marker = take.marker.readBytes()
        assertTrue(recovery().recover().single().contains("Recovered"))
        val id = lib.db.versions().linkedFrom(score.id, "recording_of").single()

        // Restore the files a process could leave behind after submitting the library row.
        take.audio.writeBytes(audio)
        take.marker.writeBytes(marker)
        recovery().recover()

        assertEquals(listOf(id), lib.db.versions().linkedFrom(score.id, "recording_of"))
        assertEquals(2, lib.db.localFiles().allIds().size)
        assertFalse(take.audio.exists())
        assertFalse(take.marker.exists())
        lib.pipeline.process(id)
        assertEquals(IngestStatus.READY, lib.library.get(id)?.status)
    }

    @Test fun `a scheduling failure after admission preserves the staged audio and the score link`() = runBlocking {
        val take = stage(frames = 10)
        val interruptedLibrary = LocalLibrary(lib.db, lib.storage, lib.pipeline, object : IngestScheduler {
            override fun enqueue(videoId: String, needsNetwork: Boolean) { throw IllegalStateException("Scheduler unavailable") }
            override fun cancel(videoId: String) = Unit
        }, lib.probers)
        val interrupted = RecordingRecovery(store, TakeIngest(interruptedLibrary, lib.storage, finalizer, store, ZoneOffset.UTC))

        assertTrue(interrupted.recover().single().contains("try again"))
        assertTrue(take.audio.exists())
        val id = lib.db.versions().linkedFrom(score.id, "recording_of").single()
        val input = checkNotNull(lib.db.localFiles().get(id)).file.input
        assertTrue(File(URI(input)).isFile)

        recovery().recover()
        assertEquals(listOf(id), lib.db.versions().linkedFrom(score.id, "recording_of"))
        assertEquals(2, lib.db.localFiles().allIds().size)
        lib.pipeline.process(id)
        assertEquals(IngestStatus.READY, lib.library.get(id)?.status)
    }

    @Test fun `the take in progress now is left alone`() = runBlocking {
        val live = stage(frames = 5)
        val old = stage(frames = 5)
        val notices = recovery().recover(active = live)
        assertEquals(1, notices.size)
        assertTrue(live.audio.exists())
        assertFalse(old.audio.exists())
    }

    @Test fun `a recovered take for a deleted score is still added`() = runBlocking {
        val take = store.begin("gone", "Old score", 99L, 0L)
        take.audio.writeBytes(Adts.frame(100))
        val notices = recovery().recover()
        assertTrue(notices.single().contains("Old score"))
        assertEquals(2, lib.db.localFiles().allIds().size)
    }

    @Test fun `nothing to recover means no message`() = runBlocking {
        assertTrue(recovery().recover().isEmpty())
    }
}
