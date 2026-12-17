package app.stillwater.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.data.local.FolderFilter
import app.stillwater.ingest.IngestRequest
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppViewModelTest {
    private val c get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container
    private lateinit var vm: AppViewModel
    private val viewModels = ViewModelStore()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // FileProvider caches its roots statically, per authority; each Robolectric test has a new files dir.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        vm = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AppViewModel(c) } })[AppViewModel::class]
    }

    // Clear the view model first: its Eagerly-started flows otherwise keep collecting after the test, and when
    // Room's executor threads resume them on Dispatchers.Main while a later test calls setMain, setMain fails
    // with "Dispatchers.Main is used concurrently with setting it".
    @After fun tearDown() {
        viewModels.clear()
        Dispatchers.resetMain()
    }

    private fun <T> await(block: suspend () -> T) = runBlocking { withTimeout(5_000) { block() } }

    @Test fun `AI chat action follows the master switch and defaults off`() {
        assertFalse(vm.aiEnabled.value)
        c.aiSettings.setEnabled(true)
        assertTrue(vm.aiEnabled.value)
        c.aiSettings.setEnabled(false)
        assertFalse(vm.aiEnabled.value)
    }

    @Test fun `approved assistant file open uses player navigation`() {
        val id = await {
            val fileId = c.localLibrary.ingest(IngestRequest.Link("https://example.com/lesson.mp4", title = "Lesson"))
            c.db.localFiles().setStatus(fileId, app.stillwater.core.model.IngestStatus.READY, null)
            fileId
        }
        c.aiSettings.setEnabled(true)
        try {
            assertEquals("Opening Lesson.", await { c.aiOpenFiles.run("""{"title":"Lesson"}""") })
            assertEquals(Screen.Player(SourceId.ThisDevice, id), await { vm.screen.first { it is Screen.Player } })
        } finally {
            c.aiSettings.setEnabled(false)
        }
    }

    @Test fun `navigation is a stack and the root cannot be popped`() {
        assertEquals(Screen.Library, vm.screen.value)
        vm.open(Screen.Settings())
        vm.open(Screen.Player(SourceId.ThisDevice, "v"))
        assertTrue(vm.back())
        assertEquals(Screen.Settings(), vm.screen.value)
        assertTrue(vm.back())
        assertFalse(vm.back())
        assertEquals(Screen.Library, vm.screen.value)
    }

    @Test fun `selecting a source resets folder and search and returns to the library`() {
        val local = c.sources.source(SourceId.ThisDevice)!!
        c.sources.setRemote(listOf(SourceEntry(SourceId.Peer("p"), "Tablet", true) to local))
        vm.selectFolder(FolderFilter.Unsorted)
        vm.setQuery("beach")
        vm.open(Screen.Settings())

        vm.selectSource(SourceId.Peer("p"))
        await { vm.selected.first { it == SourceId.Peer("p") } }
        assertEquals(FolderFilter.All, vm.filter.value)
        assertEquals("", vm.query.value)
        assertEquals(Screen.Library, vm.screen.value)
    }

    @Test fun `selection falls back to this device when the peer is removed from the allowlist`() {
        val local = c.sources.source(SourceId.ThisDevice)!!
        c.sources.setRemote(listOf(SourceEntry(SourceId.Peer("p"), "Tablet", true) to local))
        vm.selectSource(SourceId.Peer("p"))
        await { vm.selected.first { it == SourceId.Peer("p") } }
        c.sources.setRemote(emptyList())
        await { vm.selected.first { it == SourceId.ThisDevice } }
    }

    @Test fun `invalid links surface a message instead of crashing`() {
        vm.addLink("ftp://nope", null)
        assertEquals("Only http(s) links can be added.", await { vm.messages.first() })
    }

    @Test fun `a playlist becomes one queued item per entry, with titles and quality`() {
        val playlist = app.stillwater.extract.LinkInfo.Playlist(
            "Ocean basics", "https://site/list", null,
            listOf(
                app.stillwater.extract.LinkInfo.Entry("https://site/a", "Waves", 61.0),
                app.stillwater.extract.LinkInfo.Entry("https://site/b", "Currents", null),
            ),
        )
        vm.addPlaylist(playlist, null, app.stillwater.extract.Quality.P720)
        assertEquals("Adding 2 videos…", await { vm.messages.first() })
        val rows = await { c.localLibrary.videos(FolderFilter.All).first { it.size == 2 } }
        assertEquals(setOf("Waves", "Currents"), rows.map { it.title }.toSet())
        assertEquals(setOf("P720"), runBlocking { rows.map { c.db.localFiles().get(it.id)!!.file.downloadQuality } }.toSet())
    }

    @Test fun `shared text opens this device's library with the link`() {
        val local = c.sources.source(SourceId.ThisDevice)!!
        c.sources.setRemote(listOf(SourceEntry(SourceId.Peer("p"), "Tablet", true) to local))
        vm.selectSource(SourceId.Peer("p"))
        vm.open(Screen.Settings())
        vm.handleSharedText("Great video https://youtu.be/abc")
        assertEquals("https://youtu.be/abc", vm.sharedLink.value)
        assertEquals(Screen.Library, vm.screen.value)
        await { vm.selected.first { it == SourceId.ThisDevice } }
        vm.consumeSharedLink()
        assertEquals(null, vm.sharedLink.value)

        vm.handleSharedText("no link here")
        assertEquals("No link found in what you shared", await { vm.messages.first() })
    }

    @Test fun `bulk actions on a selection`() {
        val ids = runBlocking {
            listOf("one", "two", "three").map { c.localLibrary.ingest(IngestRequest.Link("https://h/$it.mp4")) }
        }
        val folder = runBlocking { c.localLibrary.createFolder("Box") }
        await { vm.videos.first { it?.size == 3 } }
        vm.toggleSelect(ids[0]); vm.toggleSelect(ids[1]); vm.toggleSelect(ids[1]); vm.toggleSelect(ids[2])
        assertEquals(setOf(ids[0], ids[2]), vm.selection.value)

        vm.moveSelected(folder)
        assertEquals("Moved 2", await { vm.messages.first() })
        assertTrue(vm.selection.value.isEmpty())
        runBlocking { assertEquals(listOf(folder, null, folder), ids.map { c.localLibrary.get(it)!!.folderId }) }

        vm.selectAll(); vm.setSelectedFavorite(true)
        assertEquals("Added 3 to favourites", await { vm.messages.first() })
        runBlocking { assertTrue(ids.all { c.localLibrary.get(it)!!.favorite }) }

        vm.toggleSelect(ids[1]); vm.markSelectedWatched(true)
        await { vm.messages.first() }
        runBlocking { assertTrue(c.playback.get(app.stillwater.playback.PlaybackKeys.local(ids[1]))!!.watched) }

        vm.toggleSelect(ids[0]); vm.deleteSelected()
        assertEquals("Deleted 1 file", await { vm.messages.first() })
        runBlocking { assertEquals(null, c.localLibrary.get(ids[0])) }

        vm.toggleSelect(ids[2]); vm.selectFolder(FolderFilter.Unsorted)
        assertTrue(vm.selection.value.isEmpty()) // changing folder clears the selection
    }

    @Test fun `adding PDFs asks what they are, and Skip leaves them unclassified`() {
        vm.addFiles(listOf(PickedFile("file:///x/Etudes.pdf", "Etudes.pdf"), PickedFile("file:///x/clip.mp4", "clip.mp4")), false, null)
        await { vm.messages.first() }
        val asked = await { vm.rolePrompt.first { it != null } }!!
        assertEquals(1, asked.size)
        runBlocking { assertEquals("Etudes", c.localLibrary.get(asked.single())!!.title) }
        vm.answerRolePrompt(app.stillwater.core.model.ContentRole.SHEET_MUSIC)
        assertEquals(null, vm.rolePrompt.value)
        await { while (c.localLibrary.get(asked.single())!!.role == null) kotlinx.coroutines.delay(10) }

        vm.addFiles(listOf(PickedFile("file:///x/Novel.pdf", "Novel.pdf")), false, null)
        await { vm.messages.first() }
        val second = await { vm.rolePrompt.first { it != null } }!!
        vm.answerRolePrompt(null)
        runBlocking { assertEquals(null, c.localLibrary.get(second.single())!!.role) }

        vm.addFiles(listOf(PickedFile("file:///x/song.mp4", "song.mp4")), false, null)
        await { vm.messages.first() }
        assertEquals("no prompt without a PDF", null, vm.rolePrompt.value)
    }

    @Test fun `marking a selection's file type, and clearing it`() {
        val ids = runBlocking { listOf("a", "b").map { c.localLibrary.ingest(IngestRequest.Link("https://h/$it.mp4")) } }
        await { vm.videos.first { it?.size == 2 } }
        vm.toggleSelect(ids[0]); vm.toggleSelect(ids[1])
        vm.setSelectedRole(app.stillwater.core.model.ContentRole.CONCERT_PROGRAM)
        assertEquals("Marked 2 files as concert programme", await { vm.messages.first() })
        runBlocking { assertTrue(ids.all { c.localLibrary.get(it)!!.role == app.stillwater.core.model.ContentRole.CONCERT_PROGRAM }) }
        vm.toggleSelect(ids[0]); vm.setSelectedRole(null)
        assertEquals("File type cleared", await { vm.messages.first() })
        runBlocking { assertEquals(null, c.localLibrary.get(ids[0])!!.role) }
    }

    @Test fun `music details tag the selected scores, and new labels join them straight away`() {
        val ids = runBlocking { listOf("a", "b").map { c.localLibrary.ingest(IngestRequest.Link("https://h/$it.mp4")) } }
        await { vm.videos.first { it?.size == 2 } }
        vm.toggleSelect(ids[0]); vm.toggleSelect(ids[1])
        vm.openMusicDetails()
        assertEquals(ids.toSet(), vm.musicDetails.value!!.toSet())
        assertTrue("the selection is cleared", vm.selection.value.isEmpty())
        vm.createMusicLabel(app.stillwater.data.db.MusicLabelKind.INSTRUMENT, "Clarinet")
        val links = await { vm.musicLabelLinks.first { it.size == 2 } }
        val clarinet = links.getValue(ids[0]).single()
        vm.setMusicLabelOnDetails(clarinet, false)
        await { vm.musicLabelLinks.first { it.isEmpty() } }
        vm.closeMusicDetails()
        assertEquals(null, vm.musicDetails.value)

        vm.updateListOptions { it.copy(music = app.stillwater.ui.library.MusicFilter(instruments = setOf(clarinet))) }
        await { vm.musicLabels.first { l -> l.any { it.id == clarinet } } }
        vm.deleteMusicLabel(clarinet)
        await { vm.musicLabels.first { l -> l.none { it.id == clarinet } } }
        assertEquals("a deleted label leaves the filter", app.stillwater.ui.library.MusicFilter(), vm.listOptions.value.music)
    }

    @Test fun `deleting selected items says files and pluralises`() {
        val ids = runBlocking { listOf("a", "b", "c").map { c.localLibrary.ingest(IngestRequest.Link("https://h/$it.mp4")) } }
        await { vm.videos.first { it?.size == 3 } }
        vm.toggleSelect(ids[0]); vm.toggleSelect(ids[1]); vm.deleteSelected()
        assertEquals("Deleted 2 files", await { vm.messages.first() })
        vm.toggleSelect(ids[2]); vm.deleteSelected()
        assertEquals("Deleted 1 file", await { vm.messages.first() })
    }

    @Test fun `marking watched ignores selected items that are not videos`() {
        val videoId = runBlocking { c.localLibrary.ingest(IngestRequest.Link("https://h/v.mp4")) }
        runBlocking {
            c.db.localFiles().insert(
                app.stillwater.data.db.LocalFileEntity(
                    id = "doc1", title = "notes", titleIsExplicit = false,
                    origin = app.stillwater.core.model.Origin.LOCAL_FILE,
                    storageMode = app.stillwater.core.model.StorageMode.MANAGED,
                    input = "content://x/1", sourceUrl = null, location = null, folderId = null,
                    sizeBytes = 5, mimeType = "text/plain", thumbnailPath = null, addedAt = 1,
                    status = app.stillwater.core.model.IngestStatus.READY, progress = null, error = null,
                    kind = app.stillwater.core.model.FileKind.OTHER,
                ),
            )
        }
        await { vm.videos.first { it?.size == 2 } }
        vm.toggleSelect(videoId); vm.toggleSelect("doc1")
        vm.markSelectedWatched(true)
        assertEquals("Marked 1 watched", await { vm.messages.first() })
        runBlocking {
            assertTrue(c.playback.get(app.stillwater.playback.PlaybackKeys.local(videoId))!!.watched)
            assertEquals(null, c.playback.get(app.stillwater.playback.PlaybackKeys.local("doc1")))
        }
    }

    @Test fun `playlist adds skip videos already in the library`() {
        runBlocking { c.localLibrary.ingest(IngestRequest.Link("https://site/a")) }
        val playlist = app.stillwater.extract.LinkInfo.Playlist(
            "P", "https://site/p", null,
            listOf(app.stillwater.extract.LinkInfo.Entry("https://site/a", "A", null), app.stillwater.extract.LinkInfo.Entry("https://site/b", "B", null)),
        )
        vm.addPlaylist(playlist, null)
        assertEquals("Adding 1 video (1 already in your library)…", await { vm.messages.first() })
        runBlocking { assertEquals(2, c.db.localFiles().all().size) }
    }

    @Test fun `search across devices groups results per device and skips offline ones`() {
        runBlocking {
            c.localLibrary.ingest(IngestRequest.Link("https://h/beach_day.mp4"))
            c.localLibrary.ingest(IngestRequest.Link("https://h/forest.mp4"))
        }
        val local = c.sources.source(SourceId.ThisDevice)!!
        // Stand-in peers backed by the local library, enough to check grouping.
        c.sources.setRemote(
            listOf(
                SourceEntry(SourceId.Peer("on"), "Tablet", true) to local,
                SourceEntry(SourceId.Peer("off"), "Old phone", false) to local,
            ),
        )
        vm.setQuery("beach")
        vm.setSearchAll(true)
        val groups = await { vm.searchGroups.first { it.size == 2 } }
        assertEquals(listOf("Tablet", c.deviceName).sorted(), groups.map { it.source.name }.sorted())
        assertTrue(groups.all { g -> g.results.map { it.title } == listOf("beach day") })
        vm.setSearchAll(false)
        assertEquals(emptyList<Any>(), await { vm.searchGroups.first { it.isEmpty() } })
    }

    @Test fun `non-links don't trigger a preview`() {
        vm.previewLink("hello")
        assertEquals(LinkPreview.Idle, vm.linkPreview.value)
        vm.previewLink("ftp://x/y.mp4")
        assertEquals(LinkPreview.Idle, vm.linkPreview.value)
    }

    private fun card(kind: app.stillwater.core.model.FileKind, id: String = "f1", source: SourceId = SourceId.ThisDevice) =
        app.stillwater.source.FileCard(source, id, "File", kind, durationMs = null, thumbnail = null)

    @Test fun `opening a card routes by kind`() {
        vm.openFile(card(app.stillwater.core.model.FileKind.PDF))
        assertEquals(Screen.Reader(SourceId.ThisDevice, "f1"), vm.screen.value)
        vm.back()
        vm.openFile(card(app.stillwater.core.model.FileKind.VIDEO), queue = listOf("f1", "f2"))
        assertEquals(Screen.Player(SourceId.ThisDevice, "f1", listOf("f1", "f2")), vm.screen.value)
    }

    private fun insertOther(id: String, ext: String, mime: String?) {
        val rel = c.storage.let { s ->
            s.tempFile(id).writeText("hello")
            s.commitTemp(id, null, ext)
        }
        runBlocking {
            c.db.localFiles().insert(
                app.stillwater.data.db.LocalFileEntity(
                    id = id, title = "notes", titleIsExplicit = false,
                    origin = app.stillwater.core.model.Origin.LOCAL_FILE,
                    storageMode = app.stillwater.core.model.StorageMode.MANAGED,
                    input = "content://x/1", sourceUrl = null, location = rel, folderId = null,
                    sizeBytes = 5, mimeType = mime, thumbnailPath = null, addedAt = 1,
                    status = app.stillwater.core.model.IngestStatus.READY, progress = null, error = null,
                    kind = app.stillwater.core.model.FileKind.OTHER,
                ),
            )
        }
    }

    private fun insertScore(id: String, title: String, kind: app.stillwater.core.model.FileKind, mime: String?) = runBlocking {
        c.db.localFiles().insert(
            app.stillwater.data.db.LocalFileEntity(
                id = id, title = title, titleIsExplicit = true,
                origin = app.stillwater.core.model.Origin.LOCAL_FILE,
                storageMode = app.stillwater.core.model.StorageMode.MANAGED,
                input = "content://x/$id", sourceUrl = null, location = "library/unsorted/$id", folderId = null,
                sizeBytes = 5, mimeType = mime, thumbnailPath = null, addedAt = 1,
                status = app.stillwater.core.model.IngestStatus.READY, progress = null, error = null, kind = kind,
            ),
        )
    }

    @Test fun `add to concert ticks and unticks concerts for the selected scores, and leaves other files out`() {
        insertScore("s1", "Overture", app.stillwater.core.model.FileKind.PDF, "application/pdf")
        insertScore("s2", "Finale", app.stillwater.core.model.FileKind.OTHER, app.stillwater.score.MusicXml.MIME)
        insertScore("v1", "Clip", app.stillwater.core.model.FileKind.VIDEO, "video/mp4")
        val gala = runBlocking { c.concerts.create("Gala")!! }
        await { vm.videos.first { it?.size == 3 } }
        vm.toggleSelect("s1"); vm.toggleSelect("s2"); vm.toggleSelect("v1")
        vm.openAddToConcert()
        assertEquals("Left out 1 file: only sheet music goes in a concert", await { vm.messages.first() })
        assertEquals(setOf("s1", "s2"), vm.addToConcert.value!!.toSet())
        assertTrue("the selection is cleared", vm.selection.value.isEmpty())

        vm.setConcertMembership(gala, true)
        assertEquals(setOf("s1", "s2"), await { vm.concertMemberships.first { it[gala]?.size == 2 } }.getValue(gala))
        runBlocking { assertTrue("new pieces wait in Unordered", c.concerts.piecesNow(gala).none { it.ordered }) }
        vm.setConcertMembership(gala, false)
        await { vm.concertMemberships.first { it[gala].isNullOrEmpty() } }

        vm.createConcertForSelection("Recital")
        val recital = await { vm.concertChoices.first { l -> l.any { it.name == "Recital" } } }.single { it.name == "Recital" }
        assertEquals(setOf("s1", "s2"), await { vm.concertMemberships.first { it[recital.id]?.size == 2 } }.getValue(recital.id))
        assertEquals("one library row per score: nothing copied", 3, runBlocking { c.db.localFiles().allIds().size })
        vm.closeAddToConcert()
        assertEquals(null, vm.addToConcert.value)

        vm.toggleSelect("v1")
        vm.openAddToConcert()
        assertEquals("Only sheet music (PDF or MusicXML) can be added to a concert", await { vm.messages.first() })
        assertEquals(null, vm.addToConcert.value)
    }

    @Test fun `start concert opens the first piece in the reader, and next pieces replace it`() {
        insertScore("p1", "Overture", app.stillwater.core.model.FileKind.PDF, "application/pdf")
        insertScore("x2", "Finale", app.stillwater.core.model.FileKind.OTHER, app.stillwater.score.MusicXml.MIME)
        val gala = runBlocking { c.concerts.create("Gala")!!.also { c.concerts.add(it, listOf("p1", "x2"), ordered = true) } }
        val empty = runBlocking { c.concerts.create("Empty")!! }
        vm.open(Screen.Concerts)
        vm.open(Screen.Concert(empty))
        vm.startConcert(empty)
        assertEquals("Put pieces in the performance order first", await { vm.messages.first() })
        vm.back()
        vm.open(Screen.Concert(gala))
        vm.startConcert(gala)
        val first = await { vm.screen.first { it is Screen.Reader } } as Screen.Reader
        assertEquals("p1", first.fileId)
        assertEquals(0, first.run!!.index)
        vm.playConcertPiece(first.run!!.next()!!)
        assertEquals("MusicXML opens in the score viewer", "x2", (vm.screen.value as Screen.Score).fileId)
        vm.back()
        assertEquals("leaving returns to the concert", Screen.Concert(gala), vm.screen.value)
    }

    @Test fun `concerts for the checkboxes list upcoming first, then past, by the injected day`() {
        viewModels.clear()
        vm = ViewModelProvider.create(viewModels, viewModelFactory {
            initializer { AppViewModel(c) { java.time.LocalDate.of(2026, 12, 2) } }
        })[AppViewModel::class]
        runBlocking {
            c.concerts.create("Spring", java.time.LocalDate.of(2027, 4, 1))
            c.concerts.create("Autumn", java.time.LocalDate.of(2026, 10, 1))
            c.concerts.create("Someday")
            c.concerts.create("Winter", java.time.LocalDate.of(2026, 12, 20))
        }
        assertEquals(listOf("Winter", "Spring", "Someday", "Autumn"), await { vm.concertChoices.first { it.size == 4 } }.map { it.name })
    }

    @Test fun `tapping a file Wave Pool can't show never hands it to another app`() {
        insertOther("o1", "txt", "text/plain")
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, id = "o1"))
        assertEquals("Wave Pool can't show this kind of file. Select it and choose Open with.", await { vm.messages.first() })
        assertEquals(Screen.Library, vm.screen.value)
    }

    @Test fun `tapping a compressed MusicXML file opens the score viewer`() {
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        insertOther("m1", "mxl", "application/zip")
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, id = "m1"))
        assertEquals(Screen.Score("m1"), await { vm.screen.first { it is Screen.Score } })
    }

    @Test fun `tapping a photo opens it in the in-app image viewer, not another app`() {
        // FileProvider caches its roots statically; each Robolectric test has a new files dir, so start fresh.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        insertOther("i1", "jpg", "image/jpeg")
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, id = "i1"))
        assertEquals(Screen.Image("i1"), await { vm.screen.first { it is Screen.Image } })
        assertTrue(isViewableImage("image/PNG"))
        assertFalse(isViewableImage("image/heic"))
        assertFalse(isViewableImage(null))
    }

    @Test fun `a photo saved without a type (as camera photos and shared files were) still opens in the image viewer`() {
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        insertOther("i2", "jpg", null)
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, id = "i2"))
        assertEquals(Screen.Image("i2"), await { vm.screen.first { it is Screen.Image } })
    }

    @Test fun `Open with on one selected file offers it to other apps through the file provider`() {
        // FileProvider caches its roots statically; each Robolectric test has a new files dir, so start fresh.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        insertOther("o1", "txt", "text/plain")
        vm.toggleSelect("o1")
        vm.openSelectedWith()
        val event = await { vm.events.first() } as UiEvent.OpenWith
        assertEquals("text/plain", event.target.mimeType)
        assertTrue(event.target.uri, event.target.uri.startsWith("content://${ApplicationProvider.getApplicationContext<StillwaterApp>().packageName}.files/"))
        assertTrue(vm.selection.value.isEmpty())
    }

    /** A stand-in peer "p" whose files are download-only and downloadable as [kind]. */
    private fun downloadOnlyPeer(kind: app.stillwater.core.model.FileKind = app.stillwater.core.model.FileKind.OTHER) {
        val peer = object : app.stillwater.source.LibrarySource by c.sources.source(SourceId.ThisDevice)!! {
            override suspend fun open(id: String) = app.stillwater.source.OpenTarget.DownloadOnly
            override suspend fun downloadRequest(id: String) = IngestRequest.Link(
                "http://10.0.0.9:1/api/v1/files/$id/stream", title = "File $id",
                provenanceUrl = app.stillwater.source.PeerLinks.provenance("p", id), expectedKind = kind,
            )
        }
        c.sources.setRemote(listOf(SourceEntry(SourceId.Peer("p"), "Tablet", true) to peer))
    }

    @Test fun `tapping a peer's other file asks before downloading it, and confirming queues one download`() {
        downloadOnlyPeer()
        val other = card(app.stillwater.core.model.FileKind.OTHER, source = SourceId.Peer("p"))
        vm.openFile(other)
        assertEquals(other, await { vm.downloadPrompt.first { it != null } })
        runBlocking { assertEquals(0, c.db.localFiles().all().size) } // asking copies nothing
        vm.confirmDownload()
        assertEquals("Downloading to this device…", await { vm.messages.first() })
        assertEquals(null, vm.downloadPrompt.value)
        runBlocking {
            val rows = c.db.localFiles().all()
            assertEquals(1, rows.size)
            val copy = c.localLibrary.copyOf(app.stillwater.source.PeerLinks.provenance("p", "f1")).first()!!
            assertEquals(app.stillwater.core.model.FileKind.OTHER, copy.kind)
        }
    }

    @Test fun `dismissing the download prompt copies nothing`() {
        downloadOnlyPeer()
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, source = SourceId.Peer("p")))
        await { vm.downloadPrompt.first { it != null } }
        vm.dismissDownload()
        assertEquals(null, vm.downloadPrompt.value)
        runBlocking { assertEquals(0, c.db.localFiles().all().size) }
    }

    @Test fun `a peer PDF's temporary copy can never be handed to another app`() {
        // Read the provider's paths directly: FileProvider caches them per authority across tests.
        val context = ApplicationProvider.getApplicationContext<StillwaterApp>()
        val parser = context.resources.getXml(app.stillwater.R.xml.file_paths)
        val roots = mutableListOf<String>()
        while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name != "paths") roots += parser.name
        }
        assertTrue(roots.isNotEmpty())
        // Library files only; nothing under the cache, where peer copies live.
        assertEquals(emptyList<String>(), roots.filter { it == "cache-path" || it == "external-cache-path" || it == "root-path" })
    }

    @Test fun `the chat export provider grants only files in the export directory`() {
        val context = ApplicationProvider.getApplicationContext<StillwaterApp>()
        val export = java.io.File(c.aiExportDirectory, "test.md")
        val peerPdf = java.io.File(context.cacheDir, "peer-view/temp.pdf")
        val uri = androidx.core.content.FileProvider.getUriForFile(context, c.aiExportAuthority, export)
        assertEquals(c.aiExportAuthority, uri.authority)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            androidx.core.content.FileProvider.getUriForFile(context, c.aiExportAuthority, peerPdf)
        }
    }

    @Test fun `a peer's other file already on this device is not downloaded again`() {
        downloadOnlyPeer()
        vm.downloadFromPeer(SourceId.Peer("p"), "f1")
        assertEquals("Downloading to this device…", await { vm.messages.first() })
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, source = SourceId.Peer("p")))
        assertEquals("Already on this device", await { vm.messages.first() })
        assertEquals(null, vm.downloadPrompt.value)
        vm.downloadFromPeer(SourceId.Peer("p"), "f1")
        assertEquals("Already on this device", await { vm.messages.first() })
        runBlocking { assertEquals(1, c.db.localFiles().all().size) }
    }

    @Test fun `a file that turns out not to be a video leaves the player`() {
        val queued = card(app.stillwater.core.model.FileKind.VIDEO).copy(status = app.stillwater.core.model.IngestStatus.ACQUIRING)
        vm.openFile(queued)
        assertEquals(Screen.Player(SourceId.ThisDevice, "f1"), vm.screen.value)
        // Still arriving, or really a video: stay.
        vm.onPlayerItemChanged(queued)
        vm.onPlayerItemChanged(card(app.stillwater.core.model.FileKind.VIDEO))
        vm.onPlayerItemChanged(card(app.stillwater.core.model.FileKind.PDF).copy(status = app.stillwater.core.model.IngestStatus.ACQUIRING))
        assertEquals(Screen.Player(SourceId.ThisDevice, "f1"), vm.screen.value)
        // Ready as a PDF: the reader takes the player's place on the stack.
        vm.onPlayerItemChanged(card(app.stillwater.core.model.FileKind.PDF))
        assertEquals(Screen.Reader(SourceId.ThisDevice, "f1"), vm.screen.value)
        assertTrue(vm.back())
        assertEquals(Screen.Library, vm.screen.value)
    }

    @Test fun `a file that turns out to be some other kind leaves the player and opens as that kind`() {
        downloadOnlyPeer()
        vm.openFile(card(app.stillwater.core.model.FileKind.VIDEO, source = SourceId.Peer("p")))
        vm.onPlayerItemChanged(card(app.stillwater.core.model.FileKind.OTHER, source = SourceId.Peer("p")))
        assertEquals(Screen.Library, vm.screen.value)
        assertEquals(card(app.stillwater.core.model.FileKind.OTHER, source = SourceId.Peer("p")), await { vm.downloadPrompt.first { it != null } })
    }

    @Test fun `player rerouting is decided by kind once ready`() {
        val pdf = card(app.stillwater.core.model.FileKind.PDF)
        assertEquals(PlayerReroute.Reader, playerReroute(pdf))
        assertEquals(PlayerReroute.Reopen, playerReroute(card(app.stillwater.core.model.FileKind.OTHER)))
        assertEquals(null, playerReroute(card(app.stillwater.core.model.FileKind.VIDEO)))
        assertEquals(null, playerReroute(pdf.copy(status = app.stillwater.core.model.IngestStatus.PROBING)))
    }

    @Test fun `bulk download from a peer takes every kind it offers`() {
        val kinds = mapOf(
            "v" to app.stillwater.core.model.FileKind.VIDEO,
            "p" to app.stillwater.core.model.FileKind.PDF,
            "o" to app.stillwater.core.model.FileKind.OTHER,
        )
        val peer = object : app.stillwater.source.LibrarySource by c.sources.source(SourceId.ThisDevice)!! {
            override suspend fun downloadRequest(id: String) = kinds[id]?.let {
                IngestRequest.Link(
                    "http://10.0.0.9:1/api/v1/files/$id/stream", title = "File $id",
                    provenanceUrl = app.stillwater.source.PeerLinks.provenance("dl", id), expectedKind = it,
                )
            }
        }
        c.sources.setRemote(listOf(SourceEntry(SourceId.Peer("dl"), "Tablet", true) to peer))
        vm.selectSource(SourceId.Peer("dl"))
        await { vm.selected.first { it == SourceId.Peer("dl") } }
        listOf("v", "p", "o", "gone").forEach(vm::toggleSelect)
        vm.downloadSelected()
        assertEquals("Downloading 3 files to this device…", await { vm.messages.first() })
        runBlocking {
            for ((id, kind) in kinds) {
                val copy = c.localLibrary.copyOf(app.stillwater.source.PeerLinks.provenance("dl", id)).first()!!
                assertEquals(kind, copy.kind)
            }
        }
        // Already downloaded, or not downloadable: nothing new.
        listOf("v", "gone").forEach(vm::toggleSelect)
        vm.downloadSelected()
        assertEquals("Nothing new to download", await { vm.messages.first() })
    }

    @Test fun `a PDF whose ingest failed points to Downloads instead of opening`() {
        vm.openFile(card(app.stillwater.core.model.FileKind.PDF).copy(status = app.stillwater.core.model.IngestStatus.FAILED))
        assertEquals("Couldn't add this file. Retry it from Downloads.", await { vm.messages.first() })
        assertEquals(Screen.Library, vm.screen.value)
    }

    @Test fun `creating a folder selects it`() {
        vm.createFolder("Trips")
        await { vm.filter.first { it is FolderFilter.InFolder } }
        assertEquals(listOf("Trips"), await { c.localLibrary.folderOverview().first { it.folders.isNotEmpty() } }.folders.map { it.name })
    }
}
