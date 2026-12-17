package app.stillwater.ui.sandbox

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.workspace.SandboxEntry
import app.stillwater.ai.workspace.SandboxLibraryCopy
import app.stillwater.ai.workspace.SandboxLocks
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxBrowserViewModelTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var db: StillwaterDatabase
    private lateinit var sandboxes: Sandboxes
    private lateinit var folder: File
    private val locks = SandboxLocks()
    private val viewModels = ViewModelStore()
    private var count = 0

    @Before fun setUp() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
        val legacy = context.getSharedPreferences("sandbox-browser-test", Context.MODE_PRIVATE)
        sandboxes = Sandboxes(db.sandboxes(), File(temp.root, "sandboxes"), legacy)
        folder = sandboxes.defaultFolder()
    }

    @After fun tearDown() {
        viewModels.clear()
        db.close()
        Dispatchers.resetMain()
    }

    private fun vm(
        path: String = "", id: String = Sandboxes.DEFAULT_ID, copy: SandboxLibraryCopy? = null,
        activity: app.stillwater.ai.sandbox.SandboxActivityLog? = null,
    ): SandboxBrowserViewModel {
        val factory = viewModelFactory {
            initializer {
                SandboxBrowserViewModel(
                    sandboxes, locks, id, path, contentUri = { "content://test/sandboxes/" + it.relativeTo(folder.parentFile!!).path },
                    copy = copy, activity = activity,
                )
            }
        }
        return ViewModelProvider.create(viewModels, factory)["vm-${count++}", SandboxBrowserViewModel::class]
    }

    private fun file(path: String, text: String = "x") = File(folder, path).apply { parentFile!!.mkdirs(); writeText(text) }

    private suspend fun SandboxBrowserViewModel.ready() =
        withTimeout(10_000) { state.first { it !is SandboxFolderState.Loading } }

    @Test fun `lists one folder, folders first, without hidden names or links`() = runBlocking<Unit> {
        file("notes.md", "hello")
        file("b.csv")
        file("data/inner.json")
        file(".hidden")
        file(".cache/x")
        val outside = temp.newFile("secret.txt").apply { writeText("secret") }
        Files.createSymbolicLink(File(folder, "link.txt").toPath(), outside.toPath())
        Files.createSymbolicLink(File(folder, "linkdir").toPath(), temp.root.toPath())

        val top = vm().ready() as SandboxFolderState.Ready
        assertEquals(listOf("data", "b.csv", "notes.md"), top.entries.map { it.path })
        assertEquals(listOf(true, false, false), top.entries.map { it.folder })
        assertEquals(5L, top.entries.last().size)

        val inner = vm("data").ready() as SandboxFolderState.Ready
        assertEquals(listOf(SandboxEntry("data/inner.json", false, 1)), inner.entries)
    }

    @Test fun `a missing folder, a path that isn't allowed and a deleted sandbox say so`() = runBlocking<Unit> {
        assertTrue(vm("gone").ready() is SandboxFolderState.Missing)
        assertTrue(vm("../escape").ready() is SandboxFolderState.Missing)
        assertTrue(vm(".cache").ready() is SandboxFolderState.Missing)
        val work = sandboxes.create("Work")
        val browser = vm(id = work.id)
        assertTrue(browser.ready() is SandboxFolderState.Ready)
        sandboxes.delete(work.id)
        assertEquals(
            SandboxFolderState.Missing("This sandbox was deleted."),
            withTimeout(10_000) { browser.state.first { it is SandboxFolderState.Missing } },
        )
    }

    @Test fun `refresh picks up the assistant's changes`() = runBlocking<Unit> {
        val browser = vm()
        assertEquals(emptyList<SandboxEntry>(), (browser.ready() as SandboxFolderState.Ready).entries)
        file("report.txt")
        browser.refresh()
        withTimeout(10_000) { browser.state.first { (it as? SandboxFolderState.Ready)?.entries?.size == 1 } }
    }

    @Test fun `delete asks first, waits for the sandbox lock, then deletes a folder and everything in it`() = runBlocking<Unit> {
        file("out/a.txt")
        file("out/deep/b.txt")
        val browser = vm()
        val out = (browser.ready() as SandboxFolderState.Ready).entries.single()

        browser.askDelete(out)
        assertEquals(out, browser.pendingDelete.value)
        browser.cancelDelete()
        assertNull(browser.pendingDelete.value)
        assertTrue(File(folder, "out").exists())

        // The assistant is in the middle of a tool call in this sandbox.
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val assistant = launch(Dispatchers.Default) { locks.withLock(folder) { held.complete(Unit); release.await() } }
        held.await()
        browser.askDelete(out)
        browser.confirmDelete()
        delay(300)
        assertTrue(browser.deleting.value)
        assertTrue(File(folder, "out/deep/b.txt").exists())
        browser.cancelDelete() // ignored while deleting
        assertEquals(out, browser.pendingDelete.value)

        release.complete(Unit)
        assistant.join()
        withTimeout(10_000) { browser.deleting.first { !it } }
        assertFalse(File(folder, "out").exists())
        assertNull(browser.pendingDelete.value)
        assertEquals("Deleted out/.", withTimeout(10_000) { browser.messages.first() })
        withTimeout(10_000) { browser.state.first { (it as? SandboxFolderState.Ready)?.entries?.isEmpty() == true } }
    }

    @Test fun `text files open in the app, others go to Open with as a read-only content URI`() = runBlocking<Unit> {
        file("notes.md")
        file("chart.png")
        val browser = vm()
        val entries = (browser.ready() as SandboxFolderState.Ready).entries.associateBy { it.path }
        assertEquals(SandboxOpen.Text("notes.md"), browser.open(entries.getValue("notes.md")))
        val png = browser.open(entries.getValue("chart.png")) as SandboxOpen.External
        assertEquals("content://test/sandboxes/default/chart.png", png.target.uri)
        assertEquals("image/png", png.target.mimeType)
        assertEquals("chart.png", png.target.title)

        File(folder, "chart.png").delete()
        assertNull(browser.target(entries.getValue("chart.png")))
        assertEquals("chart.png isn't there any more", withTimeout(10_000) { browser.messages.first() })
    }

    @Test fun `copy to library is offered only with a copier and adds the file through the pipeline`() = runBlocking<Unit> {
        assertFalse(vm().canCopyToLibrary)
        val lib = app.stillwater.testing.TestLibrary(temp.newFolder("library"))
        try {
            file("data/table.csv", "a,b")
            val browser = vm("data", copy = SandboxLibraryCopy(lib.library, lib.storage, locks))
            assertTrue(browser.canCopyToLibrary)
            val entry = (browser.ready() as SandboxFolderState.Ready).entries.single()

            // It waits for the assistant's tool call in this sandbox.
            val held = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val assistant = launch(Dispatchers.Default) { locks.withLock(folder) { held.complete(Unit); release.await() } }
            held.await()
            browser.copyToLibrary(entry)
            delay(200)
            assertTrue(lib.db.localFiles().all().isEmpty())
            release.complete(Unit)
            assistant.join()

            assertEquals("Copied table.csv to your library (Unsorted)", withTimeout(10_000) { browser.messages.first() })
            val row = lib.db.localFiles().all().single().file
            assertEquals(null, row.folderId)
            assertEquals("a,b", File(java.net.URI(row.input)).readText())
            assertTrue("the sandbox file stays", File(folder, "data/table.csv").isFile)

            File(folder, "data/table.csv").delete()
            browser.copyToLibrary(entry)
            assertEquals("File not found.", withTimeout(10_000) { browser.messages.first() })
            assertEquals(1, lib.db.localFiles().all().size)
        } finally {
            lib.close()
        }
    }

    @Test fun `deletes and copies by hand are recorded in the sandbox's activity log as you`() = runBlocking<Unit> {
        val log = app.stillwater.ai.sandbox.SandboxActivityLog(db.sandboxActivity(), enabled = { true })
        val lib = app.stillwater.testing.TestLibrary(temp.newFolder("library"))
        try {
            file("a.txt")
            file("b.csv", "1,2")
            val browser = vm(copy = SandboxLibraryCopy(lib.library, lib.storage, locks), activity = log)
            val entries = (browser.ready() as SandboxFolderState.Ready).entries.associateBy { it.path }
            browser.askDelete(entries.getValue("a.txt"))
            browser.confirmDelete()
            assertEquals("Deleted a.txt.", withTimeout(10_000) { browser.messages.first() })
            browser.askDelete(entries.getValue("a.txt"))
            browser.confirmDelete()
            assertEquals("File not found.", withTimeout(10_000) { browser.messages.first() })
            browser.copyToLibrary(entries.getValue("b.csv"))
            withTimeout(10_000) { browser.messages.first() }

            val rows = db.sandboxActivity().all(Sandboxes.DEFAULT_ID).reversed()
            assertEquals(listOf("delete", "delete", "copy_to_library"), rows.map { it.action })
            assertEquals(listOf("a.txt", "a.txt", "b.csv"), rows.map { it.summary })
            assertEquals(
                listOf(
                    app.stillwater.ai.sandbox.ActivityOutcome.DONE, app.stillwater.ai.sandbox.ActivityOutcome.FAILED,
                    app.stillwater.ai.sandbox.ActivityOutcome.DONE,
                ),
                rows.map { it.outcome },
            )
            assertTrue(rows.all { it.actor == app.stillwater.ai.sandbox.ActivityActor.OWNER && it.chatId == null })
        } finally {
            lib.close()
        }
    }

    @Test fun `the text view reads strict UTF-8 and refuses binary files`() {
        val text = temp.newFile("a.txt").apply { writeText("héllo") }
        assertEquals(SandboxTextState.Ready("héllo", false, 6), SandboxText.read(text))
        val nul = temp.newFile("b.txt").apply { writeBytes(byteArrayOf(65, 0, 66)) }
        assertEquals(SandboxTextState.NotText, SandboxText.read(nul))
        val latin1 = temp.newFile("c.txt").apply { writeBytes(byteArrayOf(0x68, 0xE9.toByte(), 0x6C)) }
        assertEquals(SandboxTextState.NotText, SandboxText.read(latin1))
        // Cut inside "é" (2 bytes): the partial character is dropped, not reported as invalid.
        val long = temp.newFile("d.txt").apply { writeText("aé" + "b".repeat(10)) }
        val cut = SandboxText.read(long, limit = 2) as SandboxTextState.Ready
        assertEquals("a", cut.text)
        assertTrue(cut.truncated)
    }
}

