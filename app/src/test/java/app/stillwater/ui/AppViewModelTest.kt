package app.stillwater.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.testing.testViewModelScope
import app.stillwater.data.local.FolderFilter
import app.stillwater.ingest.IngestRequest
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppViewModelTest {
    private val c get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container
    private lateinit var vm: AppViewModel
    private val viewModels = ViewModelStore()

    @Before fun setUp() {
        // FileProvider caches its roots statically, per authority; each Robolectric test has a new files dir.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        vm = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AppViewModel(c, testViewModelScope()) } })[AppViewModel::class]
    }

    // The view model runs on testViewModelScope(), never Dispatchers.Main, so no setMain/resetMain here (#113).
    // Clear it so its Eagerly-started flows stop collecting after the test.
    @After fun tearDown() {
        viewModels.clear()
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

    @Test fun `clearing the view model cancels the scope it was given`() {
        val scope = testViewModelScope()
        val store = ViewModelStore()
        ViewModelProvider.create(store, viewModelFactory { initializer { AppViewModel(c, scope) } })[AppViewModel::class]
        assertTrue(scope.coroutineContext[kotlinx.coroutines.Job]!!.isActive)
        store.clear()
        assertFalse(scope.coroutineContext[kotlinx.coroutines.Job]!!.isActive)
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

    private fun vmWithAiOn(): AppViewModel {
        c.aiSettings.setEnabled(true)
        return ViewModelProvider.create(viewModels, viewModelFactory { initializer { AppViewModel(c, testViewModelScope()) } })["ai-on", AppViewModel::class]
    }

    @Test fun `with AI on the app opens to the chat and back from it leaves the app`() {
        try {
            val home = vmWithAiOn()
            assertEquals(Screen.Chat, home.screen.value)
            assertFalse(home.canGoBack.value)
            assertFalse(home.back())
            home.openLibrary()
            assertEquals(Screen.Library, home.screen.value)
            assertTrue(home.canGoBack.value)
            home.open(Screen.Settings())
            assertTrue(home.back())
            assertTrue(home.back())
            assertEquals("other screens return to the chat", Screen.Chat, home.screen.value)
            home.open(Screen.Downloads)
            home.open(Screen.Storage)
            home.goHome()
            assertEquals(Screen.Chat, home.screen.value)
            assertFalse(home.canGoBack.value)
        } finally {
            c.aiSettings.setEnabled(false)
        }
    }

    @Test fun `with AI off the library stays the home screen`() {
        assertEquals(Screen.Library, vm.screen.value)
        assertFalse(vm.canGoBack.value)
        vm.openLibrary()
        assertFalse("the library isn't stacked on itself", vm.canGoBack.value)
    }

    @Test fun `the chat home follows the AI switch`() {
        vm.open(Screen.Settings())
        c.aiSettings.setEnabled(true)
        try {
            assertEquals("turning AI on keeps the open screen", Screen.Settings(), vm.screen.value)
            assertTrue(vm.back())
            assertEquals(Screen.Library, vm.screen.value)
            assertTrue("the chat is under it", vm.back())
            assertEquals(Screen.Chat, vm.screen.value)
            vm.open(Screen.Settings())
        } finally {
            c.aiSettings.setEnabled(false)
        }
        assertEquals(Screen.Settings(), vm.screen.value)
        assertTrue(vm.back())
        assertEquals("turning AI off makes the library the root again", Screen.Library, vm.screen.value)
        assertFalse(vm.canGoBack.value)
    }

    @Test fun `shares and source picks land in the library above the chat home`() {
        try {
            val home = vmWithAiOn()
            home.handleSharedText("Great video https://youtu.be/abc")
            assertEquals(Screen.Library, home.screen.value)
            assertTrue(home.back())
            assertEquals(Screen.Chat, home.screen.value)
            home.open(Screen.Settings())
            home.selectSource(SourceId.ThisDevice)
            assertEquals(Screen.Library, home.screen.value)
            assertTrue(home.back())
            assertEquals(Screen.Chat, home.screen.value)
        } finally {
            c.aiSettings.setEnabled(false)
        }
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
        vm.answerRolePrompt(app.stillwater.core.model.ContentRole.BOOK)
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
        vm.setSelectedRole(app.stillwater.core.model.ContentRole.OTHER)
        assertEquals("Marked 2 files as other", await { vm.messages.first() })
        runBlocking { assertTrue(ids.all { c.localLibrary.get(it)!!.role == app.stillwater.core.model.ContentRole.OTHER }) }
        vm.toggleSelect(ids[0]); vm.setSelectedRole(null)
        assertEquals("File type cleared", await { vm.messages.first() })
        runBlocking { assertEquals(null, c.localLibrary.get(ids[0])!!.role) }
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

    @Test fun `tapping a file Wave Pool can't show never hands it to another app`() {
        insertOther("o1", "txt", "text/plain")
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, id = "o1"))
        assertEquals("Wave Pool can't show this kind of file. Select it and choose Open with.", await { vm.messages.first() })
        assertEquals(Screen.Library, vm.screen.value)
    }

    @Test fun `a MusicXML file is like any other file - tapping points to Open with, which offers its MusicXML type`() {
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        insertOther("m1", "mxl", "application/zip")
        vm.openFile(card(app.stillwater.core.model.FileKind.OTHER, id = "m1"))
        assertEquals("Wave Pool can't show this kind of file. Select it and choose Open with.", await { vm.messages.first() })
        assertEquals(Screen.Library, vm.screen.value)
        vm.toggleSelect("m1")
        vm.openSelectedWith()
        val event = await { vm.events.first() } as UiEvent.OpenWith
        assertEquals("application/vnd.recordare.musicxml", event.target.mimeType)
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

    private fun entry(url: String, image: Boolean = false, suggested: Boolean = true) = app.stillwater.extract.LinkInfo.Entry(
        url, null, null, if (image) app.stillwater.extract.LinkInfo.MediaType.IMAGE else app.stillwater.extract.LinkInfo.MediaType.VIDEO,
        referer = "https://site/page", suggested = suggested,
    )

    @Test fun `a page yt-dlp can't read is looked at more closely by itself, a private video is not`() {
        val found = app.stillwater.extract.LinkInfo.Playlist("Page", "https://site/page", null, listOf(entry("https://site/a.mp4")), foundOnPage = true)
        var error: Exception = app.stillwater.extract.UnsupportedLinkByExtractorException("No video found")
        c.linkExtractor = object : app.stillwater.extract.LinkExtractor {
            override suspend fun inspect(url: String, referer: String?) = throw error
            override suspend fun lookCloser(url: String) = found
            override suspend fun download(
                url: String, quality: app.stillwater.extract.Quality, outDir: java.io.File, baseName: String, subtitleLangs: List<String>,
                referer: String?, onProgress: suspend (Float?) -> Unit,
            ) = error("unused")
            override suspend fun version() = null
            override suspend fun update() = false
        }
        // The lookup waits for typing to stop, so this needs a scope whose clock runs.
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        val vm = AppViewModel(c, scope)
        vm.previewLink("https://site/page")
        val ready = await { vm.linkPreview.first { it is LinkPreview.Ready } } as LinkPreview.Ready
        assertTrue(ready.closer)
        error = java.io.IOException("Private video")
        vm.previewLink("https://site/private")
        val failed = await { vm.linkPreview.first { it is LinkPreview.Failed } } as LinkPreview.Failed
        assertEquals("Private video" to false, failed.message to failed.closer)
        vm.lookCloser("https://site/private")
        assertEquals(found, (await { vm.linkPreview.first { it is LinkPreview.Ready } } as LinkPreview.Ready).info)
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test fun `items picked from a page remember the page and are counted by type`() {
        val picked = listOf(entry("https://site/a.mp4"), entry("https://site/1.jpg", image = true), entry("https://site/2.jpg", image = true))
        vm.addPlaylist(app.stillwater.extract.LinkInfo.Playlist("Page", "https://site/page", null, picked, foundOnPage = true), null)
        assertEquals("Adding 1 video and 2 images…", await { vm.messages.first() })
        val rows = await { c.localLibrary.videos(FolderFilter.All).first { it.size == 3 } }
        assertEquals(setOf("https://site/page"), runBlocking { rows.map { c.db.localFiles().get(it.id)!!.file.pageUrl } }.toSet())
        assertEquals("3 images", mediaCount(List(3) { entry("x", image = true) }))
        assertEquals("0 videos", mediaCount(emptyList()))
    }
}
