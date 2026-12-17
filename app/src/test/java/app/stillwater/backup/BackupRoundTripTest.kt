package app.stillwater.backup

import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.data.AiApprovalEntity
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.data.AiTier
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.Origin
import app.stillwater.data.db.PeerEntity
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.data.local.FolderFilter
import app.stillwater.data.local.IngestScheduler
import app.stillwater.data.local.LocalLibrary
import app.stillwater.data.local.RoomIngestIndex
import app.stillwater.ingest.Acquired
import app.stillwater.ingest.AcquireJob
import app.stillwater.ingest.ContentUriAcquirer
import app.stillwater.ingest.IngestPipeline
import app.stillwater.ingest.IngestRequest
import app.stillwater.ingest.MediaAcquirer
import app.stillwater.ingest.FileProber
import app.stillwater.ingest.ProbeResult
import app.stillwater.playback.PlaybackKeys
import app.stillwater.playback.PlaybackStore
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Export a library with files, then restore it into a fresh one through the real pipeline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupRoundTripTest {
    @get:Rule val tmp = TemporaryFolder()

    private inner class Lib(root: File) {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java)
            .allowMainThreadQueries().build()
        val storage = LibraryStorage(root)
        val enqueued = mutableListOf<String>()
        val linkDownloads = mutableListOf<String>()
        private val fakeLink = object : MediaAcquirer {
            override suspend fun acquire(job: AcquireJob, onProgress: suspend (Float?) -> Unit): Acquired {
                linkDownloads += job.input
                storage.tempFile(job.videoId).writeBytes(job.input.toByteArray())
                return Acquired(MediaLocation.Managed(storage.commitTemp(job.videoId, job.folderId, "mp4")), 1, "video/mp4", null)
            }
        }
        private val prober = object : FileProber {
            override suspend fun probe(location: MediaLocation, thumbnailOut: File) = ProbeResult(10_000, 1, 1, null, null, false, kind = FileKind.VIDEO)
        }
        private val probers = FileKind.entries.associateWith { k ->
            if (k == FileKind.MARKDOWN) app.stillwater.ingest.OtherProber(FileKind.MARKDOWN)
            else if (k == FileKind.PDF) object : FileProber {
                override suspend fun probe(location: MediaLocation, thumbnailOut: File) =
                    ProbeResult(null, null, null, null, null, false, kind = FileKind.PDF, pageCount = 12)
            } else prober
        }
        val pipeline = IngestPipeline(
            RoomIngestIndex(db), storage,
            mapOf(
                Origin.REMOTE_LINK to fakeLink,
                Origin.LOCAL_FILE to ContentUriAcquirer(ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, storage),
            ),
            probers,
        )
        val library = LocalLibrary(db, storage, pipeline, object : IngestScheduler {
            override fun enqueue(videoId: String, needsNetwork: Boolean) { enqueued += videoId }
            override fun cancel(videoId: String) {}
        }, probers)
        val playback = PlaybackStore(db.playback())
        suspend fun drain() { enqueued.toList().also { enqueued.clear() }.forEach { pipeline.process(it) } }
    }

    @Test fun `export with files then restore into an empty library`() = runTest {
        val a = Lib(tmp.newFolder("a"))
        val trips = a.library.createFolder("Trips")
        val linkVideo = a.library.ingest(IngestRequest.Link("https://h/beach.mp4", folderId = trips)); a.drain()
        val bytes = a.storage.resolve((a.library.get(linkVideo)!!.location as MediaLocation.Managed).relativePath).readBytes()
        a.library.renameVideo(linkVideo, "Beach day")
        val userFile = tmp.newFile("mine.mp4").apply { writeText("user's own file") }
        val linked = a.library.ingest(IngestRequest.File(Uri.fromFile(userFile).toString(), keepInPlace = true)); a.drain()
        val fromPeer = a.library.ingest(IngestRequest.Link("http://10.0.0.5:1/s", provenanceUrl = "stillwater-peer://tab/x")); a.drain()
        a.playback.save(PlaybackKeys.local(linkVideo), 4_000_000, 10_000_000)
        a.db.peers().upsert(PeerEntity("tab", "Tablet", 0))
        a.library.setFavorite(linkVideo, true)
        a.library.setTags(linkVideo, listOf("Summer", "Beach"))
        val addedAt = a.library.get(linkVideo)!!.addedAt

        val backupDir = tmp.newFolder("backup")
        val result = BackupExporter(a.db, a.storage, "1.0", "Phone").export(FileBackupTarget(backupDir), includeFiles = true)
        assertEquals(3, result.videos)
        assertEquals(2, result.filesCopied) // the link download and the peer download; linked files aren't copied
        assertTrue(File(backupDir, "videos/Trips/Beach day.mp4").exists())

        // Fresh install.
        val b = Lib(tmp.newFolder("b"))
        val target = FileBackupTarget(backupDir)
        val plan = RestorePlanner.plan(
            BackupRestorer.readManifest(target), b.db.localFiles().allIds().toSet(), target::exists,
            canRead = { File(Uri.parse(it).path!!).exists() }, redownload = true,
        )
        assertEquals(2, plan.copies)
        assertEquals(1, plan.relinks)
        val r = BackupRestorer(b.db, b.library, b.storage).restore(target, plan)
        assertEquals(3, r.queued)
        assertEquals(1, r.foldersCreated)
        b.drain()

        val restored = b.library.get(linkVideo)!! // same id as before
        assertEquals(IngestStatus.READY, restored.status)
        assertEquals("Beach day", restored.title)
        assertEquals(addedAt, restored.addedAt)
        assertEquals("Trips", b.library.folderOverview().first().folders.single { it.id == restored.folderId }.name)
        assertArrayEquals(bytes, b.storage.resolve((restored.location as MediaLocation.Managed).relativePath).readBytes())
        assertEquals(MediaLocation.Reference(Uri.fromFile(userFile).toString()), b.library.get(linked)!!.location)
        assertEquals(IngestStatus.READY, b.library.get(fromPeer)!!.status) // its file was in the backup
        assertTrue(b.linkDownloads.isEmpty()) // nothing re-downloaded: files came from the backup
        assertEquals(4_000_000L, b.playback.get(PlaybackKeys.local(linkVideo))!!.positionMs)
        assertEquals(listOf("tab"), b.db.peers().all().map { it.installId })
        assertEquals(true, b.library.get(linkVideo)!!.favorite)
        assertEquals(listOf("Beach", "Summer"), b.library.tagsFor(linkVideo).first())

        // Restoring again changes nothing.
        val again = RestorePlanner.plan(BackupRestorer.readManifest(target), b.db.localFiles().allIds().toSet(), target::exists, { true }, true)
        assertEquals(3, again.skipped.size)
        assertEquals(3, b.library.videos(FolderFilter.All).first().size)
    }

    @Test fun `zip backup round trip restores the same rows and files`() = runTest {
        val a = Lib(tmp.newFolder("a"))
        val trips = a.library.createFolder("Trips")
        val video = a.library.ingest(IngestRequest.Link("https://h/beach.mp4", folderId = trips)); a.drain()
        val bytes = a.storage.resolve((a.library.get(video)!!.location as MediaLocation.Managed).relativePath).readBytes()
        val pdfSrc = tmp.newFile("Manual.pdf").apply { writeText("%PDF-fake") }
        val pdf = a.library.ingest(IngestRequest.File(Uri.fromFile(pdfSrc).toString(), keepInPlace = false)); a.drain()
        a.library.setLastPage(pdf, 7)
        a.library.setFavorite(video, true)
        val layer = byteArrayOf(0x53, 0x57, 1, 2, 3)
        a.storage.resolve("versions/ink1.ink").apply { parentFile?.mkdirs(); writeBytes(layer) }
        a.db.versions().insertVersion(app.stillwater.versions.FileVersionEntity("ink1", pdf, null, null, null, "PDF_INK", "n", "Phone", 1, "versions/ink1.ink"))

        val zipFile = tmp.newFile("backup.zip")
        val out = ZipBackupTarget("backup.zip", zipFile.outputStream())
        val result = BackupExporter(a.db, a.storage, "1.0", "Phone").export(out, includeFiles = true)
        out.close()
        assertEquals(2, result.filesCopied)

        val b = Lib(tmp.newFolder("b"))
        ZipBackupSource.open(zipFile, tmp.newFolder("staging")).use { target ->
            val plan = RestorePlanner.plan(BackupRestorer.readManifest(target), b.db.localFiles().allIds().toSet(), target::exists, { false }, true)
            assertEquals(2, plan.copies)
            assertEquals(2, BackupRestorer(b.db, b.library, b.storage).restore(target, plan).queued)
            b.drain()
        }
        val restored = b.library.get(video)!!
        assertEquals(IngestStatus.READY, restored.status)
        assertTrue(restored.favorite)
        assertArrayEquals(bytes, b.storage.resolve((restored.location as MediaLocation.Managed).relativePath).readBytes())
        assertEquals(7, b.library.get(pdf)!!.pdf!!.lastPage)
        assertArrayEquals(layer, b.storage.resolve(b.db.versions().versionsOf(pdf).single().payloadPath).readBytes())
        assertEquals("Trips", b.library.folderOverview().first().folders.single { it.id == restored.folderId }.name)
    }

    @Test fun `the exported manifest excludes every AI table`() = runTest {
        val library = Lib(tmp.newFolder("library"))
        try {
            val dao = library.db.ai()
            dao.upsertConnection(AiConnectionEntity("ai-private-connection", "AI", AiProviderType.OPENAI_COMPATIBLE,
                "http://ai-private-endpoint/v1", "ai-private-model", byteArrayOf(19), isDefault = true, createdAt = 1))
            dao.createChat(AiChatEntity("ai-private-chat", "ai-private-title", "ai-private-connection", 1, 1))
            dao.insertMessage(AiMessageEntity("m", "ai-private-chat", AiRole.USER, "ai-private-message", null, 1))
            dao.setApproval(AiApprovalEntity("ai-private-approval", AiTier.ALLOW))
            val backup = tmp.newFolder("backup")
            BackupExporter(library.db, library.storage, "1.0", "Phone").export(FileBackupTarget(backup), includeFiles = true)
            val manifest = File(backup, BackupManifest.FILE_NAME).readText()
            assertFalse(manifest.contains("ai-private-"))
            assertFalse(manifest.contains("encryptedKey"))
        } finally {
            library.db.close()
        }
    }

    @Test fun `pdf round trip keeps kind and last page, and every kind is in the files list`() = runTest {
        val a = Lib(tmp.newFolder("a"))
        val video = a.library.ingest(IngestRequest.Link("https://h/clip.mp4")); a.drain()
        val pdfSrc = tmp.newFile("Manual.pdf").apply { writeText("%PDF-fake") }
        val pdf = a.library.ingest(IngestRequest.File(Uri.fromFile(pdfSrc).toString(), keepInPlace = false)); a.drain()
        assertEquals(FileKind.PDF, a.library.get(pdf)!!.kind)
        a.library.setLastPage(pdf, 7)
        a.library.setFavorite(pdf, true)
        a.library.setRole(listOf(pdf), app.stillwater.core.model.ContentRole.BOOK)
        a.db.versions().link(app.stillwater.versions.FileLinkEntity(video, pdf, "recording_of"))

        val baseLayer = byteArrayOf(0x53, 0x57, 0x4e, 0x4b, 0, 0, 0, 2, 1)
        val childLayer = baseLayer + byteArrayOf(2, 3)
        val baseId = "base-ink"
        val childId = "child-ink"
        for ((id, parent, payload) in listOf(Triple(baseId, null, baseLayer), Triple(childId, baseId, childLayer))) {
            val path = "versions/$id.ink"
            a.storage.resolve(path).apply { parentFile?.mkdirs(); writeBytes(payload) }
            a.db.versions().insertVersion(app.stillwater.versions.FileVersionEntity(
                id, pdf, parent, null, null, "PDF_INK", id, "Phone", 1, path,
            ))
        }

        val backupDir = tmp.newFolder("backup")
        val result = BackupExporter(a.db, a.storage, "1.0", "Phone").export(FileBackupTarget(backupDir), includeFiles = true)
        assertEquals(1, result.videos)
        assertEquals(2, result.filesCopied)
        val manifest = BackupRestorer.readManifest(FileBackupTarget(backupDir))
        assertTrue(manifest.videos.isEmpty())
        val f = manifest.files.single { it.kind == "PDF" }
        assertEquals("VIDEO", manifest.files.single { it.id == video }.kind)
        assertNotNull(manifest.files.single { it.id == video }.durationMs)
        assertEquals(pdf, f.id); assertEquals("PDF", f.kind); assertEquals(7, f.lastPage); assertEquals(12, f.pageCount)
        assertEquals("BOOK", f.role)
        assertEquals(null, manifest.files.single { it.id == video }.role)
        assertTrue(f.file!!.startsWith("files/"))
        assertTrue(File(backupDir, f.file!!).exists())

        val b = Lib(tmp.newFolder("b"))
        val target = FileBackupTarget(backupDir)
        val plan = RestorePlanner.plan(manifest, b.db.localFiles().allIds().toSet(), target::exists, { false }, true)
        assertEquals(2, plan.copies)
        assertEquals(2, BackupRestorer(b.db, b.library, b.storage).restore(target, plan).queued)
        b.drain()
        val restored = b.library.get(pdf)!!
        assertEquals(FileKind.PDF, restored.kind)
        assertEquals(IngestStatus.READY, restored.status)
        assertEquals(7, restored.pdf!!.lastPage)
        assertEquals(12, restored.pdf!!.pageCount)
        assertTrue(restored.favorite)
        assertEquals(app.stillwater.core.model.ContentRole.BOOK, restored.role)
        assertEquals(null, b.library.get(video)!!.role)
        val restoredVersions = b.db.versions().versionsOf(pdf).associateBy { it.id }
        assertEquals(setOf(baseId, childId), restoredVersions.keys)
        assertEquals(baseId, restoredVersions.getValue(childId).parentId)
        org.junit.Assert.assertArrayEquals(childLayer, b.storage.resolve(restoredVersions.getValue(childId).payloadPath).readBytes())
        org.junit.Assert.assertArrayEquals(baseLayer, b.storage.resolve(restoredVersions.getValue(baseId).payloadPath).readBytes())
        assertEquals(FileKind.VIDEO, b.library.get(video)!!.kind)
        assertEquals(listOf(video), b.db.versions().linkedFrom(pdf, "recording_of"))
    }

    @Test fun `an older backup with concerts still reads, and the concerts are left out`() {
        val old = """{"exportedAt": 1, "appVersion": "2.12.1", "device": "Phone", "tags": [{"id": 1, "name": "Live"}],
            "concerts": [{"id": 1, "name": "Winter concert"}], "concertPieces": [{"concertId": 1, "fileId": "f1", "position": 0}]}"""
        val manifest = BackupManifest.json.decodeFromString(BackupManifest.serializer(), old)
        assertEquals(listOf("Live"), manifest.tags.map { it.name })
        assertTrue("no concerts are written back", "concert" !in BackupManifest.json.encodeToString(BackupManifest.serializer(), manifest))
    }

    @Test fun `an older backup with music labels and sheet music restores, labels left out, sheet music as other`() = runTest {
        val a = Lib(tmp.newFolder("a"))
        val pdfSrc = tmp.newFile("Etudes.pdf").apply { writeText("%PDF-fake") }
        val pdf = a.library.ingest(IngestRequest.File(Uri.fromFile(pdfSrc).toString(), keepInPlace = false)); a.drain()
        a.library.setRole(listOf(pdf), app.stillwater.core.model.ContentRole.OTHER)
        val backupDir = tmp.newFolder("backup")
        BackupExporter(a.db, a.storage, "1.0", "Phone").export(FileBackupTarget(backupDir), includeFiles = true)
        // Rewrite the manifest as Stillwater 2.12.1 wrote it: the file marked as sheet music and carrying labels.
        val manifestFile = File(backupDir, BackupManifest.FILE_NAME)
        val written = manifestFile.readText()
        assertFalse("no labels are written", "musicLabels" in written || "musicLinks" in written)
        manifestFile.writeText(
            written.replace("\"role\": \"OTHER\"", "\"role\": \"SHEET_MUSIC\"").trimEnd().removeSuffix("}") +
                """, "musicLabels": [{"id": 1, "kind": "GENRE", "name": "Jazz", "hidden": false}],
                   "musicLinks": [{"fileId": "$pdf", "labelId": 1}]}""",
        )
        assertTrue("SHEET_MUSIC" in manifestFile.readText())

        val target = FileBackupTarget(backupDir)
        val manifest = BackupRestorer.readManifest(target)
        assertEquals("SHEET_MUSIC", manifest.files.single().role)
        val b = Lib(tmp.newFolder("b"))
        val plan = RestorePlanner.plan(manifest, b.db.localFiles().allIds().toSet(), target::exists, { false }, true)
        assertEquals(1, BackupRestorer(b.db, b.library, b.storage).restore(target, plan).queued)
        b.drain()
        assertEquals(app.stillwater.core.model.ContentRole.OTHER, b.library.get(pdf)!!.role)
        assertTrue("labels aren't written back", "musicLabels" !in BackupManifest.json.encodeToString(BackupManifest.serializer(), manifest))
    }

    @Test fun `removed content types restore as other and unknown ones stay unset`() {
        assertEquals(app.stillwater.core.model.ContentRole.OTHER, restoredRole("SHEET_MUSIC"))
        assertEquals(app.stillwater.core.model.ContentRole.OTHER, restoredRole("CONCERT_PROGRAM"))
        assertEquals(app.stillwater.core.model.ContentRole.BOOK, restoredRole("BOOK"))
        assertEquals(null, restoredRole("SOMETHING_NEW"))
    }

    @Test fun `a note's text versions survive a round trip`() = runTest {
        val a = Lib(tmp.newFolder("a"))
        val src = tmp.newFile("Todo.md").apply { writeText("# Todo") }
        val note = a.library.ingest(IngestRequest.File(Uri.fromFile(src).toString(), keepInPlace = false)); a.drain()
        assertEquals(FileKind.MARKDOWN, a.library.get(note)!!.kind)
        val path = "versions/edit.md"
        a.storage.resolve(path).apply { parentFile?.mkdirs(); writeText("# Todo\n- eggs") }
        a.db.versions().insertVersion(app.stillwater.versions.FileVersionEntity(
            "edit", note, null, null, null, "MARKDOWN_TEXT", "Shopping", "Phone", 1, path,
        ))

        val backupDir = tmp.newFolder("backup")
        BackupExporter(a.db, a.storage, "1.0", "Phone").export(FileBackupTarget(backupDir), includeFiles = true)
        val target = FileBackupTarget(backupDir)
        val manifest = BackupRestorer.readManifest(target)
        assertEquals("MARKDOWN", manifest.files.single().kind)
        assertEquals(path, manifest.files.single().versions.single().payload)

        val b = Lib(tmp.newFolder("b"))
        val plan = RestorePlanner.plan(manifest, b.db.localFiles().allIds().toSet(), target::exists, { false }, true)
        BackupRestorer(b.db, b.library, b.storage).restore(target, plan); b.drain()
        assertEquals(FileKind.MARKDOWN, b.library.get(note)!!.kind)
        val restored = b.db.versions().versionsOf(note).single()
        assertEquals(path, restored.payloadPath)
        assertEquals("# Todo\n- eggs", b.storage.resolve(restored.payloadPath).readText())
    }
}
