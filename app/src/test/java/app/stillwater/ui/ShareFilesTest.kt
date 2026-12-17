package app.stillwater.ui

import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.versions.FileLinkEntity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShareFilesTest {
    private val c get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container
    private val pkg get() = ApplicationProvider.getApplicationContext<StillwaterApp>().packageName
    private lateinit var vm: AppViewModel
    private val viewModels = ViewModelStore()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // FileProvider caches its roots statically; each Robolectric test has a new files dir, so start fresh.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as java.util.HashMap<*, *>).clear() }
        vm = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AppViewModel(c) } })[AppViewModel::class]
    }

    @After fun tearDown() {
        viewModels.clear()
        Dispatchers.resetMain()
    }

    private fun <T> await(block: suspend () -> T) = runBlocking { withTimeout(5_000) { block() } }

    private fun insert(id: String, ext: String, mime: String?, kind: FileKind, status: IngestStatus = IngestStatus.READY) {
        val rel = c.storage.let { s ->
            s.tempFile(id).writeText("data-$id")
            s.commitTemp(id, null, ext)
        }
        await {
            c.db.localFiles().insert(
                LocalFileEntity(
                    id = id, title = "Title $id", titleIsExplicit = false, origin = Origin.LOCAL_FILE, storageMode = StorageMode.MANAGED,
                    input = "content://x/$id", sourceUrl = null, location = rel, folderId = null, sizeBytes = 8, mimeType = mime,
                    thumbnailPath = null, addedAt = 1, status = status, progress = null, error = null, kind = kind,
                ),
            )
        }
    }

    private fun recordingOf(recording: String, score: String) =
        await { c.versionDao.link(FileLinkEntity(fromId = recording, toId = score, relation = "recording_of")) }

    private fun select(vararg ids: String) = ids.forEach(vm::toggleSelect)

    private fun shareEvent() = await { vm.events.first() } as UiEvent.Share

    // ---- received files ----

    @Test fun `files shared to Stillwater are added as copies and PDFs get the role question`() {
        vm.addSharedFiles(listOf(PickedFile("content://mail/1", "Etude.pdf", 10), PickedFile("content://mail/2", "Song.musicxml", 20)))
        assertEquals("Adding 2 files…", await { vm.messages.first() })
        assertEquals(1, vm.rolePrompt.value?.size)
        val rows = await { c.db.localFiles().all() }
        assertEquals(2, rows.size)
        // Copies, not references: the sharing app's grant is temporary.
        assertTrue(rows.all { it.file.storageMode == StorageMode.MANAGED })
        assertEquals(setOf("content://mail/1", "content://mail/2"), rows.map { it.file.input }.toSet())
    }

    @Test fun `received files switch to this device's library`() {
        vm.addSharedFiles(listOf(PickedFile("content://mail/1", "Etude.pdf", 10)))
        assertEquals(app.stillwater.source.SourceId.ThisDevice, vm.selected.value)
        assertEquals(Screen.Library, vm.screen.value)
    }

    // ---- share ----

    @Test fun `sharing one file builds a send intent with a provider uri, mime, flags and clip data`() {
        insert("a1", "pdf", "application/pdf", FileKind.PDF)
        select("a1")
        vm.shareSelected()
        val event = shareEvent()
        assertTrue(vm.selection.value.isEmpty())
        val intent = ShareFiles.intent(event.files)
        assertEquals(android.content.Intent.ACTION_SEND, intent.action)
        assertEquals("application/pdf", intent.type)
        val uri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)!!
        assertTrue(uri.toString(), uri.toString().startsWith("content://$pkg.files/"))
        assertEquals("content", uri.scheme)
        assertEquals(uri, intent.clipData!!.getItemAt(0).uri)
        assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("Title a1", event.files.single().title)
    }

    @Test fun `MusicXML is shared with its MusicXML type even when recorded as plain xml`() {
        insert("m1", "musicxml", "text/xml", FileKind.OTHER)
        select("m1")
        vm.shareSelected()
        assertEquals("application/vnd.recordare.musicxml+xml", ShareFiles.intent(shareEvent().files).type)
    }

    @Test fun `sharing several files sends multiple with one mime when they agree, a wildcard when they differ`() {
        insert("a1", "pdf", "application/pdf", FileKind.PDF)
        insert("a2", "pdf", "application/pdf", FileKind.PDF)
        insert("m1", "musicxml", "text/xml", FileKind.OTHER)
        select("a1", "a2")
        vm.shareSelected()
        val same = ShareFiles.intent(shareEvent().files)
        assertEquals(android.content.Intent.ACTION_SEND_MULTIPLE, same.action)
        assertEquals("application/pdf", same.type)
        assertEquals(2, same.getParcelableArrayListExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)!!.size)
        assertEquals(2, same.clipData!!.itemCount)
        assertTrue(same.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

        // Same top-level type: that wildcard.
        select("a1", "m1")
        vm.shareSelected()
        assertEquals("application/*", ShareFiles.intent(shareEvent().files).type)
        assertEquals("*/*", ShareFiles.commonType(listOf("application/pdf", "audio/mp4")))
    }

    @Test fun `the chooser carries the grant`() {
        insert("a1", "pdf", "application/pdf", FileKind.PDF)
        select("a1")
        vm.shareSelected()
        val chooser = ShareFiles.chooser(ShareFiles.intent(shareEvent().files))
        assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
        assertTrue(chooser.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun `a file with recordings asks before sharing and never includes audio silently`() {
        insert("s1", "pdf", "application/pdf", FileKind.PDF)
        insert("r1", "m4a", "audio/mp4", FileKind.VIDEO)
        insert("r2", "m4a", "audio/mp4", FileKind.VIDEO)
        insert("r3", "m4a", "audio/mp4", FileKind.VIDEO, IngestStatus.FAILED) // not ready: not offered
        recordingOf("r1", "s1"); recordingOf("r2", "s1"); recordingOf("r3", "s1")
        select("s1")
        vm.shareSelected()
        val prompt = await { vm.sharePrompt.first { it != null } }!!
        assertEquals(listOf("s1"), prompt.fileIds)
        assertEquals(2, prompt.recordingCount)
        assertEquals("File and its 2 recordings", prompt.withRecordingsLabel)
        assertEquals("Share the file only", prompt.fileOnlyLabel)

        vm.answerSharePrompt(includeRecordings = false)
        assertNull(vm.sharePrompt.value)
        assertEquals(listOf("Title s1"), shareEvent().files.map { it.title })

        select("s1")
        vm.shareSelected()
        await { vm.sharePrompt.first { it != null } }
        vm.answerSharePrompt(includeRecordings = true)
        val withAudio = shareEvent().files
        assertEquals(listOf("Title s1", "Title r1", "Title r2").sorted(), withAudio.map { it.title }.sorted())
        assertEquals(setOf("application/pdf", "audio/mp4"), withAudio.map { it.mimeType }.toSet())
    }

    @Test fun `cancelling the question shares nothing`() {
        insert("s1", "pdf", "application/pdf", FileKind.PDF)
        insert("r1", "m4a", "audio/mp4", FileKind.VIDEO)
        recordingOf("r1", "s1")
        select("s1")
        vm.shareSelected()
        await { vm.sharePrompt.first { it != null } }
        vm.answerSharePrompt(includeRecordings = null)
        assertNull(vm.sharePrompt.value)
        assertNull(runBlocking { kotlinx.coroutines.withTimeoutOrNull(300) { vm.events.first() } })
    }

    @Test fun `a selected recording that is itself shared is not asked about`() {
        insert("s1", "pdf", "application/pdf", FileKind.PDF)
        insert("r1", "m4a", "audio/mp4", FileKind.VIDEO)
        recordingOf("r1", "s1")
        select("r1") // the audio alone: the person chose it explicitly
        vm.shareSelected()
        assertNull(vm.sharePrompt.value)
        assertEquals(listOf("Title r1"), shareEvent().files.map { it.title })
    }

    @Test fun `files that are not ready are not shared`() {
        insert("a1", "pdf", "application/pdf", FileKind.PDF, IngestStatus.PENDING)
        select("a1")
        vm.shareSelected()
        assertEquals("Nothing to share yet: the selected files are still being added", await { vm.messages.first() })
    }

    // ---- save a copy ----

    @Test fun `save a copy suggests the title with its extension and the files type`() {
        insert("a1", "pdf", "application/pdf", FileKind.PDF)
        insert("m1", "musicxml", "text/xml", FileKind.OTHER)
        select("a1")
        vm.saveCopySelected()
        val pdf = await { vm.events.first() } as UiEvent.SaveCopy
        assertEquals("Title a1.pdf", pdf.suggestedName)
        assertEquals("application/pdf", pdf.mimeType)

        select("m1")
        vm.saveCopySelected()
        val xml = await { vm.events.first() } as UiEvent.SaveCopy
        assertEquals("Title m1.musicxml", xml.suggestedName)
        assertEquals("application/vnd.recordare.musicxml+xml", xml.mimeType)
    }

    @Test fun `copying the file writes its bytes to the chosen destination`() {
        insert("a1", "pdf", "application/pdf", FileKind.PDF)
        select("a1")
        vm.saveCopySelected()
        val event = await { vm.events.first() } as UiEvent.SaveCopy
        val out = java.io.ByteArrayOutputStream()
        vm.saveCopyTo(event, "content://dest/1", object : ContentIo {
            override fun openInput(uri: String): java.io.InputStream? = null
            override fun openOutput(uri: String): java.io.OutputStream? = out.takeIf { uri == "content://dest/1" }
        })
        assertEquals("Saved a copy", await { vm.messages.first() })
        assertEquals("data-a1", out.toString())
    }

    @Test fun `a failed copy reports instead of crashing`() {
        insert("a1", "pdf", "application/pdf", FileKind.PDF)
        select("a1")
        vm.saveCopySelected()
        val event = await { vm.events.first() } as UiEvent.SaveCopy
        vm.saveCopyTo(event, "content://dest/1", object : ContentIo {
            override fun openInput(uri: String): java.io.InputStream? = null
            override fun openOutput(uri: String): java.io.OutputStream? = throw java.io.IOException("disk full")
        })
        assertEquals("Couldn't save a copy: disk full", await { vm.messages.first() })
    }

    @Test fun `file names are made safe and keep one extension`() {
        assertEquals("Etude No. 3.pdf", suggestedFileName("Etude No. 3", "pdf"))
        assertEquals("Etude.PDF", suggestedFileName("Etude.PDF", "pdf")) // already ends with it, in any case
        assertEquals("A_B_C.musicxml", suggestedFileName("A/B:C", "musicxml"))
        assertEquals("file", suggestedFileName("  ..  ", null))
    }

    @Test fun `the save picker asks for the files own type and name`() {
        val context = ApplicationProvider.getApplicationContext<StillwaterApp>()
        val intent = CreateDocumentOfType().createIntent(
            context, UiEvent.SaveCopy("a1", "Song.musicxml", "application/vnd.recordare.musicxml+xml"),
        )
        assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals("application/vnd.recordare.musicxml+xml", intent.type)
        assertEquals("Song.musicxml", intent.getStringExtra(android.content.Intent.EXTRA_TITLE))
        assertTrue(intent.categories.contains(android.content.Intent.CATEGORY_OPENABLE))
        assertNull(CreateDocumentOfType().parseResult(android.app.Activity.RESULT_CANCELED, android.content.Intent().setData(android.net.Uri.parse("content://x/1"))))
    }
}
