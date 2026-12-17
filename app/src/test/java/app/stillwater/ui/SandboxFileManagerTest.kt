package app.stillwater.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.data.local.FolderFilter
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The file manager's Sandboxes section (#17): an AI entry point, and never part of the library. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxFileManagerTest {
    private val c get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container
    private lateinit var vm: AppViewModel
    private val viewModels = ViewModelStore()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AppViewModel(c) } })[AppViewModel::class]
    }

    @After fun tearDown() {
        c.aiSettings.setEnabled(false)
        viewModels.clear()
        Dispatchers.resetMain()
    }

    private fun <T> await(block: suspend () -> T) = runBlocking { withTimeout(10_000) { block() } }

    @Test fun `sandboxes are listed only while AI is on, Default first`() {
        assertEquals(emptyList<Any>(), vm.sandboxes.value)
        c.aiSettings.setEnabled(true)
        await { vm.sandboxes.first { it.isNotEmpty() } }
        await { c.sandboxes.create("Work") }
        assertEquals(listOf("Default", "Work"), await { vm.sandboxes.first { it.size == 2 } }.map { it.name })
        c.aiSettings.setEnabled(false)
        await { vm.sandboxes.first { it.isEmpty() } }
    }

    @Test fun `turning AI off closes sandbox screens`() {
        c.aiSettings.setEnabled(true)
        vm.open(Screen.Sandbox(Sandboxes.DEFAULT_ID))
        vm.open(Screen.Sandbox(Sandboxes.DEFAULT_ID, "data"))
        vm.open(Screen.SandboxFile(Sandboxes.DEFAULT_ID, "data/notes.md"))
        assertEquals(Screen.SandboxFile(Sandboxes.DEFAULT_ID, "data/notes.md"), vm.screen.value)
        c.aiSettings.setEnabled(false)
        await { vm.screen.first { it == Screen.Library } }
        assertTrue(!vm.back())
    }

    @Test fun `sandbox files never appear in library lists or search`() {
        c.aiSettings.setEnabled(true)
        val folder = await { c.sandboxes.defaultFolder() }
        File(folder, "quarterly-report.pdf").writeBytes(ByteArray(64))
        File(folder, "drafts").mkdirs()
        File(folder, "drafts/quarterly-notes.md").writeText("# Quarterly")
        await { vm.sandboxes.first { it.isNotEmpty() } }

        val local = checkNotNull(c.sources.source(SourceId.ThisDevice))
        assertEquals(emptyList<Any>(), await { local.files(FolderFilter.All, "").first() })
        assertEquals(emptyList<Any>(), await { local.files(FolderFilter.All, "quarterly").first() })
        assertEquals(emptyList<Any>(), await { c.localLibrary.videos(FolderFilter.Unsorted, "").first() })
        assertEquals(emptyList<Any>(), await { c.localLibrary.allReady() })
        assertEquals(0, await { c.localLibrary.folderOverview().first() }.total)
    }

    @Test fun `copy to sandbox puts the selected files into the sandbox's folder, only while AI is on`() {
        val id = "lecture1"
        File(c.storage.root, "library/unsorted/lecture1.txt").apply { parentFile!!.mkdirs(); writeText("notes") }
        await {
            c.db.localFiles().insert(
                app.stillwater.data.db.LocalFileEntity(
                    id = id, title = "lecture", titleIsExplicit = false,
                    origin = app.stillwater.core.model.Origin.LOCAL_FILE,
                    storageMode = app.stillwater.core.model.StorageMode.MANAGED,
                    input = "content://x/1", sourceUrl = null, location = "library/unsorted/lecture1.txt", folderId = null,
                    sizeBytes = 5, mimeType = "text/plain", thumbnailPath = null, addedAt = 1,
                    status = app.stillwater.core.model.IngestStatus.READY, progress = null, error = null,
                    kind = app.stillwater.core.model.FileKind.OTHER,
                ),
            )
        }
        val folder = await { c.sandboxes.defaultFolder() }

        // AI off: nothing happens.
        vm.toggleSelect(id)
        vm.copySelectedToSandbox(Sandboxes.DEFAULT_ID)
        Thread.sleep(200)
        assertTrue(folder.listFiles().orEmpty().none { it.isFile })

        c.aiSettings.setEnabled(true)
        vm.copySelectedToSandbox(Sandboxes.DEFAULT_ID)
        assertEquals("Copied 1 file to Default", await { vm.messages.first() })
        assertEquals("notes", File(folder, "lecture.txt").readText())
        assertTrue(vm.selection.value.isEmpty())

        // Again: a second copy, never replacing the first.
        vm.toggleSelect(id)
        vm.copySelectedToSandbox(Sandboxes.DEFAULT_ID)
        assertEquals("Copied 1 file to Default", await { vm.messages.first() })
        assertEquals("notes", File(folder, "lecture (2).txt").readText())

        // A file in the Trash can't be copied.
        await { c.localLibrary.moveToTrash(id) }
        vm.toggleSelect(id)
        vm.copySelectedToSandbox(Sandboxes.DEFAULT_ID)
        assertEquals(app.stillwater.ai.workspace.SandboxLibraryCopy.NO_FILE, await { vm.messages.first() })
    }
}
