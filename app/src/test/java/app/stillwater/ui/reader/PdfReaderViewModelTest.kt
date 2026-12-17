package app.stillwater.ui.reader

import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.stillwater.ingest.PdfDoc
import app.stillwater.ingest.PdfPages
import app.stillwater.source.OpenTarget
import app.stillwater.versions.InkPageRenderer
import app.stillwater.versions.InkLayer
import app.stillwater.versions.InkStore
import app.stillwater.versions.StrokeRef
import app.stillwater.versions.VersionNode
import app.stillwater.versions.VersionRef
import app.stillwater.versions.Versions
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileNotFoundException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfReaderViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** A [pages]-page PDF (or a failure); records renders and whether it was closed. */
    private class FakePages(
        private val pages: Int,
        private val fail: Exception? = null,
        /** The text layer by page; null means this "device" can't read text layers. */
        private val texts: List<String>? = null,
    ) : PdfPages {
        val rendered = mutableListOf<Pair<Int, Int>>()
        val bitmaps = mutableListOf<Bitmap>()
        var opened = 0
        var closes = 0
        val closed get() = closes > 0
        /** Runs inside open(), after the document is opened (on the IO side). */
        var onOpen: () -> Unit = {}
        /** Runs inside renderPage(), before it returns. */
        var onRender: () -> Unit = {}
        override fun open(fd: ParcelFileDescriptor): PdfDoc {
            opened++
            fail?.let { fd.close(); throw it }
            return object : PdfDoc {
                override val pageCount = pages
                override fun renderPage(index: Int, maxEdge: Int): Bitmap {
                    rendered += index to maxEdge
                    onRender()
                    return Bitmap.createBitmap(maxEdge * 3 / 4, maxEdge, Bitmap.Config.ARGB_8888).also { bitmaps += it }
                }
                override fun pageText(index: Int): String? = texts?.get(index)
                override fun close() { closes++; fd.close() }
            }.also { onOpen() }
        }
    }

    private fun target(lastPage: Int = 2, isRemote: Boolean = false): OpenTarget.Pdf {
        val f = tmp.newFile("doc.pdf").apply { writeBytes("%PDF-1.4 fake".toByteArray()) }
        return OpenTarget.Pdf(Uri.fromFile(f).toString(), "Doc", lastPage, isRemote)
    }

    private fun TestScope.vm(pages: PdfPages, target: OpenTarget.Pdf = target(), saved: MutableList<Int> = mutableListOf()) =
        PdfReaderViewModel<String>(target, pages, onPage = { saved += it }, io = dispatcher, saveScope = CoroutineScope(dispatcher))

    /** Stands in for [app.stillwater.source.PeerViewCache]: records fetches and releases. */
    private inner class FakeCopies(private val fail: Exception? = null) {
        val fetched = mutableListOf<Pair<String, String>>()
        val released = mutableListOf<String>()
        var beforeReturn: () -> Unit = {}
        suspend fun fetch(url: String, id: String, onProgress: (Float?) -> Unit): java.io.File {
            fetched += url to id
            onProgress(0.5f)
            kotlinx.coroutines.delay(100)
            fail?.let { throw it }
            beforeReturn()
            return tmp.newFile("$id.pdf").apply { writeBytes("%PDF-1.4 copy".toByteArray()) }
        }
        fun release(id: String) { released += id }
    }

    private fun TestScope.remoteVm(pages: PdfPages, copies: FakeCopies, lastPage: Int = 1): PdfReaderViewModel<String> {
        var n = 0
        return PdfReaderViewModel<String>(
            OpenTarget.Pdf("http://10.0.0.2:8765/api/v1/files/p1/stream", "Score", lastPage, isRemote = true),
            pages, onPage = {}, io = dispatcher, saveScope = CoroutineScope(dispatcher),
            fetchCopy = copies::fetch, releaseCopy = copies::release, newCopyId = { "copy${++n}" },
        )
    }

    @Test fun `concert mode starts off and toggles`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions(emptyList()))
        advanceUntilIdle()
        assertEquals(false, vm.concertMode.value)
        vm.enterConcertMode()
        assertEquals(true, vm.concertMode.value)
        vm.exitConcertMode()
        assertEquals(false, vm.concertMode.value)
        vm.close()
    }

    @Test fun `leaving the reader ends concert mode so reopening the file is not full screen`() = runTest(dispatcher) {
        val vm = vm(FakePages(5))
        advanceUntilIdle()
        vm.enterConcertMode()
        vm.showConcertControls()
        vm.close()
        assertEquals(false, vm.concertMode.value)
        assertEquals(false, vm.concertControlsShown.value)
    }

    @Test fun `back closes summoned controls, then leaves concert mode, then is not handled`() = runTest(dispatcher) {
        val vm = vm(FakePages(5))
        advanceUntilIdle()
        assertEquals(false, vm.backInConcertMode())
        vm.enterConcertMode()
        vm.showConcertControls()
        assertEquals(true, vm.concertControlsShown.value)
        assertEquals(true, vm.backInConcertMode())
        assertEquals(true, vm.concertMode.value)
        assertEquals(false, vm.concertControlsShown.value)
        assertEquals(true, vm.backInConcertMode())
        assertEquals(false, vm.concertMode.value)
        assertEquals(false, vm.backInConcertMode())
    }

    @Test fun `controls can only be summoned in concert mode`() = runTest(dispatcher) {
        val vm = vm(FakePages(5))
        advanceUntilIdle()
        vm.showConcertControls()
        assertEquals(false, vm.concertControlsShown.value)
        vm.enterConcertMode()
        vm.showConcertControls()
        vm.exitConcertMode()
        assertEquals(false, vm.concertControlsShown.value)
    }

    @Test fun `drawing and erasing do nothing in concert mode`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions(emptyList()))
        advanceUntilIdle()
        vm.addStroke(0, "kept")
        vm.enterConcertMode()
        vm.addStroke(0, "ignored")
        vm.erase(0) { true }
        assertEquals(listOf("kept"), vm.draft.value.strokes[0])
        vm.exitConcertMode()
        vm.addStroke(0, "again")
        assertEquals(listOf("kept", "again"), vm.draft.value.strokes[0])
        vm.close()
    }

    @Test fun `concert mode starts at page one and leaving it goes back to the practice page`() = runTest(dispatcher) {
        val vm = vm(FakePages(5))
        advanceUntilIdle()
        vm.onPageVisible(3)
        val jumps = vm.pageJumps.value
        vm.enterConcertMode()
        assertEquals(ReaderState.Ready(5, 0), vm.state.value)
        assertTrue("the pages are laid out again at page one", vm.pageJumps.value > jumps)
        vm.onPageVisible(1)
        vm.exitConcertMode()
        assertEquals(ReaderState.Ready(5, 3), vm.state.value)
    }

    @Test fun `concert page turns never overwrite the saved practice position`() = runTest(dispatcher) {
        val saved = mutableListOf<Int>()
        val vm = vm(FakePages(8), target(lastPage = 4), saved = saved)
        advanceUntilIdle()
        assertEquals(ReaderState.Ready(8, 4), vm.state.value)
        vm.enterConcertMode()
        vm.onPageVisible(1)
        vm.onPageVisible(6)
        advanceTimeBy(PdfReaderViewModel.SAVE_DEBOUNCE_MS * 3)
        runCurrent()
        assertEquals("nothing saved while performing", emptyList<Int>(), saved)
        vm.close() // leaving the reader from Concert Mode
        advanceUntilIdle()
        assertEquals("the practice page was already saved: nothing to write", emptyList<Int>(), saved)
    }

    @Test fun `a practice page not yet saved when the concert starts is the one saved`() = runTest(dispatcher) {
        val saved = mutableListOf<Int>()
        val vm = vm(FakePages(8), target(lastPage = 0), saved = saved)
        advanceUntilIdle()
        vm.onPageVisible(5) // practice; the debounced save hasn't run yet
        vm.enterConcertMode()
        vm.onPageVisible(7)
        advanceUntilIdle()
        vm.close()
        advanceUntilIdle()
        assertEquals(listOf(5), saved.distinct())
    }

    @Test fun `concert mode asked for before the score opens starts it at page one`() = runTest(dispatcher) {
        val saved = mutableListOf<Int>()
        val vm = vm(FakePages(6), target(lastPage = 3), saved = saved)
        vm.enterConcertMode() // a concert's next piece: Concert Mode from the start
        advanceUntilIdle()
        assertEquals(ReaderState.Ready(6, 0), vm.state.value)
        vm.exitConcertMode()
        assertEquals(ReaderState.Ready(6, 3), vm.state.value)
        vm.close()
        advanceUntilIdle()
        assertEquals(emptyList<Int>(), saved)
    }

    @Test fun `concert mode from page one keeps the layout`() = runTest(dispatcher) {
        val vm = vm(FakePages(4), target(lastPage = 0))
        advanceUntilIdle()
        val jumps = vm.pageJumps.value
        vm.enterConcertMode()
        vm.exitConcertMode()
        assertEquals(jumps, vm.pageJumps.value)
        assertEquals(ReaderState.Ready(4, 0), vm.state.value)
    }

    @Test fun `opens at the saved page`() = runTest(dispatcher) {
        val vm = vm(FakePages(5))
        assertEquals(ReaderState.Loading(), vm.state.value)
        advanceUntilIdle()
        assertEquals(ReaderState.Ready(pageCount = 5, currentPage = 2), vm.state.value)
    }

    @Test fun `the visible page is saved once, a second after it settles`() = runTest(dispatcher) {
        val saved = mutableListOf<Int>()
        val vm = vm(FakePages(5), saved = saved)
        advanceUntilIdle()
        vm.onPageVisible(3)
        vm.onPageVisible(4)
        assertEquals(ReaderState.Ready(5, 4), vm.state.value)
        advanceTimeBy(999); runCurrent()
        assertEquals(emptyList<Int>(), saved)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(4), saved)
        advanceUntilIdle()
        assertEquals(listOf(4), saved)
    }

    @Test fun `closing saves a pending page and closes the document`() = runTest(dispatcher) {
        val saved = mutableListOf<Int>()
        val pages = FakePages(5)
        val vm = vm(pages, saved = saved)
        advanceUntilIdle()
        vm.onPageVisible(1)
        vm.close()
        advanceUntilIdle()
        assertEquals(listOf(1), saved)
        assertTrue(pages.closed)
    }

    @Test fun `a missing file is reported and can't be retried`() = runTest(dispatcher) {
        val vm = vm(FakePages(5, fail = FileNotFoundException("gone")))
        advanceUntilIdle()
        assertEquals(ReaderState.Error("This file is missing", canRetry = false), vm.state.value)
    }

    @Test fun `a file that vanished from disk is reported as missing`() = runTest(dispatcher) {
        val t = target()
        java.io.File(Uri.parse(t.uri).path!!).delete()
        val vm = vm(FakePages(5), target = t)
        advanceUntilIdle()
        assertEquals(ReaderState.Error("This file is missing", canRetry = false), vm.state.value)
    }

    @Test fun `other failures can be retried`() = runTest(dispatcher) {
        val pages = FakePages(5, fail = SecurityException("no"))
        val vm = vm(pages)
        advanceUntilIdle()
        assertEquals(ReaderState.Error("Couldn't open this PDF", canRetry = true), vm.state.value)
        vm.retry()
        advanceUntilIdle()
        assertEquals(2, pages.opened)
    }

    @Test fun `a peer PDF is read from a temporary copy that goes when the reader closes`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val copies = FakeCopies()
        val vm = remoteVm(pages, copies)
        runCurrent()
        assertEquals(ReaderState.Loading(0.5f), vm.state.value)
        advanceUntilIdle()
        assertEquals(listOf("http://10.0.0.2:8765/api/v1/files/p1/stream" to "copy1"), copies.fetched)
        assertEquals(ReaderState.Ready(5, 1), vm.state.value)
        assertEquals(emptyList<String>(), copies.released)
        vm.close()
        advanceUntilIdle()
        assertEquals(1, pages.closes)
        assertEquals(listOf("copy1"), copies.released)
    }

    @Test fun `a peer PDF that can't be fetched can be retried`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val copies = FakeCopies(fail = java.io.IOException("cut"))
        val vm = remoteVm(pages, copies)
        advanceUntilIdle()
        assertEquals(ReaderState.Error("Couldn't load this PDF from the other device", canRetry = true), vm.state.value)
        assertEquals(0, pages.opened)
        vm.retry()
        advanceUntilIdle()
        assertEquals(2, copies.fetched.size)
    }

    @Test fun `a copy fetched as the reader goes away is released`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val copies = FakeCopies()
        lateinit var vm: PdfReaderViewModel<String>
        copies.beforeReturn = { vm.viewModelScope.cancel() }
        vm = remoteVm(pages, copies)
        advanceUntilIdle()
        assertEquals(0, pages.opened)
        assertEquals(listOf("copy1"), copies.released)
    }

    @Test fun `a document opened as the scope is cancelled is closed`() = runTest(dispatcher) {
        val pages = FakePages(5)
        lateinit var vm: PdfReaderViewModel<String>
        pages.onOpen = { vm.viewModelScope.cancel() }
        vm = vm(pages)
        advanceUntilIdle()
        assertEquals(1, pages.opened)
        assertEquals(1, pages.closes)
    }

    @Test fun `closing while the document opens closes it exactly once`() = runTest(dispatcher) {
        val pages = FakePages(5)
        lateinit var vm: PdfReaderViewModel<String>
        pages.onOpen = { vm.close() }
        vm = vm(pages)
        advanceUntilIdle()
        assertEquals(1, pages.opened)
        assertEquals(1, pages.closes)
        vm.close()
        advanceUntilIdle()
        assertEquals(1, pages.closes)
    }

    @Test fun `closing before the load starts opens nothing`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val vm = vm(pages)
        vm.close()
        advanceUntilIdle()
        assertEquals(0, pages.opened)
        assertEquals(0, pages.closes)
    }

    @Test fun `closing during a render waits for it, then closes the document once`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val vm = vm(pages)
        advanceUntilIdle()
        pages.onRender = { vm.close() }
        try {
            vm.acquirePage(0, 300)
            fail("expected the render to be abandoned")
        } catch (_: CancellationException) {
        }
        advanceUntilIdle()
        assertEquals(1, pages.closes)
        assertTrue(pages.bitmaps.all { it.isRecycled })
    }

    @Test fun `asking for a page after closing fails without rendering`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val vm = vm(pages)
        advanceUntilIdle()
        vm.close()
        advanceUntilIdle()
        try {
            vm.acquirePage(0, 300)
            fail("expected a failure")
        } catch (_: IllegalStateException) {
        }
        assertEquals(emptyList<Pair<Int, Int>>(), pages.rendered)
    }

    @Test fun `a closed reader reopens with a fresh document`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val t = target(lastPage = 2)
        val vm = vm(pages, target = t)
        advanceUntilIdle()
        vm.close()
        advanceUntilIdle()
        vm.reopen(t.copy(lastPage = 4))
        assertEquals(ReaderState.Loading(), vm.state.value)
        advanceUntilIdle()
        assertEquals(ReaderState.Ready(5, 4), vm.state.value)
        assertEquals(2, pages.opened)
        vm.acquirePage(0, 300).use { assertEquals(300, it.bitmap.width) }
    }

    @Test fun `reopening during a render discards the old document's bitmap`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val t = target()
        val vm = vm(pages, t)
        advanceUntilIdle()
        pages.onRender = {
            pages.onRender = {}
            vm.close()
            vm.reopen(t)
        }
        try {
            vm.acquirePage(0, 300)
            fail("expected the old visit's render to be abandoned")
        } catch (_: CancellationException) {
        }
        advanceUntilIdle()
        assertEquals(2, pages.opened)
        assertEquals(1, pages.closes)
        assertTrue(pages.bitmaps.all { it.isRecycled })
        vm.acquirePage(0, 300).use { assertEquals(300, it.bitmap.width) }
    }

    @Test fun `simultaneous halves of the same page share the rendered bitmap`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val vm = PdfReaderViewModel<String>(
            target(), pages, onPage = {}, io = StandardTestDispatcher(testScheduler), saveScope = CoroutineScope(dispatcher),
        )
        advanceUntilIdle()
        val top = async { vm.acquirePage(0, 300) }
        val bottom = async { vm.acquirePage(0, 300) }

        top.await().use { a ->
            bottom.await().use { b -> assertSame(a.bitmap, b.bitmap) }
        }
    }

    @Test fun `reopening a reader that is still open changes nothing`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val t = target(lastPage = 2)
        val vm = vm(pages, target = t)
        advanceUntilIdle()
        vm.onPageVisible(3)
        vm.reopen(t)
        advanceUntilIdle()
        assertEquals(ReaderState.Ready(5, 3), vm.state.value)
        assertEquals(1, pages.opened)
    }

    @Test fun `pages render at the requested width, once, from the cache after that`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val vm = vm(pages)
        advanceUntilIdle()
        vm.acquirePage(0, 300).use { first ->
            assertEquals(300, first.bitmap.width) // re-rendered once its proportions were known
            val renders = pages.rendered.size
            vm.acquirePage(0, 300).use { assertSame(first.bitmap, it.bitmap) }
            vm.acquirePage(1, 300).use { assertEquals(300, it.bitmap.width) }
            assertEquals(renders + 1, pages.rendered.size) // later pages use the known proportions
        }
    }

    @Test fun `a previous visit only recycles displayed pages when the old UI releases them`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val t = target()
        val vm = vm(pages, t)
        advanceUntilIdle()
        val old = vm.acquirePage(0, 300)
        vm.close()
        vm.reopen(t)
        advanceUntilIdle()
        vm.acquirePage(0, 300).use { fresh ->
            assertTrue(!old.bitmap.isRecycled)
            old.close()
            assertTrue(old.bitmap.isRecycled)
            assertTrue(!fresh.bitmap.isRecycled)
        }
    }

    @Test fun `closing a lease twice does not release another view's bitmap`() = runTest(dispatcher) {
        val vm = vm(FakePages(5))
        advanceUntilIdle()
        val top = vm.acquirePage(0, 300)
        val bottom = vm.acquirePage(0, 300)
        vm.close()

        top.close()
        top.close()
        assertTrue(!bottom.bitmap.isRecycled)
        bottom.close()
        assertTrue(bottom.bitmap.isRecycled)
    }

    @Test fun `renders a JPEG attachment through the open PDF port once`() = runTest(dispatcher) {
        val pages = FakePages(5)
        val vm = vm(pages)
        advanceUntilIdle()
        val image = vm.renderForAi(2)
        assertTrue(image != null && image.isNotEmpty())
        assertEquals(listOf(2 to 1024), pages.rendered)
        assertEquals(1, pages.opened)
        assertTrue(pages.bitmaps.single().isRecycled)
        assertEquals(null, vm.renderForAi(20))
        vm.close()
        advanceUntilIdle()
    }

    @Test fun `page text comes from the document and is null where unreadable or out of range`() = runTest(dispatcher) {
        val vm = vm(FakePages(2, texts = listOf("one", "")))
        advanceUntilIdle()
        assertEquals("one", vm.pageText(0))
        assertEquals("", vm.pageText(1))
        assertEquals(null, vm.pageText(5))
        vm.close()
        advanceUntilIdle()
    }

    @Test fun `page text is null when the device can't read text layers`() = runTest(dispatcher) {
        val vm = vm(FakePages(2))
        advanceUntilIdle()
        assertEquals(null, vm.pageText(0))
        vm.close()
        advanceUntilIdle()
    }

    @Test fun `the saved page is clamped to the document`() = runTest(dispatcher) {
        val vm = vm(FakePages(3), target = target(lastPage = 9))
        advanceUntilIdle()
        assertEquals(ReaderState.Ready(3, 2), vm.state.value)
    }

    // ---- drawing and versions ----

    /** Versions in memory; strings stand in for strokes. [saves] records (parent, strokes, name). */
    private class FakeVersions(initial: List<VersionNode> = emptyList()) : Versions<String> {
        val nodes = MutableStateFlow(initial)
        val saves = mutableListOf<Triple<VersionRef?, Map<Int, List<String>>, String?>>()
        val layers = mutableListOf<InkLayer<String>>()
        var clock = 10_000L
        /** Saves fail while this is set. */
        var failing: Exception? = null
        /** False: a saved version isn't listed (as if the database were slow). */
        var lists = true
        /** Layer files for [layerFile], by version id. */
        val files = HashMap<String, java.io.File>()
        override fun observe(fileId: String) = nodes
        override suspend fun save(fileId: String, parent: VersionRef?, layer: InkLayer<String>, name: String?): String {
            failing?.let { throw it }
            saves += Triple(parent, layer.strokes, name)
            layers += layer
            val id = "saved${saves.size}"
            if (lists) nodes.value += VersionNode(id, parent, name, "This phone", clock++, available = true, local = true)
            return id
        }
        override fun layerFile(node: VersionNode): java.io.File? = files[node.id]
    }

    private fun node(id: String, at: Long, parent: VersionRef? = null, device: String = "This phone", available: Boolean = true, local: Boolean = true) =
        VersionNode(id, parent, null, device, at, available, local)

    private fun TestScope.inkVm(versions: FakeVersions, pages: PdfPages = FakePages(5), saved: InkStore<String>? = null) = PdfReaderViewModel(
        target(), pages, onPage = {}, io = dispatcher, saveScope = CoroutineScope(dispatcher),
        fileId = "score", versions = versions, renderer = saved?.let { InkPageRenderer(it) { _, _ -> } },
    )

    /** Saved layers in memory, by file name (= version id). */
    private class SavedInk(val layers: Map<String, InkLayer<String>>) : InkStore<String> {
        override fun save(path: java.io.File, layer: InkLayer<String>) = error("not used")
        override fun load(path: java.io.File) = layers[path.name] ?: InkLayer()
    }

    /** [FakeVersions] whose versions [ids] have layer files named after them. */
    private fun FakeVersions.withFiles(vararg ids: String) = apply { ids.forEach { files[it] = java.io.File(tmp.root, it) } }

    @Test fun `opening selects the newest version`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("old", 1), node("new", 5, VersionRef.Local("old")), node("mid", 3)))
        val vm = inkVm(versions)
        advanceUntilIdle()
        assertEquals("new", vm.selected.value?.id)
        assertEquals(null, vm.needs.value)
        vm.select(null)
        advanceUntilIdle()
        assertEquals(null, vm.selected.value) // the original
        vm.select(versions.nodes.value.first { it.id == "mid" })
        advanceUntilIdle()
        assertEquals("mid", vm.selected.value?.id)
    }

    @Test fun `a version whose base is on an offline device needs that device`() = runTest(dispatcher) {
        val base = node("base", 1, device = "Living-room Tablet", available = false, local = false)
        val mine = node("mine", 2, VersionRef.Remote("peer-1", "base"))
        val vm = inkVm(FakeVersions(listOf(base, mine)))
        advanceUntilIdle()
        assertEquals("mine", vm.selected.value?.id)
        assertEquals("Needs Living-room Tablet", vm.needs.value)
        vm.select(null)
        advanceUntilIdle()
        assertEquals(null, vm.needs.value)
    }

    @Test fun `strokes go into the draft and undo and redo step through it`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions())
        advanceUntilIdle()
        vm.addStroke(0, "a")
        vm.addStroke(0, "b")
        vm.addStroke(2, "c")
        assertEquals(mapOf(0 to listOf("a", "b"), 2 to listOf("c")), vm.draft.value.strokes)
        vm.undo()
        assertEquals(mapOf(0 to listOf("a", "b")), vm.draft.value.strokes)
        vm.undo()
        assertEquals(mapOf(0 to listOf("a")), vm.draft.value.strokes)
        assertTrue(vm.canRedo.value)
        vm.redo()
        assertEquals(mapOf(0 to listOf("a", "b")), vm.draft.value.strokes)
        vm.erase(0) { it == "a" }
        assertEquals(mapOf(0 to listOf("b")), vm.draft.value.strokes)
        vm.undo()
        assertEquals(mapOf(0 to listOf("a", "b")), vm.draft.value.strokes)
        vm.addStroke(1, "d") // a new stroke drops what could be redone
        assertEquals(false, vm.canRedo.value)
        vm.undo(); vm.undo(); vm.undo(); vm.undo()
        assertEquals(emptyMap<Int, List<String>>(), vm.draft.value.strokes)
        assertEquals(false, vm.canUndo.value)
        vm.close()
    }

    @Test fun `two minutes without drawing saves one unnamed version`() = runTest(dispatcher) {
        val versions = FakeVersions()
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "a")
        advanceTimeBy(60_000); runCurrent()
        vm.addStroke(0, "b") // drawing again restarts the wait
        advanceTimeBy(119_999); runCurrent()
        assertEquals(0, versions.saves.size)
        advanceTimeBy(1); runCurrent()
        advanceUntilIdle()
        assertEquals(listOf(Triple<VersionRef?, Map<Int, List<String>>, String?>(null, mapOf(0 to listOf("a", "b")), null)), versions.saves)
        assertEquals(emptyMap<Int, List<String>>(), vm.draft.value.strokes)
        assertEquals("saved1", vm.selected.value?.id)
        assertEquals(true, vm.canUndo.value) // undo now erases what was saved
        advanceTimeBy(600_000); runCurrent()
        assertEquals(1, versions.saves.size) // nothing new to save
    }

    @Test fun `leaving the reader with a draft saves it`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("base", 1)))
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(3, "a")
        vm.close()
        advanceUntilIdle()
        assertEquals(listOf(Triple<VersionRef?, Map<Int, List<String>>, String?>(VersionRef.Local("base"), mapOf(3 to listOf("a")), null)), versions.saves)
    }

    @Test fun `leaving without a draft saves nothing`() = runTest(dispatcher) {
        val versions = FakeVersions()
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.close()
        advanceUntilIdle()
        assertEquals(0, versions.saves.size)
    }

    @Test fun `saving a named version stacks on the selected one, and the next on it`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("base", 1)))
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "a")
        vm.saveVersion("Concert")
        vm.addStroke(0, "b") // drawn straight after: saved next, on top of "Concert"
        vm.saveVersion(null)
        advanceUntilIdle()
        assertEquals(
            listOf(
                Triple<VersionRef?, Map<Int, List<String>>, String?>(VersionRef.Local("base"), mapOf(0 to listOf("a")), "Concert"),
                Triple<VersionRef?, Map<Int, List<String>>, String?>(VersionRef.Local("saved1"), mapOf(0 to listOf("b")), null),
            ),
            versions.saves,
        )
        assertEquals(emptyMap<Int, List<String>>(), vm.draft.value.strokes)
        assertEquals("saved2", vm.selected.value?.id)
    }

    @Test fun `switching versions saves the draft on the one it was drawn on first`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("a", 1), node("b", 2)))
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "x")
        vm.select(versions.nodes.value.first { it.id == "a" })
        advanceUntilIdle()
        assertEquals(VersionRef.Local("b"), versions.saves.single().first)
        assertEquals("a", vm.selected.value?.id)
    }

    @Test fun `printing keeps the selected branch when the reader changes version`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("old", 1), node("chosen", 2))).withFiles("old", "chosen")
        val ink = SavedInk(mapOf("old" to InkLayer(mapOf(0 to listOf("old"))), "chosen" to InkLayer(mapOf(0 to listOf("chosen")))))
        val output = mutableListOf<String>()
        val vm = PdfReaderViewModel(target(), FakePages(5), onPage = {}, io = dispatcher, saveScope = CoroutineScope(dispatcher),
            fileId = "score", versions = versions, renderer = InkPageRenderer(ink) { _, strokes -> output += strokes })
        advanceUntilIdle()
        val print = checkNotNull(vm.printSelection("Score"))
        assertEquals(5, print.pageCount)
        vm.select(versions.nodes.value.first())
        advanceUntilIdle()
        print.renderPage(0).recycle()
        assertEquals(listOf("chosen"), output)
        vm.close()
    }

    @Test fun `the page shows the selected version's ink`() = runTest(dispatcher) {
        val layers = mutableListOf<List<java.io.File>>()
        val root = tmp.newFile("root.ink"); val child = tmp.newFile("child.ink")
        val versions = object : Versions<String> by FakeVersions(listOf(node("root", 1), node("child", 2, VersionRef.Local("root")))) {
            override fun layerFile(node: VersionNode) = if (node.id == "root") root else child
        }
        val ink = object : InkStore<String> {
            override fun save(path: java.io.File, layer: InkLayer<String>) = error("not used")
            override fun load(path: java.io.File): InkLayer<String> { layers += listOf(path); return InkLayer(mapOf(0 to listOf(path.name))) }
        }
        val drawn = mutableListOf<String>()
        val vm = PdfReaderViewModel(
            target(), FakePages(5), onPage = {}, io = dispatcher, saveScope = CoroutineScope(dispatcher),
            fileId = "score", versions = versions, renderer = InkPageRenderer(ink) { _, s -> drawn += s },
        )
        advanceUntilIdle()
        val selected = vm.selected.value
        val lease = vm.acquirePage(0, 300, selected)
        assertEquals(listOf("root.ink", "child.ink"), drawn.distinct())
        lease.close()
        vm.close()
    }

    @Test fun `peer ink loads every ancestor and honors an erasure without a local layer file`() = runTest(dispatcher) {
        val base = node("base", 1, device = "Tablet", local = false)
        val child = node("child", 2, VersionRef.Remote("tablet", "base"), device = "Phone", local = false)
        val loads = mutableListOf<String>()
        val versions = object : Versions<String> by FakeVersions(listOf(base, child)) {
            override suspend fun loadPeerLayer(node: VersionNode): InkLayer<String> {
                loads += node.id
                return if (node == base) InkLayer(mapOf(0 to listOf("erasable", "keep")))
                else InkLayer(mapOf(0 to listOf("new")), mapOf(0 to listOf(StrokeRef("base", 0))))
            }
        }
        val drawn = mutableListOf<String>()
        val vm = PdfReaderViewModel(
            target(), FakePages(5), onPage = {}, io = dispatcher, saveScope = CoroutineScope(dispatcher),
            fileId = "score", versions = versions, renderer = InkPageRenderer(SavedInk(emptyMap())) { _, strokes -> drawn += strokes },
        )
        advanceUntilIdle()
        val lease = vm.acquirePage(0, 300, vm.selected.value)
        assertEquals(listOf("base", "child"), loads)
        assertEquals(listOf("keep", "new"), drawn.distinct())
        lease.close()
        vm.close()
    }

    @Test fun `a later catalog cannot replace a disappeared selection with another branch`() = runTest(dispatcher) {
        val first = node("first", 1)
        val versions = FakeVersions(listOf(first))
        val vm = inkVm(versions)
        advanceUntilIdle()
        versions.nodes.value = listOf(node("unrelated", 5))
        advanceUntilIdle()
        assertEquals("first", vm.selected.value?.id)
    }

    // ---- erasing saved ink ----

    @Test fun `erasing a saved stroke records it in the draft, and undo brings it back`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("base", 1))).withFiles("base")
        val vm = inkVm(versions, saved = SavedInk(mapOf("base" to InkLayer(mapOf(0 to listOf("s0", "s1"))))))
        advanceUntilIdle()
        vm.erase(0) { it == "s1" }
        assertEquals(InkLayer<String>(erased = mapOf(0 to listOf(StrokeRef("base", 1)))), vm.draft.value)
        vm.undo()
        assertEquals(InkLayer<String>(), vm.draft.value)
        vm.redo()
        vm.saveVersion(null)
        advanceUntilIdle()
        assertEquals(mapOf(0 to listOf(StrokeRef("base", 1))), versions.layers.single().erased)
        assertEquals(VersionRef.Local("base"), versions.saves.single().first)
        assertEquals(InkLayer<String>(), vm.draft.value)
    }

    @Test fun `the eraser takes unsaved strokes first, then saved ones from any ancestor`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("root", 1), node("child", 2, VersionRef.Local("root")))).withFiles("root", "child")
        val saved = SavedInk(mapOf("root" to InkLayer(mapOf(0 to listOf("x"))), "child" to InkLayer(mapOf(0 to listOf("y")))))
        val vm = inkVm(versions, saved = saved)
        advanceUntilIdle()
        vm.addStroke(0, "x")
        val drawn = vm.draft.value.strokes.getValue(0).single()
        vm.erase(0) { it == "x" } // the unsaved one
        assertEquals(InkLayer<String>(), vm.draft.value)
        vm.erase(0) { it == "x" } // then the grandparent's
        assertEquals(mapOf(0 to listOf(StrokeRef("root", 0))), vm.draft.value.erased)
        vm.erase(0) { it == "x" } // already erased: nothing more
        assertEquals(mapOf(0 to listOf(StrokeRef("root", 0))), vm.draft.value.erased)
        assertTrue(drawn == "x")
    }

    @Test fun `the page hides unsaved erasures`() = runTest(dispatcher) {
        val drawn = mutableListOf<String>()
        val versions = FakeVersions(listOf(node("base", 1))).withFiles("base")
        val vm = PdfReaderViewModel(
            target(), FakePages(5), onPage = {}, io = dispatcher, saveScope = CoroutineScope(dispatcher), fileId = "score",
            versions = versions,
            renderer = InkPageRenderer(SavedInk(mapOf("base" to InkLayer(mapOf(0 to listOf("s0", "s1")))))) { _, s -> drawn += s },
        )
        advanceUntilIdle()
        vm.erase(0) { it == "s0" }
        val erased = vm.draft.value.erased[0].orEmpty()
        val lease = vm.acquirePage(0, 300, vm.selected.value, erased)
        assertEquals(listOf("s1"), drawn.distinct())
        lease.close()
        vm.close()
    }

    @Test fun `undo still works after an autosave, by erasing what was saved`() = runTest(dispatcher) {
        val versions = FakeVersions()
        val vm = inkVm(versions, saved = SavedInk(emptyMap()))
        advanceUntilIdle()
        vm.addStroke(0, "a")
        vm.addStroke(0, "b")
        advanceTimeBy(PdfReaderViewModel.AUTOSAVE_IDLE_MS); runCurrent()
        advanceUntilIdle()
        assertEquals(1, versions.saves.size)
        assertEquals(InkLayer<String>(), vm.draft.value)
        assertTrue(vm.canUndo.value)
        vm.undo()
        assertEquals(InkLayer<String>(erased = mapOf(0 to listOf(StrokeRef("saved1", 1)))), vm.draft.value)
        vm.undo()
        assertEquals(InkLayer<String>(erased = mapOf(0 to listOf(StrokeRef("saved1", 0), StrokeRef("saved1", 1)))), vm.draft.value)
        vm.redo(); vm.redo()
        assertEquals(InkLayer<String>(), vm.draft.value)
        vm.close()
    }

    // ---- saving never loses a drawing silently ----

    @Test fun `leaving the reader waits until the draft is saved`() = runTest(dispatcher) {
        val versions = FakeVersions()
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "a")
        versions.failing = java.io.IOException("disk full")
        var leaves = 0
        vm.requestLeave { leaves++ }
        runCurrent()
        assertEquals(0, leaves)
        assertEquals(mapOf(0 to listOf("a")), vm.draft.value.strokes)
        assertEquals("Couldn't save your drawing", vm.saveError.value)

        versions.failing = null
        vm.requestLeave { leaves++ }
        vm.requestLeave { leaves++ }
        advanceUntilIdle()
        assertEquals(1, leaves)
        assertEquals(mapOf(0 to listOf("a")), versions.saves.single().second)
        assertEquals(InkLayer<String>(), vm.draft.value)
        vm.close()
    }

    @Test fun `a failed save keeps the draft, shows an error and is tried again`() = runTest(dispatcher) {
        val versions = FakeVersions()
        versions.failing = java.io.IOException("disk full")
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "a")
        vm.saveVersion("Gig")
        runCurrent() // (advanceUntilIdle would follow the retries forever)
        assertEquals(mapOf(0 to listOf("a")), vm.draft.value.strokes)
        assertEquals("Couldn't save your drawing", vm.saveError.value)
        versions.failing = null
        vm.retrySave()
        advanceUntilIdle()
        assertEquals(null, vm.saveError.value)
        assertEquals(mapOf(0 to listOf("a")), versions.saves.single().second)
        assertEquals(InkLayer<String>(), vm.draft.value)
    }

    @Test fun `after a failed save the idle autosave tries again`() = runTest(dispatcher) {
        val versions = FakeVersions()
        versions.failing = java.io.IOException("disk full")
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "a")
        advanceTimeBy(PdfReaderViewModel.AUTOSAVE_IDLE_MS); runCurrent()
        assertEquals("Couldn't save your drawing", vm.saveError.value)
        versions.failing = null
        advanceTimeBy(PdfReaderViewModel.AUTOSAVE_IDLE_MS); runCurrent()
        advanceUntilIdle()
        assertEquals(1, versions.saves.size)
        vm.close()
    }

    @Test fun `switching versions stays put when the draft couldn't be saved`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("a", 1), node("b", 2)))
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "x")
        versions.failing = java.io.IOException("disk full")
        vm.select(versions.nodes.value.first { it.id == "a" })
        runCurrent()
        assertEquals("b", vm.selected.value?.id)
        assertEquals(mapOf(0 to listOf("x")), vm.draft.value.strokes)
        assertEquals("Couldn't save your drawing", vm.saveError.value)
        vm.close()
    }

    @Test fun `flushing the draft (the app going to the background) saves it unnamed`() = runTest(dispatcher) {
        val versions = FakeVersions()
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.flushDraft()
        advanceUntilIdle()
        assertEquals(0, versions.saves.size)
        vm.addStroke(1, "a")
        vm.flushDraft()
        advanceUntilIdle()
        assertEquals(listOf(Triple<VersionRef?, Map<Int, List<String>>, String?>(null, mapOf(1 to listOf("a")), null)), versions.saves)
        vm.close()
    }

    @Test fun `the newest version is chosen once, a newer one arriving later doesn't switch the score`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("a", 1)))
        val vm = inkVm(versions)
        advanceUntilIdle()
        assertEquals("a", vm.selected.value?.id)
        versions.nodes.value += node("peer", 9, device = "Living-room Tablet", local = false)
        advanceUntilIdle()
        assertEquals("a", vm.selected.value?.id)
        vm.addStroke(0, "x")
        vm.saveVersion(null)
        advanceUntilIdle()
        assertEquals(VersionRef.Local("a"), versions.saves.single().first)
    }

    @Test fun `with no versions yet, the first one to arrive doesn't take over the original`() = runTest(dispatcher) {
        val versions = FakeVersions()
        val vm = inkVm(versions)
        advanceUntilIdle()
        versions.nodes.value += node("peer", 9, local = false)
        advanceUntilIdle()
        assertEquals(null, vm.selected.value)
    }

    @Test fun `reopening immediately still pins the newest version for the new visit`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("a", 1), node("b", 2)))
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.select(versions.nodes.value.first())
        advanceUntilIdle()
        assertEquals("a", vm.selected.value?.id)

        vm.close()
        vm.reopen(vm.target)
        advanceUntilIdle()
        assertEquals("b", vm.selected.value?.id)
        versions.nodes.value += node("c", 3)
        advanceUntilIdle()
        assertEquals("b", vm.selected.value?.id)
        vm.close()
    }

    @Test fun `no autosave while the version is being named`() = runTest(dispatcher) {
        val versions = FakeVersions()
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "a")
        vm.holdAutosave(true)
        advanceTimeBy(3 * PdfReaderViewModel.AUTOSAVE_IDLE_MS); runCurrent()
        assertEquals(0, versions.saves.size)
        vm.saveVersion("Gig")
        vm.holdAutosave(false)
        advanceUntilIdle()
        assertEquals(listOf("Gig"), versions.saves.map { it.third })
    }

    @Test fun `a save on leaving doesn't wait for the version to be listed`() = runTest(dispatcher) {
        val versions = FakeVersions()
        versions.lists = false
        val vm = inkVm(versions)
        advanceUntilIdle()
        vm.addStroke(0, "a")
        vm.close()
        runCurrent()
        assertEquals(1, versions.saves.size)
        assertEquals(InkLayer<String>(), vm.draft.value)
    }

    // ---- eraser modes ----

    /** A fake stroke is a string of digits, each the x of one point (y = 0); rubbing keeps the runs outside the eraser. */
    private fun rub(x: Float, radius: Float): (String) -> List<String>? = { stroke ->
        EraserGeometry.survivingRuns(FloatArray(stroke.length) { (stroke[it] - '0').toFloat() }, FloatArray(stroke.length), x, 0f, radius)
            ?.map { run -> stroke.substring(run.first, run.last + 1) }
    }

    @Test fun `the stroke eraser takes the whole stroke it touches`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions())
        advanceUntilIdle()
        vm.addStroke(0, "0123456789")
        vm.addStroke(0, "ab")
        vm.erase(0) { it.startsWith("0") }
        assertEquals(mapOf(0 to listOf("ab")), vm.draft.value.strokes)
        vm.close()
    }

    @Test fun `the partial eraser splits a stroke and leaves untouched strokes alone`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions())
        advanceUntilIdle()
        vm.addStroke(0, "0123456789")
        vm.addStroke(0, "9999") // never within reach
        vm.erasePart(0, rub(x = 5f, radius = 1f))
        assertEquals(mapOf(0 to listOf("0123", "789", "9999")), vm.draft.value.strokes)
        vm.close()
    }

    @Test fun `rubbing out the end of a stroke shortens it, and rubbing all of it removes it`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions())
        advanceUntilIdle()
        vm.addStroke(0, "012345")
        vm.erasePart(0, rub(x = 5f, radius = 1.5f))
        assertEquals(mapOf(0 to listOf("0123")), vm.draft.value.strokes)
        vm.erasePart(0) { s -> if (s.isNotEmpty()) emptyList() else null }
        assertEquals(emptyMap<Int, List<String>>(), vm.draft.value.strokes)
        vm.close()
    }

    @Test fun `a partial erase that touches nothing is not an edit`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions())
        advanceUntilIdle()
        vm.addStroke(0, "0123")
        vm.erasePart(0, rub(x = 50f, radius = 1f))
        assertEquals(mapOf(0 to listOf("0123")), vm.draft.value.strokes)
        vm.undo() // removes the stroke itself: the rub recorded nothing
        assertEquals(InkLayer<String>(), vm.draft.value)
        assertEquals(false, vm.canUndo.value)
        vm.close()
    }

    @Test fun `undo and redo treat a partial erase as one edit`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions())
        advanceUntilIdle()
        vm.addStroke(0, "0123456789")
        vm.erasePart(0, rub(x = 5f, radius = 1f))
        vm.undo()
        assertEquals(mapOf(0 to listOf("0123456789")), vm.draft.value.strokes)
        vm.redo()
        assertEquals(mapOf(0 to listOf("0123", "789")), vm.draft.value.strokes)
        vm.close()
    }

    @Test fun `one rub, from pen down to pen up, is one undo step`() = runTest(dispatcher) {
        val vm = inkVm(FakeVersions())
        advanceUntilIdle()
        vm.addStroke(0, "0123456789")
        vm.addStroke(0, "abcdef")
        vm.eraseGesture(true)
        vm.erasePart(0, rub(x = 2f, radius = 0.5f))
        vm.erasePart(0, rub(x = 5f, radius = 0.5f))
        vm.erase(0) { it == "abcdef" }
        vm.eraseGesture(false)
        vm.undo()
        assertEquals("the whole rub comes back with one undo",
            mapOf(0 to listOf("0123456789", "abcdef")), vm.draft.value.strokes)
        vm.undo()
        assertEquals(mapOf(0 to listOf("0123456789")), vm.draft.value.strokes)
        // A second rub is its own step.
        vm.redo(); vm.redo()
        vm.eraseGesture(true); vm.erasePart(0, rub(x = 8f, radius = 0.5f)); vm.eraseGesture(false)
        vm.undo()
        assertEquals(listOf("01", "34", "6789"), vm.draft.value.strokes[0])
        vm.close()
    }

    @Test fun `rubbing part of a saved stroke erases it and adds the remaining pieces to the draft`() = runTest(dispatcher) {
        val versions = FakeVersions(listOf(node("base", 1))).withFiles("base")
        val vm = inkVm(versions, saved = SavedInk(mapOf("base" to InkLayer(mapOf(0 to listOf("keep", "0123456789"))))))
        advanceUntilIdle()
        vm.erasePart(0, rub(x = 5f, radius = 1f))
        assertEquals(InkLayer(mapOf(0 to listOf("0123", "789")), mapOf(0 to listOf(StrokeRef("base", 1)))), vm.draft.value)
        vm.undo()
        assertEquals(InkLayer<String>(), vm.draft.value)
        vm.redo()
        vm.saveVersion(null)
        advanceUntilIdle()
        assertEquals(mapOf(0 to listOf("0123", "789")), versions.saves.single().second)
        assertEquals(mapOf(0 to listOf(StrokeRef("base", 1))), versions.layers.single().erased)
        vm.close()
    }
}
