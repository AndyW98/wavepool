package app.stillwater.data

import app.stillwater.core.model.IngestStatus
import app.stillwater.data.local.FolderFilter
import app.stillwater.ingest.IngestRequest
import app.stillwater.playback.PlaybackKeys
import app.stillwater.playback.PlaybackStore
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryExtrasTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var t: TestLibrary
    private val lib get() = t.library

    @Before fun setUp() { t = TestLibrary(tmp.newFolder("lib"), ByteArray(1000)) }
    @After fun tearDown() = t.close()

    @Test fun `tags - set, add in bulk, filter, rename, delete, cascade`() = runTest {
        val a = t.add(IngestRequest.Link("https://h/a.mp4"))
        val b = t.add(IngestRequest.Link("https://h/b.mp4"))
        lib.setTags(a, listOf("Travel", " travel ", "Family"))
        assertEquals(listOf("Family", "Travel"), lib.tagsFor(a).first())
        lib.addTag(listOf(a, b), "travel")
        val tags = lib.tags().first().associateBy { it.name }
        assertEquals(2, tags.getValue("Travel").videoCount)
        assertEquals(setOf(a, b), lib.videos(FolderFilter.Tagged(tags.getValue("Travel").id)).first().map { it.id }.toSet())

        lib.renameTag(tags.getValue("Family").id, "Kids")
        assertEquals(listOf("Kids", "Travel"), lib.tagsFor(a).first())
        lib.deleteTag(tags.getValue("Travel").id)
        assertEquals(listOf("Kids"), lib.tagsFor(a).first())

        lib.deleteVideo(a) // links go with the video
        assertEquals(0, lib.tags().first().single().videoCount)
    }

    @Test fun `favourites filter`() = runTest {
        val a = t.add(IngestRequest.Link("https://h/a.mp4"))
        t.add(IngestRequest.Link("https://h/b.mp4"))
        lib.setFavorite(a, true)
        assertEquals(listOf(a), lib.videos(FolderFilter.Favorites).first().map { it.id })
    }

    @Test fun `content roles are set, changed and cleared, and start unset`() = runTest {
        val a = t.add(IngestRequest.Link("https://h/a.mp4"))
        val b = t.add(IngestRequest.Link("https://h/b.mp4"))
        assertEquals(null, lib.get(a)!!.role)
        lib.setRole(listOf(a, b), app.stillwater.core.model.ContentRole.SHEET_MUSIC)
        assertEquals(app.stillwater.core.model.ContentRole.SHEET_MUSIC, lib.get(b)!!.role)
        lib.setRole(listOf(a), app.stillwater.core.model.ContentRole.OTHER)
        assertEquals(app.stillwater.core.model.ContentRole.OTHER, lib.get(a)!!.role)
        lib.setRole(listOf(b), null)
        assertEquals(null, lib.get(b)!!.role)
        lib.setRole(emptyList(), app.stillwater.core.model.ContentRole.BOOK) // no-op
    }

    @Test fun `music labels - create once, tag in bulk, rename, hide, delete keeps the scores`() = runTest {
        val a = t.add(IngestRequest.Link("https://h/a.mp4"))
        val b = t.add(IngestRequest.Link("https://h/b.mp4"))
        val kind = app.stillwater.data.db.MusicLabelKind.INSTRUMENT
        val clarinet = lib.createMusicLabel(kind, "  Clarinet ")!!
        assertEquals("same name, any case, is the same label", clarinet, lib.createMusicLabel(kind, "clarinet"))
        assertEquals(null, lib.createMusicLabel(kind, "   "))
        val genre = lib.createMusicLabel(app.stillwater.data.db.MusicLabelKind.GENRE, "Clarinet")!!
        assertTrue("an instrument and a genre may share a name", genre != clarinet)

        lib.setMusicLabel(listOf(a, b), clarinet, true)
        lib.setMusicLabel(listOf(a), genre, true)
        assertEquals(mapOf(a to setOf(clarinet, genre), b to setOf(clarinet)), lib.musicLabelLinks().first())
        assertEquals(2, lib.musicLabels().first().single { it.id == clarinet }.fileCount)
        lib.setMusicLabel(listOf(b), clarinet, false)
        assertEquals(setOf(a), lib.musicLabelLinks().first().keys)

        val flute = lib.createMusicLabel(kind, "Flute")!!
        assertTrue(lib.renameMusicLabel(clarinet, "Bb Clarinet"))
        assertTrue("can't take another label's name", !lib.renameMusicLabel(flute, "bb clarinet"))
        lib.setMusicLabelHidden(flute, true)
        assertTrue(lib.musicLabels().first().single { it.id == flute }.hidden)
        assertEquals("making it again shows it again", flute, lib.createMusicLabel(kind, "Flute"))
        assertTrue(!lib.musicLabels().first().single { it.id == flute }.hidden)

        lib.deleteMusicLabel(clarinet)
        assertNotNull("deleting a label keeps its scores", lib.get(a))
        assertEquals(mapOf(a to setOf(genre)), lib.musicLabelLinks().first())
    }

    @Test fun `duplicates by pasted url, canonical page url, and file name plus size`() = runTest {
        val a = t.add(IngestRequest.Link("https://youtu.be/abc"))
        t.db.localFiles().markReady(a, "Clip", "library/unsorted/$a.mp4", "https://youtu.be/abc", 1000, null, null,
            pageUrl = "https://www.youtube.com/watch?v=abc", kind = app.stillwater.core.model.FileKind.VIDEO)
        assertEquals(a, lib.findByUrl("https://youtu.be/abc")?.id)
        assertEquals(a, lib.findByUrl("https://other/x", "https://www.youtube.com/watch?v=abc")?.id)
        assertNull(lib.findByUrl("https://other/x"))
        assertEquals(setOf("https://www.youtube.com/watch?v=abc"), lib.existingUrls(listOf("https://www.youtube.com/watch?v=abc", "https://n/1")))

        val f = t.add(IngestRequest.File("content://d/1", keepInPlace = false, displayName = "holiday.mp4"))
        assertNotNull(lib.findSimilarFile("holiday", 1000))
        assertNull(lib.findSimilarFile("holiday", 999))
        assertNull(lib.findSimilarFile("holiday", null))
        assertEquals(IngestStatus.READY, lib.get(f)!!.status)
    }

    @Test fun `storage report and deleting watched videos keeps linked files`() = runTest {
        val playback = PlaybackStore(t.db.playback())
        val folder = lib.createFolder("Trips")
        val watched = t.add(IngestRequest.Link("https://h/a.mp4", folderId = folder))
        val unwatched = t.add(IngestRequest.Link("https://h/b.mp4"))
        val linked = t.add(IngestRequest.File("content://d/9", keepInPlace = true))
        playback.setWatched(PlaybackKeys.local(watched), true, 1000)
        playback.setWatched(PlaybackKeys.local(linked), true, 1000)

        val r = lib.storageReport()
        assertEquals(2000L, r.libraryBytes)
        assertEquals(listOf("Trips" to 1000L, "Unsorted" to 1000L), r.byFolder.sortedBy { it.first })
        assertEquals(1, r.watchedCount)
        assertEquals(1000L, r.watchedBytes)
        assertEquals(1, r.linkedCount)

        assertEquals(1, lib.deleteWatched())
        assertNull(lib.get(watched))
        assertNotNull(lib.get(unwatched))
        assertNotNull(lib.get(linked))
        assertTrue(lib.storageReport().watchedCount == 0)
    }
}
