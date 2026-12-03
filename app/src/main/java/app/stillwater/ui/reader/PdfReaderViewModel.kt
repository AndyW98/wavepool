package app.stillwater.ui.reader

import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stillwater.ingest.PdfDoc
import app.stillwater.ingest.PdfPages
import app.stillwater.source.OpenTarget
import android.util.Log
import app.stillwater.versions.InkLayer
import app.stillwater.versions.InkPageRenderer
import app.stillwater.versions.LayerFile
import app.stillwater.versions.StrokeRef
import app.stillwater.versions.VersionNode
import app.stillwater.versions.VersionRef
import app.stillwater.versions.VersionTree
import app.stillwater.versions.Versions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

sealed interface ReaderState {
    /** [progress] 0..1 while a peer's PDF is being copied here (null = unknown or not copying). */
    data class Loading(val progress: Float? = null) : ReaderState
    /** [currentPage] is 0-based. */
    data class Ready(val pageCount: Int, val currentPage: Int) : ReaderState
    data class Error(val message: String, val canRetry: Boolean) : ReaderState
}

/**
 * Owns one open PDF for the reader so the document and the page survive rotation. Pages render
 * off the main thread, one at a time (a [PdfDoc] isn't thread-safe), into a small [PageCache].
 * The page the reader rests on is reported to [onPage] a second after it settles and on [close].
 *
 * A peer's PDF ([OpenTarget.Pdf.isRemote]) is first copied to a temporary file with [fetchCopy]
 * (PdfRenderer needs a seekable file) and that copy is given back with [releaseCopy] on close.
 * It never enters the library.
 *
 * With [versions] (a file on this device), the reader also draws: strokes ([S], Ink's strokes in the app) go
 * into a [draft] over the [selected] version (the newest by default) and become a new version on
 * [saveVersion], after [AUTOSAVE_IDLE_MS] without drawing, on switching versions, or on [close].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfReaderViewModel<S>(
    target: OpenTarget.Pdf,
    private val pages: PdfPages,
    private val onPage: suspend (Int) -> Unit,
    /** Opens [OpenTarget.Pdf.uri] for reading; the default handles file:// URIs only. */
    private val openFd: (String) -> ParcelFileDescriptor = ::openFileUri,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Outlives the ViewModel, so the save on close isn't cancelled with it. */
    private val saveScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Copies a peer's PDF (url, copy id, progress) to a local file; see `PeerViewCache.fetch`. */
    private val fetchCopy: suspend (String, String, (Float?) -> Unit) -> File = { _, _, _ ->
        throw UnsupportedOperationException("Viewing PDFs from other devices isn't set up")
    },
    /** Deletes the copy [fetchCopy] made under that id. */
    private val releaseCopy: (String) -> Unit = {},
    private val newCopyId: () -> String = { UUID.randomUUID().toString() },
    /** The library file being read; with [versions] only. */
    private val fileId: String? = null,
    /** A peer’s versions use the same read port, with saving disabled. */
    private val versions: Versions<S>? = null,
    /** Draws saved ink on the pages; null renders the bare PDF. */
    private val renderer: InkPageRenderer<S>? = null,
    private val onBackgroundSaveFailed: () -> Unit = {},
) : ViewModel() {

    var target: OpenTarget.Pdf = target
        private set

    private val _state = MutableStateFlow<ReaderState>(ReaderState.Loading())
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    private var doc: PdfDoc? = null
    private val renderLock = Mutex()
    private var cache = PageCache()
    private var closed = false
    private var loadJob: Job? = null
    private var closeJob: Job? = null
    /** The temporary copy of a peer's PDF this reader holds, if any. */
    private var copyId: String? = null

    /** Long edge ÷ width of the pages rendered so far (A4 portrait until one has been). */
    private var aspect = SQRT_2

    private var savedPage: Int? = null
    private var saveJob: Job? = null

    // ---- Concert Mode ----

    private val _concert = MutableStateFlow(false)
    private val _concertControls = MutableStateFlow(false)

    /** Concert Mode: chrome hidden, screen kept on, no drawing. Lasts for this reader session only. */
    val concertMode: StateFlow<Boolean> = _concert.asStateFlow()

    /** The controls summoned from the edge handle while in Concert Mode (they hide again on their own). */
    val concertControlsShown: StateFlow<Boolean> = _concertControls.asStateFlow()

    /** Where practice was when Concert Mode started: the page to come back to, and the only one saved meanwhile. */
    private var practicePage: Int? = null

    private val _pageJumps = MutableStateFlow(0)

    /**
     * Bumped when the page moves without the reader scrolling there (entering or leaving Concert Mode): the pages
     * are laid out again at [ReaderState.Ready.currentPage].
     */
    val pageJumps: StateFlow<Int> = _pageJumps.asStateFlow()

    /**
     * Concert Mode always starts the score at page one (#77). The practice page is kept: concert page turns are never
     * saved, and leaving Concert Mode goes back to it. Before the document is open, it opens at page one instead.
     */
    fun enterConcertMode() {
        _concertControls.value = false
        if (_concert.value) return
        _concert.value = true
        val ready = _state.value as? ReaderState.Ready ?: return
        practicePage = ready.currentPage
        if (ready.currentPage != 0) {
            _state.value = ready.copy(currentPage = 0)
            _pageJumps.value++
        }
    }

    /** Leaves Concert Mode, back on the page practice was on. */
    fun exitConcertMode() {
        _concertControls.value = false
        if (!_concert.value) return
        _concert.value = false
        val back = practicePage ?: return
        practicePage = null
        val ready = _state.value as? ReaderState.Ready ?: return
        val page = back.coerceIn(0, ready.pageCount - 1)
        if (page != ready.currentPage) {
            _state.value = ready.copy(currentPage = page)
            _pageJumps.value++
        }
    }
    fun showConcertControls() { if (_concert.value) _concertControls.value = true }
    fun hideConcertControls() { _concertControls.value = false }

    /** Back in Concert Mode: closes the summoned controls, then leaves the mode. False when not in it. */
    fun backInConcertMode(): Boolean {
        if (!_concert.value) return false
        if (_concertControls.value) _concertControls.value = false else exitConcertMode()
        return true
    }

    // ---- versions and drawing ----

    /** Which version to show: the newest (until the list first arrives), the original, or a chosen one. */
    private sealed interface Choice {
        data object Newest : Choice
        data object Original : Choice
        data class Pick(val id: String, val previous: VersionNode?) : Choice
    }

    private var visit = 0
    private val readerOpen = MutableStateFlow<Int?>(visit)
    internal val pageVisit = readerOpen.asStateFlow()
    private val choice = MutableStateFlow<Choice>(Choice.Newest)
    private var leaveJob: Job? = null

    /** Every version of this file, from this device and others. */
    val versionList: StateFlow<List<VersionNode>> =
        readerOpen.flatMapLatest { open ->
            when {
                open == null -> emptyFlow()
                versions != null && fileId != null -> versions.observe(fileId)
                else -> flowOf(emptyList())
            }
        }.onEach { list ->
                // "Newest" is decided once, when the list first arrives: a version showing up later (another
                // device's) never switches the score or the parent of what is being drawn.
                if (choice.value == Choice.Newest) {
                    choice.value = VersionTree.newest(list)?.let { Choice.Pick(it.id, it) } ?: Choice.Original
                }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The version on screen; null is the original. */
    val selected: StateFlow<VersionNode?> = combine(versionList, choice) { list, c -> resolve(list, c) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private data class PeerLayers<S>(
        val chain: List<VersionNode>,
        val layers: Map<String, InkLayer<S>> = emptyMap(),
        val needs: String? = null,
    )

    private val peerChain = combine(versionList, selected, readerOpen) { list, node, open ->
        if (open == null || node == null) emptyList()
        else VersionTree.chain(node, list).orEmpty().filterNot { it.local }
    }.distinctUntilChanged()

    private val peerLayers = peerChain.mapLatest { chain ->
        val layers = mutableMapOf<String, InkLayer<S>>()
        for (node in chain) {
            try {
                layers[node.id] = checkNotNull(versions).loadPeerLayer(node)
            } catch (e: java.io.IOException) {
                return@mapLatest PeerLayers<S>(chain, needs = "Needs ${node.device}")
            }
        }
        PeerLayers(chain, layers)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PeerLayers(emptyList()))

    val inkLoading = combine(peerChain, peerLayers) { requested, loaded -> requested != loaded.chain }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Names the device needed to draw the complete selection. */
    val needs: StateFlow<String?> = combine(versionList, selected, peerChain, peerLayers) { list, node, requested, loaded ->
        node?.let { needsLabel(it, list) ?: loaded.needs.takeIf { loaded.chain == requested } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _draft = MutableStateFlow(InkLayer<S>())
    /** Unsaved ink: strokes drawn and saved strokes erased since the last save, per 0-based page. */
    val draft: StateFlow<InkLayer<S>> = _draft.asStateFlow()

    private val _saveError = MutableStateFlow<String?>(null)
    /** Set when the drawing couldn't be saved (it stays in the draft); cleared by the next successful save. */
    val saveError: StateFlow<String?> = _saveError.asStateFlow()

    private val editLock = Any()
    private val undoStack = ArrayDeque<InkLayer<S>>()
    private val redoStack = ArrayDeque<InkLayer<S>>()
    private val _canUndo = MutableStateFlow(false)
    private val _canRedo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private val versionSaveLock = Mutex()
    private var idleSave: Job? = null
    @Volatile private var autosaveHeld = false

    /** Whether this reader can draw and keep versions. */
    val canDraw: Boolean get() = versions?.writable == true && fileId != null

    init { load() }

    fun addStroke(page: Int, stroke: S) { if (!_concert.value) addStrokeNow(page, stroke) }

    private fun addStrokeNow(page: Int, stroke: S) = edit { it.copy(strokes = it.strokes + (page to it.strokes[page].orEmpty() + stroke)) }

    /**
     * Erases what [hit] matches on [page]: unsaved strokes first; if none, the saved strokes of the version on
     * screen and its ancestors, recorded as erasures (saved layers themselves never change).
     */
    fun erase(page: Int, hit: (S) -> Boolean) {
        if (_concert.value) return
        val drawn = _draft.value.strokes[page].orEmpty()
        if (drawn.any(hit)) {
            edit { d ->
                val left = d.strokes[page].orEmpty().filterNot(hit)
                d.copy(strokes = if (left.isEmpty()) d.strokes - page else d.strokes + (page to left))
            }
            return
        }
        val r = renderer ?: return
        if (inkLoading.value || needs.value != null) return
        val already = _draft.value.erased[page].orEmpty()
        val refs = r.visibleStrokes(page, layersFor(selected.value), already, peerLayers.value.layers).filter { hit(it.second) }.map { it.first }
        if (refs.isEmpty()) return
        edit { d -> d.copy(erased = d.erased + (page to d.erased[page].orEmpty() + refs)) }
    }

    /**
     * Rubs out part of the strokes [split] touches (it returns a stroke's remaining pieces, or null when untouched),
     * as one undoable edit. Unsaved strokes are replaced by their pieces in place; if none is touched, the saved
     * strokes of the version on screen and its ancestors that are touched are recorded as erased and their pieces
     * join the draft (saved layers themselves never change).
     */
    fun erasePart(page: Int, split: (S) -> List<S>?) {
        val drawn = _draft.value.strokes[page].orEmpty()
        val pieces = drawn.map { split(it) }
        if (pieces.any { it != null }) {
            edit { d ->
                val left = drawn.flatMapIndexed { i, s -> pieces[i] ?: listOf(s) }
                d.copy(strokes = if (left.isEmpty()) d.strokes - page else d.strokes + (page to left))
            }
            return
        }
        val r = renderer ?: return
        if (inkLoading.value || needs.value != null) return
        val already = _draft.value.erased[page].orEmpty()
        val touched = r.visibleStrokes(page, layersFor(selected.value), already, peerLayers.value.layers)
            .mapNotNull { (ref, s) -> split(s)?.let { ref to it } }
        if (touched.isEmpty()) return
        edit { d ->
            val added = d.strokes[page].orEmpty() + touched.flatMap { it.second }
            d.copy(
                strokes = if (added.isEmpty()) d.strokes - page else d.strokes + (page to added),
                erased = d.erased + (page to d.erased[page].orEmpty() + touched.map { it.first }),
            )
        }
    }

    /** Pen down / pen up of an erase gesture: everything erased in between is one undo step. */
    fun eraseGesture(active: Boolean) = synchronized(editLock) {
        inGesture = active
        gestureRecorded = false
    }
    private var inGesture = false
    private var gestureRecorded = false

    fun undo() = step(from = undoStack, to = redoStack)

    fun redo() = step(from = redoStack, to = undoStack)

    private fun edit(change: (InkLayer<S>) -> InkLayer<S>) {
        synchronized(editLock) {
            // Within one erase gesture only the first change records an undo step.
            if (!(inGesture && gestureRecorded)) undoStack.addLast(_draft.value)
            if (inGesture) gestureRecorded = true
            redoStack.clear()
            _draft.value = change(_draft.value)
            publishHistory()
        }
        restartIdleSave()
    }

    private fun step(from: ArrayDeque<InkLayer<S>>, to: ArrayDeque<InkLayer<S>>) {
        synchronized(editLock) {
            gestureRecorded = false
            val previous = from.removeLastOrNull() ?: return
            to.addLast(_draft.value)
            _draft.value = previous
            publishHistory()
        }
        restartIdleSave()
    }

    private fun publishHistory() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    private fun restartIdleSave() {
        idleSave?.cancel()
        if (!canDraw || autosaveHeld || closed) return
        idleSave = viewModelScope.launch {
            delay(AUTOSAVE_IDLE_MS)
            saveScope.launch { saveDraft(null) }
        }
    }

    /** Pauses the idle autosave while [held] (the version is being named), so the name isn't lost. */
    fun holdAutosave(held: Boolean) {
        autosaveHeld = held
        if (held) idleSave?.cancel() else if (!_draft.value.isEmpty()) restartIdleSave()
    }

    /** Saves the draft as a new version (named, or unnamed when [name] is blank) on top of the selected one. */
    fun saveVersion(name: String?) {
        idleSave?.cancel()
        val drawn = _draft.value // what was on the page when Save was pressed
        saveScope.launch { saveDraft(name, drawn) }
    }

    /** Saves any unsaved ink as an unnamed version now (the app is going to the background). */
    fun flushDraft() {
        if (_draft.value.isEmpty()) return
        idleSave?.cancel()
        saveScope.launch { saveDraft(null) }
    }

    /** Tries the failed save again. */
    fun retrySave() = flushDraft()

    /** Keep the reader and its draft on screen if saving before going back fails. */
    fun requestLeave(onSaved: () -> Unit) {
        if (leaveJob?.isActive == true) return
        if (_draft.value.isEmpty()) {
            onSaved()
            return
        }
        idleSave?.cancel()
        leaveJob = viewModelScope.launch {
            while (!_draft.value.isEmpty()) {
                if (!saveDraft(null)) return@launch
            }
            if (!closed) onSaved()
        }
    }

    /** Shows [node] (null: the original); unsaved ink is first saved on the version it was drawn on. */
    fun select(node: VersionNode?) {
        idleSave?.cancel()
        saveScope.launch {
            // If the ink couldn't be saved, stay: switching would put it on the wrong version.
            if (saveDraft(null)) choice.value = node?.let { Choice.Pick(it.id, it) } ?: Choice.Original
        }
    }

    /**
     * Saves the draft, or the part of [only] still in it (an earlier save may have taken the rest). True when
     * there is nothing left unsaved from it; false (draft kept, [saveError] set, autosave rescheduled) on failure.
     */
    private suspend fun saveDraft(name: String?, only: InkLayer<S>? = null): Boolean = versionSaveLock.withLock {
        val v = versions ?: return true
        val file = fileId ?: return true
        val current = _draft.value
        val layer = if (only == null) current else current.keepOnly(only)
        if (layer.isEmpty()) return true
        val id = try {
            withContext(NonCancellable) { v.save(file, parentRef(), layer, name) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save a drawing as a version", e)
            _saveError.value = "Couldn't save your drawing"
            restartIdleSave()
            return false
        }
        _saveError.value = null
        choice.value = Choice.Pick(id, selected.value)
        // Keep the saved ink in the draft until the new version is on screen, so it never blinks out.
        if (!closed) withTimeoutOrNull(SHOW_SAVED_TIMEOUT_MS) { selected.first { it?.id == id } }
        synchronized(editLock) {
            // Ink drawn while saving stays in the draft, now on top of the new version; undo and redo carry on
            // by erasing (or keeping) what was saved.
            _draft.value = _draft.value.afterSave(layer, id) ?: _draft.value.minus(layer)
            translate(undoStack, layer, id)
            translate(redoStack, layer, id)
            publishHistory()
        }
        true
    }

    /** Rewrites history entries (newest last) in terms of the new version; drops those that can't be. */
    private fun translate(stack: ArrayDeque<InkLayer<S>>, saved: InkLayer<S>, id: String) {
        val out = ArrayDeque<InkLayer<S>>()
        while (stack.isNotEmpty()) {
            out.addFirst(stack.removeLast().afterSave(saved, id) ?: break)
        }
        stack.clear()
        stack.addAll(out)
    }

    /**
     * This draft state once [saved] is version [id]: saved strokes leave it, saved strokes it doesn't have become
     * erasures of [id]. Null when it lacks an erasure that was saved (a saved erasure can't be taken back).
     */
    private fun InkLayer<S>.afterSave(saved: InkLayer<S>, id: String): InkLayer<S>? {
        if (saved.erased.any { (page, refs) -> !erased[page].orEmpty().containsAll(refs) }) return null
        val newlyErased = saved.strokes.mapNotNull { (page, list) ->
            val mine = strokes[page].orEmpty()
            list.withIndex().filter { (_, s) -> mine.none { it === s } }.map { StrokeRef(id, it.index) }
                .takeIf { it.isNotEmpty() }?.let { page to it }
        }.toMap()
        val left = minus(saved)
        val erasedAll = (left.erased.keys + newlyErased.keys).associateWith { left.erased[it].orEmpty() + newlyErased[it].orEmpty() }
        return left.copy(erased = erasedAll.filterValues { it.isNotEmpty() })
    }

    /** What a new version grows from: the version on screen. A just-saved one may not be listed yet. */
    private fun parentRef(): VersionRef? = when (val c = choice.value) {
        Choice.Original -> null
        Choice.Newest -> VersionTree.newest(versionList.value)?.ref
        is Choice.Pick -> (versionList.value.firstOrNull { it.id == c.id } ?: c.previous?.takeIf { it.id == c.id })?.ref
            ?: VersionRef.Local(c.id)
    }

    private fun resolve(list: List<VersionNode>, c: Choice): VersionNode? = when (c) {
        Choice.Original -> null
        Choice.Newest -> VersionTree.newest(list)
        is Choice.Pick -> list.firstOrNull { it.id == c.id } ?: c.previous?.let {
            if (it.id == c.id) it.copy(available = false) else it
        }
    }

    /** Ink layers to draw for [node], root first; none for the original or a version that can't be drawn. */
    private fun layersFor(node: VersionNode?): List<LayerFile> {
        val v = versions ?: return emptyList()
        node ?: return emptyList()
        val chain = VersionTree.chain(node, versionList.value) ?: return emptyList()
        return chain.mapNotNull { n ->
            if (n.local) v.layerFile(n)?.let { LayerFile(n.id, it) } else LayerFile(n.id, null)
        }
    }

    private fun load() {
        _state.value = ReaderState.Loading()
        copyId?.let(releaseCopy)
        val copy = if (target.isRemote) newCopyId() else null
        copyId = copy
        val t = target
        val closing = closeJob
        val openingVisit = visit
        loadJob = viewModelScope.launch {
            var opened: PdfDoc? = null
            try {
                closing?.join()
                val uri = if (copy == null) t.uri else try {
                    val file = fetchCopy(t.uri, copy) { p ->
                        if (readerOpen.value == openingVisit) _state.value = ReaderState.Loading(p)
                    }
                    Uri.fromFile(file).toString()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (readerOpen.value == openingVisit) {
                        _state.value = ReaderState.Error("Couldn't load this PDF from the other device", canRetry = true)
                    }
                    return@launch
                }
                // Assigned inside, so a document opened as this coroutine is cancelled is still closed below.
                withContext(io) { opened = pages.open(openFd(uri)) }
                val d = opened!!
                if (readerOpen.value != openingVisit) return@launch // the finally closes the abandoned document
                doc = d
                opened = null
                _state.value = if (d.pageCount <= 0) {
                    ReaderState.Error("This PDF has no pages", canRetry = false)
                } else {
                    savedPage = t.lastPage
                    val practice = t.lastPage.coerceIn(0, d.pageCount - 1)
                    // Asked for Concert Mode before the document opened (a concert's next piece): page one (#77).
                    if (_concert.value) practicePage = practice
                    ReaderState.Ready(d.pageCount, if (_concert.value) 0 else practice)
                }
            } catch (e: CancellationException) {
                // The reader went away mid-load: give back a copy nobody will read.
                if (copy != null && copyId == copy) {
                    copyId = null
                    releaseCopy(copy)
                }
                throw e
            } catch (_: FileNotFoundException) {
                if (readerOpen.value == openingVisit) _state.value = ReaderState.Error("This file is missing", canRetry = false)
            } catch (_: Exception) {
                if (readerOpen.value == openingVisit) _state.value = ReaderState.Error("Couldn't open this PDF", canRetry = true)
            } finally {
                opened?.let { runCatching { it.close() } }
            }
        }
    }

    /**
     * Opens the reader again after [close] (the ViewModel is kept per file, so leaving and coming
     * back reuses it), at [target]'s page. Does nothing while it is still open.
     */
    fun reopen(target: OpenTarget.Pdf) {
        if (!closed) return
        closed = false
        cache = PageCache()
        if (_draft.value.isEmpty()) choice.value = Choice.Newest
        readerOpen.value = ++visit
        this.target = target
        aspect = SQRT_2
        savedPage = null
        practicePage = null
        load()
    }

    fun retry() {
        if ((_state.value as? ReaderState.Error)?.canRetry == true) load()
    }

    /** The page now filling most of the screen; saved once it has stayed put for a second. */
    fun onPageVisible(index: Int) {
        val ready = _state.value as? ReaderState.Ready ?: return
        val page = index.coerceIn(0, ready.pageCount - 1)
        if (page == ready.currentPage) return
        _state.value = ready.copy(currentPage = page)
        // Concert page turns aren't where practice was (#77): nothing is saved until Concert Mode ends.
        if (_concert.value) return
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            save(page)
        }
    }

    private suspend fun save(page: Int) {
        if (page == savedPage) return
        withContext(NonCancellable) { runCatching { onPage(page) } }
        savedPage = page
    }

    /** A displayed bitmap and its pin in the cache for the visit that rendered it. */
    internal class PageLease(val bitmap: Bitmap, release: () -> Unit) : java.io.Closeable {
        private var releasePin: (() -> Unit)? = release

        override fun close() {
            val release = releasePin
            releasePin = null
            release?.invoke()
        }
    }

    /** Renders and pins a page until its lease is closed. Called on the main thread. */
    internal suspend fun acquirePage(
        index: Int, widthPx: Int, version: VersionNode? = null, erased: List<StrokeRef> = emptyList(),
    ): PageLease {
        check(!closed) { "The reader is closed" }
        val owner = cache
        val key = PageCache.Key(index, widthPx, version?.id, erased)
        fun pin(bitmap: Bitmap): PageLease {
            owner.pin(key)
            return PageLease(bitmap) { owner.unpin(key) }
        }
        owner[key]?.let { return pin(it) }
        return renderLock.withLock {
            if (closed || owner !== cache) throw CancellationException("The reader closed")
            val bitmap = owner[key] ?: render(index, widthPx, layersFor(version), erased).also {
                if (closed || owner !== cache) {
                    it.recycle()
                    throw CancellationException("The reader closed")
                }
                owner.put(key, it)
            }
            pin(bitmap)
        }
    }

    /** Freezes the chosen version for the print job, independent of later reader selection. */
    internal fun printSelection(title: String): PrintableVersion? {
        val document = doc ?: return null
        val chosen = selected.value
        if (closed || document.pageCount <= 0 || inkLoading.value || needs.value != null) return null
        val layers = layersFor(chosen)
        val remote = peerLayers.value.layers
        if (layers.any { it.file == null && it.versionId !in remote }) return null
        val label = chosen?.let { it.name ?: "Unnamed version" } ?: "Original"
        return PrintableVersion("$title — $label", document.pageCount) { index ->
            renderLock.withLock {
                check(!closed && doc === document) { "The PDF isn't open" }
                var bitmap: Bitmap? = null
                try {
                    withContext(io) {
                        bitmap = renderer?.render(document, index, MAX_EDGE_PX, layers, peerInk = remote)
                            ?: document.renderPage(index, MAX_EDGE_PX)
                    }
                    checkNotNull(bitmap)
                } catch (e: CancellationException) {
                    bitmap?.recycle()
                    throw e
                }
            }
        }
    }

    /** The open document's page count, or 0 before it opens. */
    val pageCount: Int get() = doc?.pageCount ?: 0

    /**
     * Renders [page] for sheet-music conversion (#71): large enough for staff lines and noteheads. The caller
     * recycles the bitmap. Null when the document isn't open.
     */
    suspend fun renderForScore(page: Int, maxEdge: Int = 2200): Bitmap? = renderLock.withLock {
        val document = doc ?: return@withLock null
        if (closed || page !in 0 until document.pageCount) return@withLock null
        withContext(io) { document.renderPage(page, maxEdge.coerceIn(4, MAX_EDGE_PX)) }
    }

    /** The text layer of [page] for reading aloud ([PdfDoc.pageText]); null when unreadable here or not open. */
    suspend fun pageText(page: Int): String? = renderLock.withLock {
        val document = doc ?: return@withLock null
        if (closed || page !in 0 until document.pageCount) return@withLock null
        withContext(io) { document.pageText(page) }
    }

    /** Renders an attachment from the reader's current document, using its existing PDF port. */
    suspend fun renderForAi(page: Int, maxEdge: Int = 1024): ByteArray? = renderLock.withLock {
        val document = doc ?: return@withLock null
        if (closed || page !in 0 until document.pageCount) return@withLock null
        withContext(io) {
            val bitmap = document.renderPage(page, maxEdge.coerceIn(4, MAX_EDGE_PX))
            try {
                val bytes = java.io.ByteArrayOutputStream()
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, 85, bytes)) bytes.toByteArray() else null
            } finally {
                bitmap.recycle()
            }
        }
    }

    // Called with renderLock held, so the document cannot be disposed while the native renderer uses it.
    private suspend fun render(index: Int, widthPx: Int, layers: List<LayerFile>, erased: List<StrokeRef>): Bitmap {
        val d = doc ?: throw IllegalStateException("The PDF isn't open")
        val remote = peerLayers.value.layers
        var out: Bitmap? = null
        var pageAspect = aspect
        fun renderAt(edge: Int) = renderer?.render(d, index, edge, layers, erased, remote) ?: d.renderPage(index, edge)
        try {
            withContext(io) {
                val first = renderAt(edgeFor(widthPx, pageAspect))
                out = first
                pageAspect = max(first.width, first.height).toFloat() / first.width
                val capped = max(first.width, first.height) >= MAX_EDGE_PX
                if (!capped && abs(first.width - widthPx) > widthPx * WIDTH_TOLERANCE) {
                    first.recycle()
                    out = renderAt(edgeFor(widthPx, pageAspect))
                }
            }
            if (doc === d) aspect = pageAspect
            return checkNotNull(out)
        } catch (e: Exception) {
            out?.takeUnless { it.isRecycled }?.recycle()
            throw e
        }
    }

    /** Strokes are compared by identity: two strokes can look the same. */
    private fun Map<Int, List<S>>.filterStrokes(other: Map<Int, List<S>>, keep: Boolean): Map<Int, List<S>> =
        mapNotNull { (page, list) ->
            val theirs = other[page].orEmpty()
            list.filter { s -> theirs.any { it === s } == keep }.takeIf { it.isNotEmpty() }?.let { page to it }
        }.toMap()

    private fun Map<Int, List<StrokeRef>>.filterRefs(other: Map<Int, List<StrokeRef>>, keep: Boolean) =
        mapNotNull { (page, refs) ->
            val theirs = other[page].orEmpty()
            refs.filter { (it in theirs) == keep }.takeIf { it.isNotEmpty() }?.let { page to it }
        }.toMap()

    private fun InkLayer<S>.keepOnly(other: InkLayer<S>) =
        InkLayer(strokes.filterStrokes(other.strokes, keep = true), erased.filterRefs(other.erased, keep = true))

    private fun InkLayer<S>.minus(other: InkLayer<S>) =
        InkLayer(strokes.filterStrokes(other.strokes, keep = false), erased.filterRefs(other.erased, keep = false))

    private fun needsLabel(node: VersionNode, all: List<VersionNode>): String? {
        if (VersionTree.chain(node, all) != null) return null
        return "Needs " + (VersionTree.blocker(node, all)?.device ?: "another device")
    }

    private fun edgeFor(widthPx: Int, pageAspect: Float) = (widthPx * pageAspect).roundToInt().coerceIn(1, MAX_EDGE_PX)

    /** Saves the current page and releases the document, its bitmaps and any temporary copy. Idempotent. */
    fun close() {
        if (closed) return
        closed = true
        readerOpen.value = null
        exitConcertMode() // "this reader session only": reopening the file must not start hidden and full screen
        saveJob?.cancel()
        idleSave?.cancel()
        // Leaving with unsaved ink keeps it as an unnamed version.
        if (!_draft.value.isEmpty()) saveScope.launch {
            if (!saveDraft(null) && closed) withContext(Dispatchers.Main) {
                if (closed) onBackgroundSaveFailed()
            }
        }
        val loading = loadJob
        loading?.cancel()
        val page = (_state.value as? ReaderState.Ready)?.currentPage?.takeUnless { it == savedPage }
        _state.value = ReaderState.Loading()
        val d = doc
        doc = null
        val copy = copyId
        copyId = null
        val priorClose = closeJob
        closeJob = saveScope.launch {
            priorClose?.join()
            if (page != null) runCatching { onPage(page) }
            loading?.join() // a cancelled load closes what it opened
            // Wait for a render in flight before closing the document under it.
            renderLock.withLock { runCatching { d?.close() } }
            copy?.let { runCatching { releaseCopy(it) } }
        }
        cache.close()
    }

    override fun onCleared() = close()

    companion object {
        const val SAVE_DEBOUNCE_MS = 1_000L
        /** Unsaved ink becomes an unnamed version after this long without drawing (owner decision). */
        const val AUTOSAVE_IDLE_MS = 120_000L
        private const val SHOW_SAVED_TIMEOUT_MS = 2_000L
        private const val TAG = "PdfReader"
        const val MAX_EDGE_PX = 2048
        private const val SQRT_2 = 1.4142135f
        private const val WIDTH_TOLERANCE = 0.02f

        private fun openFileUri(uri: String): ParcelFileDescriptor {
            val path = Uri.parse(uri).takeIf { it.scheme == "file" }?.path
                ?: throw IllegalArgumentException("Not a file URI: $uri")
            return ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }
}
