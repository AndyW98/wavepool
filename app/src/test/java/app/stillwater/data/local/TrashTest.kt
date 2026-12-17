package app.stillwater.data.local

import androidx.test.core.app.ApplicationProvider
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.ingest.IngestRequest
import app.stillwater.peer.server.LocalServedLibrary
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Trash (#18): trashed files are hidden everywhere but kept until restored, deleted for good or purged. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashTest {
    @get:Rule val temp = TemporaryFolder()

    private fun withLibrary(block: suspend (TestLibrary) -> Unit) = runBlocking<Unit> {
        val fixture = TestLibrary(temp.newFolder())
        try { block(fixture) } finally { fixture.close() }
    }

    private suspend fun TestLibrary.file(title: String, folderId: Long? = null): String =
        add(IngestRequest.Link("https://example.com/${title.lowercase().replace(' ', '-')}.mp4", folderId = folderId, title = title))


    @Test fun `a trashed file is hidden from lists, search, counts, tags and peers`() = withLibrary { lib ->
        val folder = lib.library.createFolder("Work")
        val kept = lib.file("Kept", folder)
        val gone = lib.file("Gone talk", folder)
        val loose = lib.file("Gone loose")
        for (id in listOf(kept, gone, loose)) {
            lib.library.setFavorite(id, true)
            lib.library.addTag(listOf(id), "Todo")
        }
        val tag = lib.library.tags().first().single().id
        assertTrue(lib.library.moveToTrash(gone, now = 1_000))
        assertTrue(lib.library.moveToTrash(loose, now = 2_000))

        val l = lib.library
        assertEquals(listOf(kept), l.videos(FolderFilter.All).first().map { it.id })
        assertEquals(emptyList<String>(), l.videos(FolderFilter.All, "Gone").first().map { it.id })
        assertEquals(listOf(kept), l.videos(FolderFilter.InFolder(folder)).first().map { it.id })
        assertEquals(emptyList<String>(), l.videos(FolderFilter.Unsorted).first().map { it.id })
        assertEquals(listOf(kept), l.videos(FolderFilter.Favorites).first().map { it.id })
        assertEquals(listOf(kept), l.videos(FolderFilter.Tagged(tag)).first().map { it.id })
        assertEquals(FolderOverview(1, 0, listOf(FolderSummary(folder, "Work", 1))), l.folderOverview().first())
        assertEquals(1, l.tags().first().single().videoCount)
        assertEquals(listOf(kept), l.allReady().map { it.id })
        assertNull(l.get(gone))
        assertNull(l.video(gone).first())
        assertNull(l.findByUrl("https://example.com/gone-talk.mp4"))
        assertNotNull(l.findByUrl("https://example.com/kept.mp4"))
        assertEquals(listOf(loose, gone), l.trash().first().map { it.id })
        assertNotNull(l.trashed(gone).first())

        val served = LocalServedLibrary(l, ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, "me")
        assertEquals(listOf(kept), served.snapshot().files.map { it.id })
        assertNull(served.openFile(gone))
        assertNotNull(served.openFile(kept))
    }

    @Test fun `restoring puts a file back where it was, with its tags`() = withLibrary { lib ->
        val folder = lib.library.createFolder("Work")
        val id = lib.file("Talk", folder)
        lib.library.addTag(listOf(id), "Todo")
        lib.library.moveToTrash(id)
        assertFalse(lib.library.moveToTrash(id))
        assertTrue(lib.library.restoreFromTrash(id))
        assertFalse(lib.library.restoreFromTrash(id))
        assertEquals(folder, lib.library.get(id)!!.folderId)
        assertEquals(listOf("Todo"), lib.library.tagsFor(id).first())
        assertEquals(listOf(id), lib.library.videos(FolderFilter.InFolder(folder)).first().map { it.id })
        assertTrue(lib.library.trash().first().isEmpty())
    }

    @Test fun `a trashed file whose folder is deleted comes back in Unsorted`() = withLibrary { lib ->
        val folder = lib.library.createFolder("Work")
        val id = lib.file("Talk", folder)
        lib.library.moveToTrash(id)
        lib.library.deleteFolder(folder)
        lib.library.restoreFromTrash(id)
        val file = lib.library.get(id)!!
        assertNull(file.folderId)
        assertTrue(lib.storage.resolve((file.location as MediaLocation.Managed).relativePath).exists())
    }

    @Test fun `files are purged after the trash days, and their bytes deleted`() = withLibrary { lib ->
        val day = 24L * 60 * 60 * 1000
        val old = lib.file("Old")
        val recent = lib.file("Recent")
        val oldBytes = lib.storage.resolve((lib.library.get(old)!!.location as MediaLocation.Managed).relativePath)
        lib.library.moveToTrash(old, now = 0)
        lib.library.moveToTrash(recent, now = 10 * day)
        assertTrue(oldBytes.exists())
        assertEquals(1, lib.library.purgeTrash(now = (LocalLibrary.TRASH_DAYS + 1) * day))
        assertNull(lib.db.localFiles().get(old))
        assertFalse(oldBytes.exists())
        assertEquals(listOf(recent), lib.library.trash().first().map { it.id })
    }

    @Test fun `delete forever and empty trash only touch trashed files`() = withLibrary { lib ->
        val a = lib.file("A")
        val b = lib.file("B")
        val c = lib.file("C")
        lib.library.deleteFromTrash(a)
        assertNotNull(lib.library.get(a))
        lib.library.moveToTrash(a)
        lib.library.moveToTrash(b)
        lib.library.deleteFromTrash(a)
        assertNull(lib.db.localFiles().get(a))
        lib.library.moveToTrash(a)
        assertEquals(1, lib.library.emptyTrash())
        assertNull(lib.db.localFiles().get(b))
        assertEquals(listOf(c), lib.library.videos(FolderFilter.All).first().map { it.id })
    }

    @Test fun `trashing an unfinished download pauses it and hides it from the queue`() = withLibrary { lib ->
        val id = lib.library.ingest(IngestRequest.Link("https://example.com/slow.mp4"))
        assertEquals(listOf(id), lib.library.downloads().first().map { it.id })
        lib.library.moveToTrash(id)
        assertEquals(IngestStatus.PAUSED, lib.db.localFiles().get(id)!!.file.status)
        assertTrue(lib.library.downloads().first().isEmpty())
        lib.library.restoreFromTrash(id)
        assertEquals(listOf(IngestStatus.PAUSED), lib.library.downloads().first().map { it.status })
    }

    @Test fun `the Trash isn't backed up`() = withLibrary { lib ->
        val kept = lib.file("Kept")
        lib.library.moveToTrash(lib.file("Gone"))
        val dir = temp.newFolder("backup")
        val result = app.stillwater.backup.BackupExporter(lib.db, lib.storage, "1.0", "Phone")
            .export(app.stillwater.backup.FileBackupTarget(dir), includeFiles = true)
        assertEquals(1, result.videos)
        assertEquals(1, result.filesCopied)
        val manifest = app.stillwater.backup.BackupRestorer.readManifest(app.stillwater.backup.FileBackupTarget(dir))
        assertEquals(listOf(kept), manifest.files.map { it.id })
    }
}
