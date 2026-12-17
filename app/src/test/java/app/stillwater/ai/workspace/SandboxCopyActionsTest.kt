package app.stillwater.ai.workspace

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.SandboxCall
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.core.model.IngestStatus
import app.stillwater.ingest.IngestRequest
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The assistant's copy tools (#19), run in a chat's sandbox the way `AiAgent` runs them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxCopyActionsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun withTools(block: suspend (TestLibrary, File, Map<String, AiAction>) -> Unit) = runBlocking<Unit> {
        val lib = TestLibrary(temp.newFolder())
        val sandbox = temp.newFolder("sandbox")
        try {
            val tools = SandboxCopyActions(lib.library, SandboxLibraryCopy(lib.library, lib.storage, SandboxLocks())).actions
            block(lib, sandbox, tools.associateBy { it.id })
        } finally {
            lib.close()
        }
    }

    private suspend fun AiAction.runIn(sandbox: File?, args: String) =
        withContext(SandboxCall({ sandbox }, { SandboxSettings.ALL_ON }) { _, _ -> false }) { run(args) }

    @Test fun `there are two copy tools and both ask by default`() = withTools { _, _, tools ->
        assertEquals(SandboxCopyActions.IDS, tools.keys.toList())
        for (tool in tools.values) {
            assertFalse(tool.id, tool.readOnly)
            assertEquals(tool.id, AiTier.ASK, AiApprovals.defaultTier(tool))
        }
    }

    @Test fun `copy_sandbox_file_to_library adds the chat sandbox's file to the library`() = withTools { lib, sandbox, tools ->
        File(sandbox, "out").mkdirs()
        File(sandbox, "out/summary.txt").writeText("Summary")
        val out = tools.getValue("copy_sandbox_file_to_library").runIn(sandbox, """{"path":"out/summary.txt","folder":"Reports"}""")
        val row = lib.db.localFiles().all().single().file
        val folder = lib.library.folderOverview().first().folders.single()
        assertEquals("Reports", folder.name)
        assertEquals(folder.id, row.folderId)
        assertEquals(
            "Copied out/summary.txt into the library (ID ${row.id}) in the new folder \"Reports\". It is being added now.",
            out,
        )
        lib.pipeline.process(row.id)
        assertEquals(IngestStatus.READY, lib.db.localFiles().get(row.id)!!.file.status)
        assertTrue(File(sandbox, "out/summary.txt").isFile)
    }

    @Test fun `copy_sandbox_file_to_library refuses a missing file without making the folder`() = withTools { lib, sandbox, tools ->
        val out = tools.getValue("copy_sandbox_file_to_library").runIn(sandbox, """{"path":"nope.txt","folder":"Reports"}""")
        assertEquals("File not found. Nothing was copied.", out)
        assertTrue(lib.library.folderOverview().first().folders.isEmpty())
        assertTrue(lib.db.localFiles().all().isEmpty())
    }

    @Test fun `copy_library_file_to_sandbox copies into the chat's sandbox`() = withTools { lib, sandbox, tools ->
        val id = lib.add(IngestRequest.Link("https://example.com/paper.pdf", title = "Paper"))
        val tool = tools.getValue("copy_library_file_to_sandbox")
        assertEquals("Copied \"Paper\" to the sandbox as in/Paper.pdf.", tool.runIn(sandbox, """{"file_id":"$id","folder":"in"}"""))
        assertEquals("Copied \"Paper\" to the sandbox as in/Paper (2).pdf.", tool.runIn(sandbox, """{"file_id":"$id","folder":"in"}"""))
        assertArrayEquals(File(sandbox, "in/Paper.pdf").readBytes(), File(sandbox, "in/Paper (2).pdf").readBytes())
        assertEquals(
            "No file with that ID in this device's library. Use search_library to find one. Nothing was copied.",
            tool.runIn(sandbox, """{"file_id":"remote-1"}"""),
        )
    }

    @Test fun `without a sandbox nothing is copied`() = withTools { lib, _, tools ->
        val id = lib.add(IngestRequest.Link("https://example.com/v.mp4", title = "V"))
        assertEquals("This chat has no sandbox.", tools.getValue("copy_library_file_to_sandbox").runIn(null, """{"file_id":"$id"}"""))
        assertEquals("This chat has no sandbox.", tools.getValue("copy_sandbox_file_to_library").runIn(null, """{"path":"a.txt"}"""))
    }
}
