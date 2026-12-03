package app.stillwater.ui.reader

import android.content.Context
import kotlinx.coroutines.delay
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.clickable
import android.content.ContextWrapper
import android.app.Activity
import android.os.ParcelFileDescriptor
import android.print.PrintManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EditOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stillwater.ingest.AndroidPdfPages
import app.stillwater.core.model.IngestStatus
import app.stillwater.playback.HandleSide
import app.stillwater.playback.PlaybackKeys
import app.stillwater.source.FileCard
import app.stillwater.source.PeerLinks
import app.stillwater.source.OpenTarget
import app.stillwater.ui.concerts.ConcertSetlist
import app.stillwater.source.SourceId
import app.stillwater.ui.ai.ChatAction
import app.stillwater.ui.ai.PdfAttachment
import app.stillwater.ui.appContainer
import app.stillwater.ui.theme.Sw
import app.stillwater.versions.InkLayer
import app.stillwater.versions.InkPageRenderer
import app.stillwater.versions.StrokeRef
import app.stillwater.versions.InkStroke
import app.stillwater.versions.VersionNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileNotFoundException

/** Not resolved yet, resolved to a PDF, or not openable here. */
private sealed interface Opening {
    data object Pending : Opening
    data class Found(val target: OpenTarget.Pdf) : Opening
    data object Unavailable : Opening
}

/** Reads a PDF page by page: vertical scroll, pinch to zoom (1×–4×), reopens where it was left. */
@Composable
fun PdfReaderScreen(
    source: SourceId,
    fileId: String,
    onBack: () -> Unit,
    /** A peer's PDF only: the explicit per-item "Download to this device". */
    onDownload: (() -> Unit)? = null,
    onChat: ((PdfAttachment?) -> Unit)? = null,
    onOpenRecording: ((FileCard) -> Unit)? = null,
    /** Opens one of this device's files as the library would (e.g. a converted MusicXML draft). */
    onOpenFile: ((String) -> Unit)? = null,
    handleSystemBack: Boolean = true,
    /** Playing a concert (#28); null when reading or practising. */
    setlist: ConcertSetlist? = null,
) {
    val container = appContainer()
    val actions: @Composable () -> Unit = {
        if (source is SourceId.Peer && onDownload != null) DownloadAction(source, fileId, onDownload)
    }
    val beforeOpen: @Composable () -> Unit = {
        actions()
        onChat?.let { openChat -> ChatAction { openChat(null) } }
    }
    val opening by produceState<Opening>(Opening.Pending, source, fileId) {
        value = when (val t = container.sources.source(source)?.open(fileId)) {
            is OpenTarget.Pdf -> Opening.Found(t)
            else -> Opening.Unavailable
        }
    }
    when (val o = opening) {
        Opening.Pending -> ReaderFrame(title = "", pageLabel = null, onBack = onBack, actions = beforeOpen) { Centered { Spinner() } }
        Opening.Unavailable -> ReaderFrame(title = "", pageLabel = null, onBack = onBack, actions = beforeOpen) {
            ReaderError(ReaderState.Error("This file is not available", canRetry = false), onRetry = {})
        }
        is Opening.Found -> Reader(source, fileId, o.target, onBack, actions, onChat, onOpenRecording, handleSystemBack, onOpenFile, setlist)
    }
}

/** Download, then "Downloading…" / "Downloaded" once this device has its own copy (as in the player). */
@Composable
internal fun DownloadAction(peer: SourceId.Peer, fileId: String, onDownload: () -> Unit) {
    val container = appContainer()
    val copyFlow = remember(peer, fileId) { container.localLibrary.copyOf(PeerLinks.provenance(peer.peerId, fileId)) }
    val copy by copyFlow.collectAsStateWithLifecycle(initialValue = null)
    val c = copy
    when {
        c == null -> TextButton(onClick = onDownload) {
            Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
            Text("Download to this device", Modifier.padding(start = 6.dp))
        }
        c.status == IngestStatus.FAILED -> TextButton(onClick = { container.appScope.launch { container.localLibrary.retry(c.id) } }) {
            Text("Retry download")
        }
        c.status == IngestStatus.READY -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
            Icon(Icons.Rounded.DownloadDone, null, Modifier.size(18.dp), tint = Sw.TextDim)
            Text("Downloaded", color = Sw.TextDim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 6.dp))
        }
        else -> Text(
            c.progress?.let { "Downloading ${(it * 100).toInt()}%" } ?: "Downloading…",
            color = Sw.TextDim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

@Composable
private fun Reader(
    source: SourceId, fileId: String, target: OpenTarget.Pdf, onBack: () -> Unit,
    actions: @Composable () -> Unit, onChat: ((PdfAttachment?) -> Unit)?,
    onOpenRecording: ((FileCard) -> Unit)?,
    handleSystemBack: Boolean,
    onOpenFile: ((String) -> Unit)?,
    setlist: ConcertSetlist?,
) {
    val container = appContainer()
    val context = LocalContext.current.applicationContext
    val local = source == SourceId.ThisDevice
    // One ViewModel per file: it survives activity recreation; closing the reader releases its
    // document (and a peer PDF's temporary copy), and coming back to the file reopens it.
    val vm: PdfReaderViewModel<InkStroke> = viewModel(key = "reader-$source-$fileId") {
        // Saved ink is drawn into page bitmaps off the main thread, with its own renderer.
        val pageInk = AndroidInkCanvas()
        PdfReaderViewModel(
            target = target,
            pages = AndroidPdfPages(),
            onPage = { page ->
                when (source) {
                    SourceId.ThisDevice -> container.localLibrary.setLastPage(fileId, page)
                    // A peer's PDF keeps its page here, under the peer's key, like a video's position.
                    is SourceId.Peer -> container.playback.save(PlaybackKeys.peer(source.peerId, fileId), page.toLong(), null)
                }
            },
            openFd = { uri -> openForReading(context, uri) },
            saveScope = container.appScope,
            fetchCopy = container.peerViewCache::fetch,
            releaseCopy = container.peerViewCache::release,
            fileId = fileId,
            versions = when (source) {
                SourceId.ThisDevice -> container.localVersions
                is SourceId.Peer -> container.peerVersions.reader(source.peerId)
            },
            renderer = InkPageRenderer(container.inkStore) { canvas, strokes -> pageInk.draw(canvas, strokes, canvas.width.toFloat()) },
            onBackgroundSaveFailed = {
                Toast.makeText(context, "Couldn't save your drawing. Reopen the score to retry.", Toast.LENGTH_LONG).show()
            },
        )
    }
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(vm) {
        vm.reopen(target)
        onDispose { if (activity?.isChangingConfigurations != true) vm.close() }
    }
    val ink = remember { AndroidInkCanvas() }
    val recordingError by container.scoreRecorder.message.collectAsStateWithLifecycle()
    val scoreFlow = remember(fileId, local) { if (local) container.localLibrary.video(fileId) else flowOf(null) }
    val score by scoreFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val recordings = remember(fileId) { container.versionDao.observeRecordings(fileId) }
    val aiOn by container.aiSettings.enabled.collectAsStateWithLifecycle()
    // Music tools unless the file was marked as a book, programme or other PDF (#65).
    val music = app.stillwater.core.model.ContentRole.isMusic(score?.role)
    val playerPrefs by container.playerPrefs.value.collectAsStateWithLifecycle()
    val voiceState by container.modelStore.state(app.stillwater.ai.models.UseCase.READ_ALOUD).collectAsStateWithLifecycle()
    val speech by container.aiSettings.speech.collectAsStateWithLifecycle()
    val readAloud = remember(vm) {
        PdfReadAloud(
            scope, app.stillwater.ai.speech.SpeakerSource { voice, block -> container.localReadAloud.withSpeaker(voice, block) },
            pageCount = { vm.pageCount }, pageText = vm::pageText,
        )
    }
    val readAloudOffered = app.stillwater.core.model.ContentRole.isReadable(score?.role) &&
        pdfReadAloudOffered(aiOn, voiceState is app.stillwater.ai.models.ModelState.Ready)
    // The MusicXML converted from this score and its map of the pages, for playing along (#75). Looked for again
    // when the reader comes back and after a conversion.
    var linkRefresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { linkRefresh++ }
    val linkedScore by produceState<app.stillwater.score.LinkedScore?>(null, fileId, local, linkRefresh) {
        if (local) runCatching { container.playAlongSources.forSource(fileId) }.getOrNull()?.let { value = it }
    }
    ReaderContent(
        vm, target.title, ink.takeIf { local }, onBack, actions, onChat,
        readAloud = readAloud.takeIf { readAloudOffered }, readAloudVoice = speech.onDeviceVoice,
        swapPageTurn = playerPrefs.swapPageTurn,
        layoutKey = "$source:$fileId",
        linkedScore = linkedScore,
        handleSide = playerPrefs.toolbarHandle,
        handleSystemBack = handleSystemBack,
        recordingMessage = recordingError?.text?.takeIf { local && recordingError?.scoreId == fileId },
        record = { if (local) StopRecordingAction(container.scoreRecorder, fileId) },
        recordOptions = if (local) {
            { dismiss -> RecordOptionsDialog(container, fileId, score, dismiss) }
        } else null,
        recordingIndicator = { if (local) ScoreRecordingIndicator(container.scoreRecorder, fileId) },
        recordings = if (local && music && onOpenRecording != null) {
            { dismiss ->
                ScoreRecordingsDialog(recordings, onDismiss = dismiss, onOpen = { id ->
                    scope.launch {
                        val card = container.sources.source(SourceId.ThisDevice)?.file(id)?.first()?.card
                        if (card != null) vm.requestLeave { onOpenRecording(card) }
                    }
                })
            }
        } else null,
        concertAvailable = music,
        setlist = setlist,
        convertScore = if (local && music && aiOn) {
            { page, dismiss ->
                ConvertScoreDialog(
                    target.title, vm.pageCount, page,
                    findConnection = container.scoreConversions::connection,
                    convert = { pages, onProgress ->
                        container.scoreConversions.convertAndSave(target.title, fileId, score?.folderId, pages.size, render = { i ->
                            vm.renderForScore(pages[i]) ?: throw app.stillwater.ai.provider.AiProviderException("The score closed before it was read.")
                        }, onProgress = onProgress, sourcePages = pages)
                    },
                    onDismiss = { dismiss(); linkRefresh++ },
                    awaitReady = container.scoreConversions::awaitReady,
                    openFile = onOpenFile,
                )
            }
        } else null,
    )
}

/**
 * The open reader: top bar (version picker, drawing), the ink toolbar and the pages. Generic in the stroke type
 * so screenshots and tests can pass a fake [ink].
 */
@Composable
internal fun <S> ReaderContent(
    vm: PdfReaderViewModel<S>,
    title: String,
    ink: InkCanvas<S>?,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    onChat: ((PdfAttachment?) -> Unit)? = null,
    handleSystemBack: Boolean = true,
    recordingMessage: String? = null,
    record: @Composable () -> Unit = {},
    recordingIndicator: @Composable () -> Unit = {},
    recordings: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
    /** The recording options (sound check, quality, input), opened from the Reader options menu. */
    recordOptions: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
    concertAvailable: Boolean = true,
    convertScore: (@Composable (currentPage: Int, dismiss: () -> Unit) -> Unit)? = null,
    swapPageTurn: Boolean = false,
    handleSide: HandleSide = HandleSide.RIGHT,
    /** Offers "Read aloud" in the menu when non-null ([pdfReadAloudOffered]); [readAloudVoice] is the Kokoro voice. */
    readAloud: PdfReadAloud? = null,
    readAloudVoice: String = "",
    /** Identifies this score for its remembered half-page dividers. */
    layoutKey: String = "",
    /** The MusicXML converted from this score (and its page map): the play bar and play-along (#75). */
    linkedScore: app.stillwater.score.LinkedScore? = null,
    /** Playing a concert (#28): always in Concert Mode, with the piece controls; leaving it ends the concert. */
    setlist: ConcertSetlist? = null,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val pageJumps by vm.pageJumps.collectAsStateWithLifecycle()
    val versions by vm.versionList.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val needs by vm.needs.collectAsStateWithLifecycle()
    val inkLoading by vm.inkLoading.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()
    val saveError by vm.saveError.collectAsStateWithLifecycle()
    // Going to the background may be the last chance: keep unsaved ink as a version.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.flushDraft() }
    var toolbarOpen by rememberSaveable { mutableStateOf(false) }
    val toolbar = InkToolbarState(toolbarOpen)
    var tool by rememberSaveable { mutableStateOf(InkTool.PEN_BLACK) }
    val context = LocalContext.current
    val eraserPrefs = remember { EraserPrefs(context) }
    val eraserMode by eraserPrefs.mode.collectAsStateWithLifecycle()
    val eraserSize by eraserPrefs.size.collectAsStateWithLifecycle()
    val layoutPrefs = remember(layoutKey) { ReaderLayoutPrefs(context, layoutKey) }
    val readingMode by layoutPrefs.mode.collectAsStateWithLifecycle()
    val dividers by layoutPrefs.dividers.collectAsStateWithLifecycle()
    var options by remember { mutableStateOf(false) }
    var showRecordings by rememberSaveable { mutableStateOf(false) }
    var showRecordOptions by rememberSaveable { mutableStateOf(false) }
    var showConvert by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    val ready = state as? ReaderState.Ready
    val pageVisit by vm.pageVisit.collectAsStateWithLifecycle()
    DisposableEffect(readAloud) { onDispose { readAloud?.stop() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { readAloud?.stop() }
    val concert by vm.concertMode.collectAsStateWithLifecycle()
    val concertControls by vm.concertControlsShown.collectAsStateWithLifecycle()
    val leave = { vm.requestLeave(onBack) }
    BackHandler(enabled = handleSystemBack && !draft.isEmpty(), onBack = leave)
    // A concert's piece opens in Concert Mode, at page one (#77).
    LaunchedEffect(vm, setlist != null) { if (setlist != null) vm.enterConcertMode() }
    val endConcertMode: () -> Unit = setlist?.onEnd ?: vm::exitConcertMode
    // Registered last, so it wins: back leaves Concert Mode before anything else.
    BackHandler(enabled = handleSystemBack && concert) {
        if (setlist == null) vm.backInConcertMode()
        else if (concertControls) vm.hideConcertControls() else setlist.onEnd()
    }
    ConcertModeWindow(concert)
    // A version whose base can't be shown can't be drawn on either; Concert Mode never draws.
    val drawing = inkActive(ink != null, vm.canDraw, toolbar, needs != null, inkLoading, concert)
    val handles = handleVisible(ink != null, vm.canDraw, needs != null, concert)
    // Playing along with the converted MusicXML (#75): the play bar is out while practising, not in Concert Mode or
    // while drawing; the original page stays the default view.
    val playPrefs = remember(layoutKey) { PlayAlongPrefs(context.applicationContext, layoutKey) }
    val playAlong = rememberPlayAlong(linkedScore, playPrefs)
    val barShown by playPrefs.barShown.collectAsStateWithLifecycle()
    val scoreView by playPrefs.view.collectAsStateWithLifecycle()
    val trackingMode by playPrefs.tracking.collectAsStateWithLifecycle()
    val showBar = playAlong != null && barShown && !concert && !drawing
    val showMusicXml = playAlong != null && scoreView == ScoreView.MUSICXML && !concert && !drawing

    ReaderFrame(
        title = title,
        pageLabel = ready?.let { "Page ${it.currentPage + 1} of ${it.pageCount}" },
        onBack = leave,
        concert = concert,
        concertControlsShown = concertControls,
        onShowConcertControls = vm::showConcertControls,
        onHideConcertControls = vm::hideConcertControls,
        onExitConcert = endConcertMode,
        setlist = setlist,
        actions = {
            record()
            if (vm.canDraw || versions.isNotEmpty()) VersionPicker(versions, selected, onSelect = vm::select)
            if (ink != null && vm.canDraw) {
                IconToggleButton(
                    checked = toolbarOpen, enabled = needs == null,
                    onCheckedChange = { on -> toolbarOpen = if (on) toolbar.opened().open else toolbar.closed().open },
                ) { Icon(if (toolbarOpen) Icons.Rounded.EditOff else Icons.Rounded.Edit, if (toolbarOpen) "Stop drawing" else "Draw") }
            }
            Box {
                IconButton(onClick = { options = true }) { Icon(Icons.Rounded.MoreVert, "Reader options") }
                DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                    DropdownMenuItem(
                        text = { Text("Print") },
                        enabled = ready != null && needs == null && !inkLoading,
                        onClick = {
                            options = false
                            vm.printSelection(title)?.let { selected ->
                                context.getSystemService(PrintManager::class.java)
                                    ?.print(selected.name, VersionPrintAdapter(context, selected), null)
                            }
                        },
                    )
                    ReadingMode.entries.forEach { m ->
                        DropdownMenuItem(
                            text = { Text(if (m == ReadingMode.TWO_UP) "Two pages (landscape)" else m.label) },
                            trailingIcon = { if (m == readingMode) Icon(Icons.Rounded.Check, "Selected", tint = Sw.Accent) },
                            onClick = { options = false; layoutPrefs.setMode(m) },
                        )
                    }
                    if (concertAvailable && setlist == null) DropdownMenuItem(
                        text = { Text("Concert Mode") },
                        enabled = ready != null,
                        onClick = { options = false; vm.enterConcertMode() },
                    )
                    if (readAloud != null) {
                        DropdownMenuItem(
                            text = { Text("Read aloud") },
                            enabled = ready != null && needs == null,
                            onClick = { options = false; ready?.let { readAloud.start(it.currentPage, readAloudVoice) } },
                        )
                    }
                    if (recordOptions != null) {
                        DropdownMenuItem(
                            text = { Text("Record this score\u2026") },
                            enabled = ready != null,
                            onClick = { options = false; showRecordOptions = true },
                        )
                    }
                    if (recordings != null) {
                        DropdownMenuItem(
                            text = { Text("Recordings of this score") },
                            onClick = { options = false; showRecordings = true },
                        )
                    }
                    if (playAlong != null && !barShown) {
                        DropdownMenuItem(
                            text = { Text("Play along (MusicXML)") },
                            onClick = { options = false; playPrefs.setBarShown(true) },
                        )
                    }
                    if (convertScore != null) {
                        DropdownMenuItem(
                            text = { Text("Convert to MusicXML…") },
                            enabled = ready != null,
                            onClick = { options = false; showConvert = true },
                        )
                    }
                }
            }
            actions()
            onChat?.let { openChat ->
                ChatAction {
                    val page = ready?.currentPage
                    openChat(page?.let { index -> PdfAttachment(index + 1) { vm.renderForAi(index) } })
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            if (!concert) recordingIndicator()
            if (readAloud != null && !concert) ReadAloudBar(readAloud)
            recordingMessage?.takeIf { !concert }?.let {
                Text(it, color = Sw.Danger, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            saveError?.takeIf { !concert }?.let {
                Row(
                    Modifier.fillMaxWidth().background(Sw.Card).padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.ErrorOutline, null, tint = Sw.Danger, modifier = Modifier.size(18.dp))
                    Text(it, color = Sw.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    TextButton(onClick = vm::retrySave) { Text("Retry") }
                }
            }
            needs?.takeIf { !concert }?.let {
                Text(
                    "$it to show this version's ink", color = Sw.TextDim, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().background(Sw.Card).padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (showMusicXml && playAlong != null) MusicXmlPane(playAlong) else when (val s = state) {
                    is ReaderState.Loading -> Centered { Spinner(s.progress) }
                    is ReaderState.Error -> ReaderError(s, onRetry = vm::retry)
                    is ReaderState.Ready -> when {
                        needs != null -> Unit
                        inkLoading || pageVisit == null -> Centered { Spinner() }
                        // Laid out again when the page moves by itself (Concert Mode starts at page one, #77).
                        else -> key(pageVisit, pageJumps) {
                            Pages(vm, s, selected, draft, ink?.let { PageInk(it, drawing, fingerDraws = toolbarOpen, tool = tool, eraserMode = eraserMode, eraserRadius = eraserSize.radius) }, swapPageTurn,
                                readingMode, dividers, layoutPrefs::setDivider,
                                playAlong?.overlay(taps = showBar), playAlong?.follow,
                                onEdge = setlist?.takeIf { concert }?.onEdgeTurn)
                        }
                    }
                }
                // Floats over the pages (never in the Column flow), so showing it can't move, resize or rezoom them.
                if (drawing) {
                    Surface(
                        Modifier.align(Alignment.TopCenter).padding(top = 8.dp, start = 24.dp, end = 24.dp),
                        shape = RoundedCornerShape(16.dp), color = Sw.Card, shadowElevation = 8.dp,
                    ) {
                        InkToolbar(
                            tool = tool, onTool = { tool = it },
                            eraserMode = eraserMode, eraserSize = eraserSize, onEraserMode = eraserPrefs::setMode, onEraserSize = eraserPrefs::setSize,
                            canUndo = canUndo, canRedo = canRedo, canSave = !draft.isEmpty(),
                            onUndo = vm::undo, onRedo = vm::redo, onSave = { naming = true; vm.holdAutosave(true) },
                            onCollapse = { toolbarOpen = toolbar.closed().open },
                        )
                    }
                }
                if (handles) {
                    if (handleSide.left) ToolbarHandle(left = true, open = toolbarOpen) { toolbarOpen = toolbar.toggled().open }
                    if (handleSide.right) ToolbarHandle(left = false, open = toolbarOpen) { toolbarOpen = toolbar.toggled().open }
                }
            }
            if (showBar && playAlong != null) {
                PlayAlongBar(
                    playAlong.session, playAlong.position,
                    tracking = trackingMode, onTracking = playPrefs::setTracking,
                    view = scoreView, onView = playPrefs::setView,
                    onChoose = playAlong.choose,
                    onPlayPause = {
                        if (!playAlong.session.playPause()) Toast.makeText(context, "Nothing to play here", Toast.LENGTH_SHORT).show()
                    },
                    onClose = { playAlong.session.stop(); playPrefs.setBarShown(false) },
                    notice = remember(playAlong) { playAlong.notice() },
                )
            }
        }
    }
    if (showRecordings) recordings?.invoke { showRecordings = false }
    if (showRecordOptions) recordOptions?.invoke { showRecordOptions = false }
    if (showConvert && ready != null) convertScore?.invoke(ready.currentPage) { showConvert = false }
    if (naming) {
        SaveVersionDialog(
            onSave = { name -> naming = false; vm.saveVersion(name); vm.holdAutosave(false) },
            onDismiss = { naming = false; vm.holdAutosave(false) },
        )
    }
}

/** What the pages need to show and take ink. */
internal class PageInk<S>(val canvas: InkCanvas<S>, val input: Boolean, val fingerDraws: Boolean, val tool: InkTool, val eraserMode: EraserMode, val eraserRadius: Float)

/** Top bar in the player's style, then the content. */
@Composable
internal fun ReaderFrame(
    title: String,
    pageLabel: String?,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    concert: Boolean = false,
    concertControlsShown: Boolean = false,
    onShowConcertControls: () -> Unit = {},
    onHideConcertControls: () -> Unit = {},
    onExitConcert: () -> Unit = {},
    setlist: ConcertSetlist? = null,
    content: @Composable () -> Unit,
) {
    Surface(color = Sw.Content, contentColor = Sw.Text, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints {
            val compact = maxWidth < 560.dp
            Column(Modifier.fillMaxSize()) {
                if (!concert) Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Text(
                        title, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (pageLabel != null) {
                        Text(pageLabel, color = Sw.TextDim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp))
                    }
                    if (!compact) actions()
                }
                if (compact && !concert) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { actions() }
                }
                // The content stays in this slot in both modes, so the page and zoom survive the switch.
                Box(Modifier.fillMaxSize()) {
                    content()
                    if (concert) ConcertEdge(title, concertControlsShown, onShowConcertControls, onHideConcertControls, onExitConcert, setlist)
                }
            }
        }
    }
}

/** The pages in the chosen layout: continuous scroll, or turns by half pages / spreads (see [PagedPages]). */
@Composable
private fun <S> Pages(
    vm: PdfReaderViewModel<S>, ready: ReaderState.Ready, version: VersionNode?, draft: InkLayer<S>, ink: PageInk<S>?,
    swapPageTurn: Boolean, chosen: ReadingMode, dividers: HalfDividers, onDivider: (Int, Float) -> Unit,
    overlay: PageOverlay? = null, follow: androidx.compose.runtime.State<FollowRequest?>? = null,
    onEdge: ((forward: Boolean, page: Int, pageCount: Int) -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Two pages need a landscape (or unfolded) screen; otherwise it scrolls.
        when (val mode = effectiveMode(chosen, constraints.maxWidth, constraints.maxHeight)) {
            ReadingMode.SCROLL -> ScrollPages(vm, ready, version, draft, ink, swapPageTurn, overlay, follow, onEdge)
            else -> PagedPages(vm, ready, version, draft, ink, swapPageTurn, mode, dividers, overlay, follow, onEdge, onDivider)
        }
    }
}

@Composable
private fun <S> ScrollPages(
    vm: PdfReaderViewModel<S>, ready: ReaderState.Ready, version: VersionNode?, draft: InkLayer<S>, ink: PageInk<S>?,
    swapPageTurn: Boolean, overlay: PageOverlay? = null, follow: androidx.compose.runtime.State<FollowRequest?>? = null,
    onEdge: ((forward: Boolean, page: Int, pageCount: Int) -> Unit)? = null,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = ready.currentPage)
    val current by remember(list) { derivedStateOf { pageInView(list, ready.pageCount) } }
    LaunchedEffect(list) {
        snapshotFlow { current }.distinctUntilChanged().collect { vm.onPageVisible(it) }
    }
    // Playing along: scroll on to the page the music has reached (forwards only, unless a start was chosen).
    val request = follow?.value
    LaunchedEffect(request) {
        val r = request ?: return@LaunchedEffect
        PlayAlongFollow.turnFor(PageSequencer(ready.pageCount, ReadingMode.SCROLL), pageInView(list, ready.pageCount), r.page, r.y, HalfDividers.None, r.jump)
            ?.let { list.animateScrollToItem(it) }
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Sw.Rail)
            .pageTurnKeys(
                ready.pageCount, swapPageTurn, current = { pageInView(list, ready.pageCount) }, goTo = list::showPage,
                onEdge = onEdge?.let { edge -> { turn, from -> edge(turn == PageTurn.NEXT, from, ready.pageCount) } },
            ),
    ) {
        val widthPx = constraints.maxWidth
        val zoom = rememberTransformableState { _, zoomChange, pan, _ ->
            scale = (scale * zoomChange).coerceIn(1f, 4f)
            val maxX = (scale - 1f) * widthPx / 2f
            offsetX = (offsetX + pan.x).coerceIn(-maxX, maxX)
            // Vertical drags while zoomed still move through the document.
            if (scale > 1f) list.dispatchRawDelta(-pan.y / scale)
        }
        LazyColumn(
            state = list,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
            modifier = Modifier.fillMaxSize()
                // Pinch zooms the rendered bitmaps (no re-render); one-finger pans only once zoomed.
                .transformable(zoom, canPan = { scale > 1f })
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offsetX },
        ) {
            items(ready.pageCount) { index ->
                Page(vm, index, widthPx, version, draft.strokes[index].orEmpty(), draft.erased[index].orEmpty(), ink, overlay)
            }
        }
    }
}

/** The page at the top of the screen (the next one once it's mostly scrolled past); the last at the end. */
private fun pageInView(list: LazyListState, pageCount: Int): Int {
    if (!list.canScrollForward && list.layoutInfo.totalItemsCount > 0 && list.canScrollBackward) return pageCount - 1
    val first = list.layoutInfo.visibleItemsInfo.firstOrNull() ?: return list.firstVisibleItemIndex
    return if (list.firstVisibleItemScrollOffset > first.size / 2) first.index + 1 else first.index
}

/** A displayed page and the version whose ink is in it. */
private class Shown(val page: PdfReaderViewModel.PageLease, val version: VersionNode?)

@Composable
internal fun <S> Page(
    vm: PdfReaderViewModel<S>, index: Int, widthPx: Int, version: VersionNode?, draft: List<S>, erased: List<StrokeRef>,
    ink: PageInk<S>?,
    playOverlay: PageOverlay? = null,
    retryAlignment: Alignment? = null,
    retry: androidx.compose.runtime.MutableIntState = remember { mutableIntStateOf(0) },
) = key(index, widthPx) {
    var shown by remember { mutableStateOf<Shown?>(null) }
    var failed by remember { mutableStateOf(false) }
    // A new version (e.g. the draft just saved) keeps the old picture up until the new one is ready.
    LaunchedEffect(version?.id, erased, retry.intValue) {
        failed = false
        val page = try {
            vm.acquirePage(index, widthPx, version, erased)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("StillwaterPdfReader", "Couldn't render page ${index + 1}", e)
            failed = true
            return@LaunchedEffect
        }
        val old = shown
        shown = Shown(page, version)
        try {
            if (old != null) { withFrameNanos {}; withFrameNanos {} } // drawn the new one at least once
        } finally {
            old?.page?.close()
        }
    }
    DisposableEffect(Unit) { onDispose { shown?.page?.close() } }

    // Until the picture catches up with the version, keep drawing the ink that went into it.
    val current = shown
    val upToDate = current == null || current.version?.id == version?.id
    var carried by remember { mutableStateOf(emptyList<S>()) }
    if (upToDate) SideEffect { carried = draft }
    val overlay = if (upToDate) draft else carried + draft.filterNot { d -> carried.any { it === d } }

    val ratio = current?.page?.bitmap?.let { it.width.toFloat() / it.height } ?: (1f / 1.4142f)
    Box(Modifier.fillMaxWidth().aspectRatio(ratio)) {
        if (current != null) {
            Image(current.page.bitmap.asImageBitmap(), contentDescription = "Page ${index + 1}", modifier = Modifier.fillMaxSize())
        } else {
            // A sheet of paper until it renders (A4 proportions).
            Box(Modifier.fillMaxSize().background(Color.White /* paper, not a theme colour */))
        }
        if (ink != null && overlay.isNotEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                drawIntoCanvas { ink.canvas.draw(it.nativeCanvas, overlay, size.width) }
            }
        }
        // The play-along cursor or marker (#75), in the same page fractions as ink; under the ink input.
        if (playOverlay != null) PageOverlayLayer(playOverlay, index)
        if (ink != null && ink.input && current != null) {
            ink.canvas.Input(
                tool = ink.tool, fingerDraws = ink.fingerDraws,
                onStroke = { vm.addStroke(index, it) },
                onErase = { x, y ->
                    when (ink.eraserMode) {
                        EraserMode.STROKE -> vm.erase(index) { s -> ink.canvas.hits(s, x, y, STROKE_ERASER_RADIUS) }
                        EraserMode.PARTIAL -> vm.erasePart(index) { s -> ink.canvas.splitOutside(s, x, y, ink.eraserRadius) }
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onEraseGesture = vm::eraseGesture,
            )
        }
        if (failed) {
            val alignment = retryAlignment ?: if (current == null) Alignment.Center else Alignment.BottomCenter
            Surface(
                modifier = Modifier.align(alignment).padding(8.dp),
                color = Sw.Card,
                shape = MaterialTheme.shapes.medium,
            ) {
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ErrorOutline, "Couldn't show page ${index + 1}", tint = Sw.Danger)
                    TextButton(onClick = { retry.intValue++ }) { Text("Retry page") }
                }
            }
        }
    }
}

@Composable
private fun ReaderError(error: ReaderState.Error, onRetry: () -> Unit) = Centered {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = Sw.Danger, modifier = Modifier.size(36.dp))
        Text(error.message, color = Sw.Text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        if (error.canRetry) TextButton(onClick = onRetry) { Text("Try again") }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }

/** Indeterminate, or filling up while a peer's PDF is copied over. */
@Composable
private fun Spinner(progress: Float? = null) {
    if (progress == null) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
    } else {
        CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
    }
}

/** file:// paths directly; content:// (a linked file) through the resolver. */
private fun openForReading(context: Context, uri: String): ParcelFileDescriptor {
    val u = uri.toUri()
    return if (u.scheme == "file") {
        ParcelFileDescriptor.open(File(requireNotNull(u.path)), ParcelFileDescriptor.MODE_READ_ONLY)
    } else {
        context.contentResolver.openFileDescriptor(u, "r") ?: throw FileNotFoundException("Can't read $uri")
    }
}

/** How long the controls summoned in Concert Mode stay before hiding again. */
internal const val CONCERT_CONTROLS_MS = 5_000L

/** The only chrome in Concert Mode: a small handle on the top edge that brings the controls back for a moment. */
@Composable
private fun BoxScope.ConcertEdge(
    title: String, shown: Boolean, onShow: () -> Unit, onHide: () -> Unit, onExit: () -> Unit,
    setlist: ConcertSetlist? = null,
) {
    LaunchedEffect(shown) {
        if (shown) { delay(CONCERT_CONTROLS_MS); onHide() }
    }
    if (shown && setlist != null) {
        app.stillwater.ui.concerts.SetlistControls(title, setlist, Modifier.align(Alignment.TopCenter))
    } else if (shown) {
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Sw.Card).padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, color = Sw.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = onExit) { Text("Exit Concert Mode") }
        }
    } else {
        Box(
            Modifier.align(Alignment.TopCenter).size(width = 120.dp, height = 28.dp)
                .clickable(onClickLabel = "Show controls", onClick = onShow),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(Modifier.padding(top = 6.dp).size(width = 40.dp, height = 4.dp).background(Sw.TextDim.copy(alpha = 0.35f), RoundedCornerShape(2.dp)))
        }
    }
}

/** Concert Mode on the window: system bars hidden (swipe from the edge shows them briefly) and the screen kept on. */
@Composable
private fun ConcertModeWindow(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on, view) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
    app.stillwater.ui.SystemBars(hidden = on)
}

/** What is being read, with play/pause, speed, next page and stop; or why reading isn't possible. */
@Composable
internal fun ReadAloudBar(readAloud: PdfReadAloud) {
    val s by readAloud.state.collectAsStateWithLifecycle()
    if (s.phase == ReadAloudPhase.IDLE) return
    Column(Modifier.fillMaxWidth().background(Sw.Card).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 2.dp)) {
        when (s.phase) {
            ReadAloudPhase.NO_TEXT, ReadAloudPhase.UNSUPPORTED, ReadAloudPhase.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.message.orEmpty(), color = Sw.TextDim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = readAloud::stop) { Text("Dismiss") }
            }
            else -> {
                Text(
                    if (s.phase == ReadAloudPhase.LOADING) "Getting ready to read…" else s.sentence,
                    color = Sw.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 3,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = readAloud::toggle, enabled = s.phase != ReadAloudPhase.LOADING) {
                        if (s.phase == ReadAloudPhase.PAUSED) Icon(Icons.Rounded.PlayArrow, "Resume reading")
                        else Icon(Icons.Rounded.Pause, "Pause reading")
                    }
                    IconButton(onClick = readAloud::skipToNextPage, enabled = s.phase != ReadAloudPhase.LOADING) {
                        Icon(Icons.Rounded.SkipNext, "Read next page")
                    }
                    TextButton(onClick = {
                        val i = READ_ALOUD_SPEEDS.indexOf(s.speed)
                        readAloud.setSpeed(READ_ALOUD_SPEEDS[(i + 1) % READ_ALOUD_SPEEDS.size])
                    }) { Text("${"%.2f".format(s.speed).trimEnd('0').trimEnd('.')}×") }
                    Text("Page ${s.page + 1}", color = Sw.TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = readAloud::stop) { Icon(Icons.Rounded.Stop, "Stop reading") }
                }
            }
        }
    }
}
