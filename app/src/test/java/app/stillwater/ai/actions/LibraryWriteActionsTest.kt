package app.stillwater.ai.actions

import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.data.AiTier
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.PeerEntity
import app.stillwater.data.db.RemoteFileEntity
import app.stillwater.data.local.FolderFilter
import app.stillwater.ingest.IngestRequest
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.URI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryWriteActionsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun withLibrary(block: suspend (TestLibrary, Map<String, AiAction>) -> Unit) = runBlocking<Unit> {
        val fixture = TestLibrary(temp.newFolder())
        try { block(fixture, LibraryWriteActions(fixture.library).actions.associateBy { it.id }) } finally { fixture.close() }
    }

    private suspend fun TestLibrary.video(title: String = "Clip"): String =
        add(IngestRequest.Link("https://example.com/${title.lowercase()}.mp4", title = title))

    @Test fun `there is one tool per write and each asks by default`() = withLibrary { _, tools ->
        assertEquals(LibraryWriteActions.IDS, tools.keys.toList())
        for (tool in tools.values) {
            assertFalse(tool.id, tool.readOnly)
            assertEquals(tool.id, AiTier.ASK, AiApprovals.defaultTier(tool))
        }
    }

    @Test fun `create_library_note adds a Markdown note through the ingest pipeline`() = withLibrary { lib, tools ->
        val out = tools.getValue("create_library_note").run("""{"title":" Plan ","text":"# Plan\n\n- one"}""")
        val row = lib.db.localFiles().all().single().file
        assertTrue(out, out.contains("Created the note \"Plan\" (ID ${row.id}) in Unsorted"))
        assertEquals("Plan", row.title)
        assertEquals(FileKind.MARKDOWN, row.kind)
        assertEquals(Origin.LOCAL_FILE, row.origin)
        assertEquals(StorageMode.MANAGED, row.storageMode)
        assertEquals(IngestStatus.PENDING, row.status)
        assertNull(row.folderId)
        // Staged as a .md file holding the text, for the ingest job to copy in.
        val staged = File(URI(row.input))
        assertTrue(staged.name.endsWith(".md"))
        assertEquals("# Plan\n\n- one", staged.readText())
        lib.pipeline.process(row.id)
        assertEquals(IngestStatus.READY, lib.db.localFiles().get(row.id)!!.file.status)
    }

    @Test fun `create_library_note puts the note in a folder, creating it when needed`() = withLibrary { lib, tools ->
        val existing = lib.library.createFolder("Work")
        tools.getValue("create_library_note").run("""{"title":"A","text":"a","folder":"work"}""")
        val out = tools.getValue("create_library_note").run("""{"title":"B","text":"b","folder":"Ideas"}""")
        assertTrue(out, out.contains("the new folder \"Ideas\""))
        val folders = lib.library.folderOverview().first().folders.associate { it.name to it.id }
        val byTitle = lib.db.localFiles().all().associate { it.file.title to it.file.folderId }
        assertEquals(existing, byTitle["A"])
        assertEquals(folders["Ideas"], byTitle["B"])
    }

    @Test fun `create_library_note refuses an empty title`() = withLibrary { lib, tools ->
        val out = tools.getValue("create_library_note").run("""{"title":"  ","text":"a"}""")
        assertTrue(out, out.contains("needs a title"))
        assertTrue(lib.db.localFiles().all().isEmpty())
    }

    @Test fun `rename_library_file renames a local file`() = withLibrary { lib, tools ->
        val id = lib.video("Old")
        val out = tools.getValue("rename_library_file").run("""{"file_id":"$id","title":"New"}""")
        assertEquals("Renamed \"Old\" to \"New\".", out)
        assertEquals("New", lib.library.get(id)!!.title)
        assertTrue(tools.getValue("rename_library_file").run("""{"file_id":"$id","title":" "}""").contains("empty"))
        assertEquals("New", lib.library.get(id)!!.title)
    }

    @Test fun `move_library_file moves to an existing or new folder and back to Unsorted`() = withLibrary { lib, tools ->
        val id = lib.video()
        val work = lib.library.createFolder("Work")
        val move = tools.getValue("move_library_file")
        assertEquals("Moved \"Clip\" to the folder \"Work\".", move.run("""{"file_id":"$id","folder":"WORK"}"""))
        assertEquals(work, lib.library.get(id)!!.folderId)
        assertEquals("\"Clip\" is already in the folder \"Work\".", move.run("""{"file_id":"$id","folder":"Work"}"""))
        assertEquals("Moved \"Clip\" to the new folder \"Later\".", move.run("""{"file_id":"$id","folder":"Later"}"""))
        val later = lib.library.folderOverview().first().folders.single { it.name == "Later" }.id
        assertEquals(later, lib.library.get(id)!!.folderId)
        // The managed file follows its folder.
        assertTrue(lib.storage.resolve((lib.library.get(id)!!.location as app.stillwater.core.model.MediaLocation.Managed).relativePath).exists())
        assertEquals("Moved \"Clip\" to Unsorted.", move.run("""{"file_id":"$id","folder":"Unsorted"}"""))
        assertNull(lib.library.get(id)!!.folderId)
    }

    @Test fun `tag_library_file adds and removes tags`() = withLibrary { lib, tools ->
        val id = lib.video()
        val tag = tools.getValue("tag_library_file")
        assertEquals("\"Clip\" now has the tags Draft, Todo.", tag.run("""{"file_id":"$id","add":["Todo","Draft"]}"""))
        assertEquals("\"Clip\" now has the tags Done, Draft.", tag.run("""{"file_id":"$id","add":["Done"],"remove":["todo","missing"]}"""))
        assertEquals(listOf("Done", "Draft"), lib.library.tagsFor(id).first())
        assertTrue(tag.run("""{"file_id":"$id"}""").contains("at least one tag"))
    }

    @Test fun `trash_library_file moves a file to the Trash, which the owner can restore`() = withLibrary { lib, tools ->
        val id = lib.video()
        val out = tools.getValue("trash_library_file").run("""{"file_id":"$id"}""")
        assertTrue(out, out.startsWith("Moved \"Clip\" to the Trash"))
        assertNull(lib.library.get(id))
        assertEquals(listOf(id), lib.library.trash().first().map { it.id })
        assertTrue(lib.library.restoreFromTrash(id))
        assertEquals("Clip", lib.library.get(id)!!.title)
    }

    @Test fun `the tools refuse unknown, trashed and peer files`() = withLibrary { lib, tools ->
        val trashed = lib.video("Gone")
        lib.library.moveToTrash(trashed)
        lib.db.peers().upsert(PeerEntity("peer", "Tablet", 0))
        lib.db.remote().insertFiles(listOf(RemoteFileEntity("peer", "remote-1", "Theirs", null, 1, "video/mp4", 0, false, 0)))
        val calls = mapOf(
            "rename_library_file" to """{"file_id":"%s","title":"X"}""",
            "move_library_file" to """{"file_id":"%s","folder":"X"}""",
            "tag_library_file" to """{"file_id":"%s","add":["X"]}""",
            "trash_library_file" to """{"file_id":"%s"}""",
        )
        for ((tool, args) in calls) for (id in listOf("nope", trashed, "remote-1", "")) {
            val out = tools.getValue(tool).run(args.format(id))
            assertTrue("$tool $id: $out", out.startsWith("No file with that ID in this device's library"))
        }
        assertEquals("Gone", lib.db.localFiles().get(trashed)!!.file.title)
        assertTrue(lib.library.tags().first().isEmpty())
        assertTrue(lib.library.folderOverview().first().folders.isEmpty())
        assertTrue(lib.library.videos(FolderFilter.All).first().isEmpty())
    }
}
