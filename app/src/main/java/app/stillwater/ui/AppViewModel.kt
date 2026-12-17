package app.stillwater.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stillwater.AppContainer
import app.stillwater.data.local.FolderFilter
import app.stillwater.data.local.FolderOverview
import app.stillwater.ingest.IngestRequest
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import app.stillwater.source.FileCard
import app.stillwater.source.OpenTarget
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Library : Screen
    /** [queue]: ids of the list it was opened from, for "play next". */
    data class Player(val source: SourceId, val videoId: String, val queue: List<String> = emptyList()) : Screen
    /** The in-app PDF reader; with [run], a concert's piece in Concert Mode (#28). */
    data class Reader(val source: SourceId, val fileId: String, val run: app.stillwater.concerts.ConcertRun? = null) : Screen
    /** A Markdown note. */
    data class Note(val source: SourceId, val fileId: String) : Screen
    /** A MusicXML score shown in the app, when no notation app can open it (#48). */
    data class Score(val fileId: String, val run: app.stillwater.concerts.ConcertRun? = null) : Screen
    /** A photo or other image on this device, shown in the app (#7), with play-along for sheet music (#75). */
    data class Image(val fileId: String) : Screen
    /** Settings; [page] opens a specific page (null: the one last viewed). */
    data class Settings(val page: app.stillwater.ui.settings.SettingsPage? = null) : Screen
    data object Downloads : Screen
    data object Storage : Screen
    /** This device's concerts, upcoming and past (#28, #64). */
    data object Concerts : Screen
    /** A concert's programme editor. */
    data class Concert(val id: Long) : Screen
}

/** Where the player sends an item that turned out not to be a video once it was added. */
enum class PlayerReroute {
    /** Replace the player with the PDF reader. */
    Reader,
    /** Leave the player and open the item again by its kind. */
    Reopen,
}

/**
 * Items still arriving are shown in the player (they're typed VIDEO until probed). Once [card] is
 * READY its real kind is known: null keeps it in the player, otherwise where it belongs.
 */
/** Images the in-app viewer shows (what Android decodes everywhere); other types still need Open with. */
fun isViewableImage(mimeType: String?): Boolean =
    mimeType?.lowercase() in setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif", "image/bmp")

fun playerReroute(card: FileCard): PlayerReroute? = when {
    card.status != IngestStatus.READY -> null
    card.kind == FileKind.VIDEO -> null
    card.kind == FileKind.PDF -> PlayerReroute.Reader
    else -> PlayerReroute.Reopen
}

/** One-shot requests from the view model to the activity. */
sealed interface UiEvent {
    /** "Open with": let the person choose another app for a file (Android's chooser, never automatic). */
    data class OpenWith(val target: OpenTarget.External) : UiEvent

    /** "Share…": Android's chooser with these files (only ever on request). */
    data class Share(val files: List<OpenTarget.External>) : UiEvent

    /** "Save a copy…": open the system "save as" picker for [fileId] with this name and type. */
    data class SaveCopy(val fileId: String, val suggestedName: String, val mimeType: String) : UiEvent
}

/**
 * Asked before sharing scores that have recordings: audio is never included silently (owner-confirmed).
 * [fileIds] are the files the person selected; [recordingIds] their linked recordings.
 */
data class SharePrompt(val fileIds: List<String>, val recordingIds: List<String>) {
    val recordingCount get() = recordingIds.size
    val scoreOnlyLabel get() = if (fileIds.size == 1) "Share the score only" else "Share the scores only"
    val withRecordingsLabel get() = (if (fileIds.size == 1) "Score and its " else "Scores and their ") +
        (if (recordingCount == 1) "recording" else "$recordingCount recordings")
}

data class PickedFile(val uri: String, val displayName: String?, val size: Long? = null)

/** What a pasted link is, fetched as the user types (MeTube-style preview). */
sealed interface LinkPreview {
    data object Idle : LinkPreview
    data class Loading(val url: String) : LinkPreview
    data class Ready(
        val url: String,
        val info: app.stillwater.extract.LinkInfo,
        /** Single video already in the library (from this link or its canonical page). */
        val existing: app.stillwater.data.local.LocalFile? = null,
        /** Playlist entries already in the library; they're skipped when adding. */
        val alreadyHave: Set<String> = emptySet(),
    ) : LinkPreview
    data class Failed(val url: String, val message: String) : LinkPreview
}

/** Shell-level state: navigation, selected source/folder/search, and library actions. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(
    private val c: AppContainer,
    /** Today, for what counts as a past concert; tests inject it. */
    private val today: () -> java.time.LocalDate = java.time.LocalDate::now,
) : ViewModel() {

    val aiEnabled = c.aiSettings.enabled
    internal val browserSession get() = c.browserSession

    override fun onCleared() {
        browserSession.end()
        super.onCleared()
    }

    private val _stack = MutableStateFlow<List<Screen>>(listOf(Screen.Library))
    val screen: StateFlow<Screen> = _stack.map { it.last() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Screen.Library)

    fun open(screen: Screen) { _stack.value = _stack.value + screen }
    /** Swap the current screen (e.g. the next video) without growing the back stack. */
    fun replaceTop(screen: Screen) { _stack.value = _stack.value.dropLast(1) + screen }

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events: Flow<UiEvent> = _events.receiveAsFlow()

    /** Opens this device's file [fileId] exactly as tapping it in the library would. */
    fun openLocalFile(fileId: String) {
        viewModelScope.launch {
            val card = c.sources.source(SourceId.ThisDevice)?.file(fileId)?.first()?.card
            if (card == null) _messages.send("This file is not available") else openFile(card)
        }
    }

    /**
     * Opens a card inside Stillwater: videos in the player ([queue] is its "play next" list), PDFs in the reader,
     * notes in the note view, MusicXML in the score viewer. Tapping never hands a file to another app (catch-all
     * apps kept taking files); that's the explicit [openSelectedWith]. A peer's other files can only be downloaded.
     */
    fun openFile(card: FileCard, queue: List<String> = emptyList()) {
        when {
            // Items still arriving are typed VIDEO until probed, so the player shows their progress.
            card.kind == FileKind.VIDEO -> open(Screen.Player(card.sourceId, card.id, queue))
            // A PDF or other file whose ingest failed after it was typed has nothing to open yet.
            card.status != IngestStatus.READY -> viewModelScope.launch {
                _messages.send(if (card.status == IngestStatus.FAILED) "Couldn't add this file. Retry it from Downloads." else "This file is still being added")
            }
            card.kind == FileKind.PDF -> open(Screen.Reader(card.sourceId, card.id))
            card.kind == FileKind.MARKDOWN -> open(Screen.Note(card.sourceId, card.id))
            else -> launchReporting {
                when (val target = c.sources.source(card.sourceId)?.open(card.id)) {
                    is OpenTarget.External -> when {
                        app.stillwater.score.MusicXml.isMusicXml(target.mimeType) && card.sourceId == SourceId.ThisDevice -> {
                            open(Screen.Score(card.id)); null
                        }
                        isViewableImage(target.mimeType) && card.sourceId == SourceId.ThisDevice -> {
                            open(Screen.Image(card.id)); null
                        }
                        else -> "Wave Pool can't show this kind of file. Select it and choose Open with."
                    }
                    OpenTarget.DownloadOnly -> {
                        val peer = card.sourceId as? SourceId.Peer
                        when {
                            peer == null -> "Download it to this device to open it"
                            hasLocalCopy(peer, card.id) -> ALREADY_HERE
                            else -> { _downloadPrompt.value = card; null } // asks; nothing is copied yet
                        }
                    }
                    else -> "This file is not available"
                }
            }
        }
    }

    private val _downloadPrompt = MutableStateFlow<FileCard?>(null)
    /** A peer's file waiting for the user to confirm "Download to this device?". */
    val downloadPrompt: StateFlow<FileCard?> = _downloadPrompt.asStateFlow()

    fun confirmDownload() {
        val card = _downloadPrompt.value ?: return
        _downloadPrompt.value = null
        (card.sourceId as? SourceId.Peer)?.let { downloadFromPeer(it, card.id) }
    }

    fun dismissDownload() { _downloadPrompt.value = null }

    /** Explicit, per-item "Download to this device" for one of [peer]'s files. */
    fun downloadFromPeer(peer: SourceId.Peer, id: String) = launchReporting {
        when (queueFromPeer(peer, id)) {
            PeerDownload.QUEUED -> "Downloading to this device…"
            PeerDownload.ALREADY_HERE -> ALREADY_HERE
            PeerDownload.UNAVAILABLE ->
                if (sources.value.any { it.id == peer && it.online == true }) "This file isn't on that device any more" else "The device is offline"
        }
    }

    private enum class PeerDownload { QUEUED, ALREADY_HERE, UNAVAILABLE }

    private suspend fun hasLocalCopy(peer: SourceId.Peer, id: String) =
        c.localLibrary.copyOf(app.stillwater.source.PeerLinks.provenance(peer.peerId, id)).first() != null

    /** The one place a peer's file is copied here: skips it if already downloaded, else ingests it. */
    private suspend fun queueFromPeer(peer: SourceId.Peer, id: String): PeerDownload {
        if (hasLocalCopy(peer, id)) return PeerDownload.ALREADY_HERE
        val request = c.sources.source(peer)?.downloadRequest(id) ?: return PeerDownload.UNAVAILABLE // offline, or gone
        c.localLibrary.ingest(request)
        return PeerDownload.QUEUED
    }

    /** The player's item changed; moves it to the reader (or reopens it) if it isn't a video after all. */
    fun onPlayerItemChanged(card: FileCard) {
        val top = _stack.value.last() as? Screen.Player ?: return
        if (top.source != card.sourceId || top.videoId != card.id) return
        when (playerReroute(card)) {
            null -> Unit
            PlayerReroute.Reader -> replaceTop(Screen.Reader(card.sourceId, card.id))
            PlayerReroute.Reopen -> { back(); openFile(card) }
        }
    }

    /** Shows [text] in the shell's snackbar (for messages from outside the view model). */
    fun showMessage(text: String) { viewModelScope.launch { _messages.send(text) } }

    fun back(): Boolean {
        if (_stack.value.size <= 1) return false
        _stack.value = _stack.value.dropLast(1)
        return true
    }

    val sources: StateFlow<List<SourceEntry>> = c.sources.entries

    private val _selected = MutableStateFlow<SourceId>(SourceId.ThisDevice)
    private val _filter = MutableStateFlow<FolderFilter>(FolderFilter.All)
    private val _query = MutableStateFlow("")

    /** Falls back to this device if the selected peer disappears from the allowlist. */
    val selected: StateFlow<SourceId> = combine(_selected, sources) { sel, list ->
        if (list.any { it.id == sel }) sel else SourceId.ThisDevice
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SourceId.ThisDevice)

    val filter: StateFlow<FolderFilter> = _filter.asStateFlow()
    val query: StateFlow<String> = _query.asStateFlow()

    val folders: StateFlow<FolderOverview?> = selected
        .flatMapLatest { id -> c.sources.source(id)?.folders() ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val listOptions: StateFlow<app.stillwater.ui.library.ListOptions> = c.viewPrefs.options
    fun updateListOptions(change: (app.stillwater.ui.library.ListOptions) -> app.stillwater.ui.library.ListOptions) =
        c.viewPrefs.update(change)

    val videos: StateFlow<List<FileCard>?> = combine(selected, _filter, _query) { s, f, q -> Triple(s, f, q) }
        .flatMapLatest { (s, f, q) ->
            val src = c.sources.source(s) ?: return@flatMapLatest flowOf(emptyList())
            combine(src.files(f, q), c.viewPrefs.options) { list, opts -> opts.apply(list) } as Flow<List<FileCard>?>
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Kinds present in the list currently shown, before the kind filter is applied. */
    val kindsShown: StateFlow<Set<app.stillwater.core.model.FileKind>> = combine(selected, _filter, _query) { s, f, q -> Triple(s, f, q) }
        .flatMapLatest { (s, f, q) ->
            c.sources.source(s)?.files(f, q)?.map { list -> list.map { it.kind }.toSet() } ?: flowOf(emptySet())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    // ---- search across devices ----

    private val _searchAll = MutableStateFlow(false)
    val searchAll: StateFlow<Boolean> = _searchAll.asStateFlow()
    fun setSearchAll(on: Boolean) { _searchAll.value = on }

    /** One group per source; results from different devices are never merged into one list. */
    data class SearchGroup(val source: SourceEntry, val results: List<FileCard>)

    val searchGroups: StateFlow<List<SearchGroup>> = combine(_searchAll, _query, sources) { on, q, list -> Triple(on, q.trim(), list) }
        .flatMapLatest { (on, q, list) ->
            if (!on || q.isEmpty()) return@flatMapLatest flowOf(emptyList())
            val flows = list.mapNotNull { entry ->
                // Offline devices can't be searched (their videos couldn't be played anyway).
                if (entry.online == false) return@mapNotNull null
                c.sources.source(entry.id)?.files(FolderFilter.All, q)?.map { SearchGroup(entry, it) }
            }
            if (flows.isEmpty()) flowOf(emptyList()) else combine(flows) { groups -> groups.filter { it.results.isNotEmpty() } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ---- multi-select ----

    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    /** Selected video ids within the current source and folder. */
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    fun toggleSelect(id: String) { _selection.value = _selection.value.let { if (id in it) it - id else it + id } }
    fun selectAll() { _selection.value = videos.value.orEmpty().map { it.id }.toSet() }
    fun clearSelection() { _selection.value = emptySet() }

    /** "Open with" for the one selected file on this device: Android's chooser, so the person picks the app. */
    fun openSelectedWith() {
        val id = _selection.value.singleOrNull() ?: return
        val source = selected.value
        launchReporting {
            val target = c.sources.source(source)?.shareTarget(id) ?: return@launchReporting "Only files on this device can be opened in another app"
            clearSelection()
            _events.send(UiEvent.OpenWith(target)); null
        }
    }

    private val _sharePrompt = MutableStateFlow<SharePrompt?>(null)
    /** Set when a selected score has recordings: the person chooses whether they go too. Null when not asking. */
    val sharePrompt: StateFlow<SharePrompt?> = _sharePrompt.asStateFlow()

    /**
     * "Share…" for the selected files on this device. A peer's files must be downloaded first (nothing is relayed).
     * Scores with recordings ask first ([sharePrompt]); otherwise Android's chooser opens straight away.
     */
    fun shareSelected() {
        val ids = _selection.value.toList().takeIf { it.isNotEmpty() } ?: return
        val source = c.sources.source(selected.value)
        launchReporting {
            if (source == null || source.readOnly) return@launchReporting "Download these files to this device before sharing them"
            clearSelection()
            // Recordings linked to a selected score that aren't already in the selection.
            val recordings = ids.flatMap { c.versionDao.linkedFrom(it, "recording_of") }.distinct()
                .filter { it !in ids && c.localLibrary.get(it)?.status == IngestStatus.READY }
            if (recordings.isEmpty()) share(ids) else { _sharePrompt.value = SharePrompt(ids, recordings); null }
        }
    }

    /** Answers the recordings question: true shares the score and its recordings, false the score only, null cancels. */
    fun answerSharePrompt(includeRecordings: Boolean?) {
        val prompt = _sharePrompt.value ?: return
        _sharePrompt.value = null
        if (includeRecordings == null) return
        launchReporting { share(if (includeRecordings) prompt.fileIds + prompt.recordingIds else prompt.fileIds) }
    }

    private suspend fun share(ids: List<String>): String? {
        val local = c.sources.source(SourceId.ThisDevice) ?: return null
        // Only content:// URIs (FileProvider) can be granted; a file:// path would be refused by Android.
        val targets = ids.mapNotNull { local.shareTarget(it) }.filter { it.uri.startsWith("content://") }
        if (targets.isEmpty()) return "Nothing to share yet: the selected files are still being added"
        _events.send(UiEvent.Share(targets))
        return if (targets.size < ids.size) "Some files weren't ready yet and were left out" else null
    }

    /** "Save a copy…" for the one selected file on this device: asks the activity for a destination. */
    fun saveCopySelected() {
        val id = _selection.value.singleOrNull() ?: return
        val source = c.sources.source(selected.value)
        launchReporting {
            if (source == null || source.readOnly) return@launchReporting "Download this file to this device before saving a copy"
            val target = source.shareTarget(id) ?: return@launchReporting "This file isn't ready yet"
            clearSelection()
            val ext = app.stillwater.source.fileExtension(target.uri.substringBefore('?').substringAfterLast('/'))
            _events.send(UiEvent.SaveCopy(id, suggestedFileName(target.title, ext), target.mimeType ?: "application/octet-stream")); null
        }
    }

    /** Copies the file's bytes to [destination] (the document the person picked), off the main thread. */
    fun saveCopyTo(event: UiEvent.SaveCopy, destination: String, io: ContentIo) {
        viewModelScope.launch {
            val message = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val file = c.localLibrary.get(event.fileId) ?: error("This file is no longer in your library")
                    val (path, uri) = c.localLibrary.mediaFileOrUri(file)
                    val input = path?.takeIf { it.exists() }?.inputStream() ?: uri?.let(io::openInput) ?: error("The file is missing")
                    val output = io.openOutput(destination) ?: run { input.close(); error("Couldn't write to that location") }
                    copyTo(input, output)
                }
                "Saved a copy"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't save a copy: ${e.message ?: "unknown error"}"
            }
            _messages.send(message)
        }
    }

    private val _rolePrompt = MutableStateFlow<List<String>?>(null)
    /** Files just added whose type to ask about ("What type of file is this?"); null when not asking. */
    val rolePrompt: StateFlow<List<String>?> = _rolePrompt.asStateFlow()

    /** Answers the prompt (null role: Skip, nothing is set). */
    fun answerRolePrompt(role: app.stillwater.core.model.ContentRole?) {
        val ids = _rolePrompt.value ?: return
        _rolePrompt.value = null
        if (role != null) viewModelScope.launch { c.localLibrary.setRole(ids, role) }
    }

    /** Sets what the selected files are for (#65); null clears it. */
    fun setSelectedRole(role: app.stillwater.core.model.ContentRole?) = launchReporting {
        val ids = selectedIds()
        c.localLibrary.setRole(ids, role)
        if (role == null) "File type cleared" else "Marked ${files(ids.size)} as ${role.label.lowercase()}"
    }

    // ---- music library (#68) ----

    val musicLabels: StateFlow<List<app.stillwater.data.local.MusicLabel>> = c.localLibrary.musicLabels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Each file's music label ids, for the Music details sheet. */
    val musicLabelLinks: StateFlow<Map<String, Set<Long>>> = c.localLibrary.musicLabelLinks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _musicDetails = MutableStateFlow<List<String>?>(null)
    /** The scores whose Music details are open; null when the sheet is closed. */
    val musicDetails: StateFlow<List<String>?> = _musicDetails.asStateFlow()

    /** Opens Music details for the selected files (the selection is cleared). */
    fun openMusicDetails() { _musicDetails.value = selectedIds().takeIf { it.isNotEmpty() } }
    fun closeMusicDetails() { _musicDetails.value = null }

    fun setMusicLabelOnDetails(labelId: Long, on: Boolean) {
        val ids = _musicDetails.value ?: return
        viewModelScope.launch { c.localLibrary.setMusicLabel(ids, labelId, on) }
    }

    /** Makes a group, instrument or genre; from Music details it's added to those scores too. */
    fun createMusicLabel(kind: app.stillwater.data.db.MusicLabelKind, name: String) = launchReporting {
        val id = c.localLibrary.createMusicLabel(kind, name) ?: return@launchReporting null
        _musicDetails.value?.let { ids -> c.localLibrary.setMusicLabel(ids, id, true) }
        null
    }

    fun renameMusicLabel(id: Long, name: String) = launchReporting {
        if (c.localLibrary.renameMusicLabel(id, name)) null else "There's already one called \"${name.trim()}\""
    }

    /** Hiding a label also takes it out of the current filter (first, so the list never shows a filter on a gone label). */
    fun setMusicLabelHidden(id: Long, hidden: Boolean) {
        if (hidden) updateListOptions { it.copy(music = it.music.without(id)) }
        launchReporting { c.localLibrary.setMusicLabelHidden(id, hidden); null }
    }

    fun deleteMusicLabel(id: Long) {
        updateListOptions { it.copy(music = it.music.without(id)) }
        launchReporting { c.localLibrary.deleteMusicLabel(id); null }
    }

    private fun selectedIds(): List<String> = _selection.value.toList().also { clearSelection() }

    // ---- concerts (#28, #64, #77) ----

    /** Every concert, upcoming ones first (soonest first), then past ones; for the Add to concert checkboxes. */
    val concertChoices: StateFlow<List<app.stillwater.concerts.Concert>> = c.concerts.concerts()
        .map { list -> app.stillwater.concerts.ConcertSchedule.split(list, today()).let { it.upcoming + it.past } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Each concert's file ids. */
    val concertMemberships: StateFlow<Map<Long, Set<String>>> = c.concerts.memberships()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _addToConcert = MutableStateFlow<List<String>?>(null)
    /** The scores the Add to concert sheet is for; null when it is closed. */
    val addToConcert: StateFlow<List<String>?> = _addToConcert.asStateFlow()

    /**
     * "Add to concert…" for the selection (the selection is cleared). Only scores can go in a concert: PDFs not marked
     * as something else, and MusicXML; other files are left out, with a message.
     */
    fun openAddToConcert() = launchReporting {
        val ids = selectedIds()
        val scores = ids.filter { id ->
            c.localLibrary.get(id)?.let { app.stillwater.concerts.ConcertEligibility.canAdd(it.kind, it.mimeType, it.role) } == true
        }
        if (scores.isNotEmpty()) _addToConcert.value = scores
        when {
            scores.isEmpty() -> "Only sheet music (PDF or MusicXML) can be added to a concert"
            scores.size < ids.size -> "Left out ${files(ids.size - scores.size)}: only sheet music goes in a concert"
            else -> null
        }
    }

    fun closeAddToConcert() { _addToConcert.value = null }

    /** Ticks ([on]) or unticks a concert in the sheet: the scores join its Unordered pieces, or leave it. */
    fun setConcertMembership(concertId: Long, on: Boolean) {
        val ids = _addToConcert.value ?: return
        launchReporting { c.concerts.setMembership(concertId, ids, on); null }
    }

    /** "New concert" inside the sheet: made and ticked straight away. */
    fun createConcertForSelection(name: String) {
        val ids = _addToConcert.value ?: return
        launchReporting {
            val id = c.concerts.create(name) ?: return@launchReporting "Give the concert a name"
            c.concerts.setMembership(id, ids, true)
            null
        }
    }

    /** Start concert: the first piece of the performance order, in Concert Mode at page one. */
    fun startConcert(concertId: Long) = launchReporting {
        val run = app.stillwater.concerts.ConcertRun.start(concertId, c.concerts.piecesNow(concertId))
            ?: return@launchReporting "Put pieces in the performance order first"
        open(concertScreen(run))
        null
    }

    /** Another piece of the concert being played (next, previous, or the pedal past the last page). */
    fun playConcertPiece(run: app.stillwater.concerts.ConcertRun) {
        val top = _stack.value.last()
        val playing = (top as? Screen.Reader)?.run ?: (top as? Screen.Score)?.run
        if (playing?.concertId == run.concertId) replaceTop(concertScreen(run))
    }

    private fun concertScreen(run: app.stillwater.concerts.ConcertRun): Screen =
        if (run.current.musicXml) Screen.Score(run.current.fileId, run) else Screen.Reader(SourceId.ThisDevice, run.current.fileId, run)

    fun moveSelected(folderId: Long?) = launchReporting {
        val ids = selectedIds()
        ids.forEach { c.localLibrary.moveVideo(it, folderId) }
        "Moved ${ids.size}"
    }

    fun deleteSelected() = launchReporting {
        val ids = selectedIds()
        ids.forEach { c.localLibrary.deleteVideo(it) }
        "Deleted ${files(ids.size)}"
    }

    fun markSelectedWatched(watched: Boolean) = launchReporting {
        val cards = videos.value.orEmpty().associateBy { it.id }
        // Watched state only exists for videos; other kinds in the selection are left alone.
        val ids = selectedIds().filter { cards[it]?.kind == app.stillwater.core.model.FileKind.VIDEO }
        ids.forEach { id ->
            val key = when (val s = selected.value) {
                SourceId.ThisDevice -> app.stillwater.playback.PlaybackKeys.local(id)
                is SourceId.Peer -> app.stillwater.playback.PlaybackKeys.peer(s.peerId, id)
            }
            c.playback.setWatched(key, watched, cards[id]?.durationMs)
        }
        if (watched) "Marked ${ids.size} watched" else "Marked ${ids.size} unwatched"
    }

    fun setSelectedFavorite(favorite: Boolean) = launchReporting {
        val ids = selectedIds()
        ids.forEach { c.localLibrary.setFavorite(it, favorite) }
        if (favorite) "Added ${ids.size} to favourites" else "Removed ${ids.size} from favourites"
    }

    /** Explicit bulk download from a peer: each item goes through the normal pipeline. */
    fun downloadSelected() = launchReporting {
        val peer = selected.value as? SourceId.Peer ?: return@launchReporting null
        val queued = selectedIds().count { id -> queueFromPeer(peer, id) == PeerDownload.QUEUED }
        if (queued == 0) "Nothing new to download" else "Downloading ${files(queued)} to this device…"
    }

    /** In-progress videos of the selected source, most recently played first. */
    val continueWatching: StateFlow<List<FileCard>> = selected
        .flatMapLatest { s -> c.sources.source(s)?.files(FolderFilter.All, "") ?: flowOf(emptyList()) }
        .map { list -> list.filter { it.resumable }.sortedByDescending { it.lastPlayedAt ?: 0 }.take(12) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Items still on their way (queued, downloading, paused or failed), for the badge. */
    val queueCount: StateFlow<Int> = c.localLibrary.downloads().map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    fun selectSource(id: SourceId) {
        clearSelection()
        if (_selected.value != id) {
            _selected.value = id
            _filter.value = FolderFilter.All
            _query.value = ""
        }
        if (screen.value != Screen.Library) _stack.value = listOf(Screen.Library)
    }

    fun selectFolder(filter: FolderFilter) { clearSelection(); _filter.value = filter }
    fun setQuery(q: String) { _query.value = q }

    // ---- ingest (this device only) ----

    private val _linkPreview = MutableStateFlow<LinkPreview>(LinkPreview.Idle)
    val linkPreview: StateFlow<LinkPreview> = _linkPreview.asStateFlow()
    private var previewJob: kotlinx.coroutines.Job? = null

    /** Debounced metadata lookup for the link being typed/pasted. */
    fun previewLink(raw: String) {
        val url = raw.trim()
        val current = _linkPreview.value
        if (current is LinkPreview.Ready && current.url == url) return
        previewJob?.cancel()
        if (!(url.startsWith("http://") || url.startsWith("https://")) || url.length < 12) {
            _linkPreview.value = LinkPreview.Idle
            return
        }
        previewJob = viewModelScope.launch {
            kotlinx.coroutines.delay(PREVIEW_DEBOUNCE_MS)
            _linkPreview.value = LinkPreview.Loading(url)
            _linkPreview.value = try {
                when (val info = c.linkExtractor.inspect(url)) {
                    is app.stillwater.extract.LinkInfo.Single ->
                        LinkPreview.Ready(url, info, existing = c.localLibrary.findByUrl(url, info.webpageUrl))
                    is app.stillwater.extract.LinkInfo.Playlist ->
                        LinkPreview.Ready(url, info, alreadyHave = c.localLibrary.existingUrls(info.entries.map { it.url }))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                LinkPreview.Failed(url, e.message ?: "Couldn't read this link")
            }
        }
    }

    /** A link shared from another app, waiting for the add sheet to open with it. */
    private val _sharedLink = MutableStateFlow<String?>(null)
    val sharedLink: StateFlow<String?> = _sharedLink.asStateFlow()

    /** Handles "Share → Stillwater": jump to this device's library and open the add sheet. */
    fun handleSharedText(text: String?) {
        val url = app.stillwater.ingest.SharedText.firstUrl(text)
        if (url == null) {
            viewModelScope.launch { _messages.send("No link found in what you shared") }
            return
        }
        selectSource(SourceId.ThisDevice)
        _stack.value = listOf(Screen.Library)
        _sharedLink.value = url
    }

    fun consumeSharedLink() { _sharedLink.value = null }

    fun clearPreview() {
        previewJob?.cancel()
        _linkPreview.value = LinkPreview.Idle
    }

    fun addLink(url: String, folderId: Long?, quality: app.stillwater.extract.Quality = app.stillwater.extract.Quality.BEST) =
        launchReporting {
            c.localLibrary.ingest(IngestRequest.Link(url, folderId, quality = quality.name))
            clearPreview()
            "Adding video…"
        }

    /** Follow a playlist/channel: new uploads are added automatically from now on. */
    fun subscribe(
        playlist: app.stillwater.extract.LinkInfo.Playlist,
        folderId: Long?,
        quality: app.stillwater.extract.Quality,
        addExisting: Boolean,
    ) = launchReporting {
        c.subscriptions.subscribe(playlist, folderId, quality.name, addExisting)
        clearPreview()
        if (addExisting) "Subscribed · adding ${videos(playlist.entries.size)}…" else "Subscribed · new videos will be added automatically"
    }

    /** Each playlist entry becomes its own item through the same pipeline. */
    fun addPlaylist(
        playlist: app.stillwater.extract.LinkInfo.Playlist,
        folderId: Long?,
        quality: app.stillwater.extract.Quality = app.stillwater.extract.Quality.BEST,
    ) = launchReporting {
        val have = c.localLibrary.existingUrls(playlist.entries.map { it.url })
        val fresh = playlist.entries.filter { it.url !in have }
        fresh.forEach { e ->
            c.localLibrary.ingest(IngestRequest.Link(e.url, folderId, title = e.title, quality = quality.name))
        }
        clearPreview()
        when {
            fresh.isEmpty() -> "All ${videos(playlist.entries.size)} are already in your library"
            have.isNotEmpty() -> "Adding ${videos(fresh.size)} (${have.size} already in your library)…"
            else -> "Adding ${videos(fresh.size)}…"
        }
    }

    fun addFiles(files: List<PickedFile>, keepInPlace: Boolean, folderId: Long?) = launchReporting {
        // Likely duplicates: same name and size as something already in the library.
        val (dupes, fresh) = files.partition { f ->
            f.displayName != null && c.localLibrary.findSimilarFile(app.stillwater.ingest.TitleHeuristics.fromFileName(f.displayName), f.size) != null
        }
        val ids = fresh.map { f -> f to c.localLibrary.ingest(IngestRequest.File(f.uri, keepInPlace, folderId, f.displayName)) }
        // A PDF could be sheet music, a book or anything else: ask once for the batch (#65). Never guessed.
        val pdfs = ids.filter { (f, _) -> f.displayName?.endsWith(".pdf", ignoreCase = true) == true }.map { it.second }
        if (pdfs.isNotEmpty()) _rolePrompt.value = pdfs
        val adding = "Adding ${files(fresh.size)}…"
        when {
            fresh.isEmpty() -> if (dupes.size == 1) "Already in your library" else "All ${dupes.size} are already in your library"
            dupes.isNotEmpty() -> "$adding Skipped ${dupes.size} already in your library."
            else -> adding
        }
    }

    /**
     * Files other apps shared to Stillwater (or opened with it): added to this device's library as copies (their
     * content URIs only carry a temporary grant), through the same path as the file picker, so PDFs get the role question.
     */
    fun addSharedFiles(files: List<PickedFile>) {
        if (files.isEmpty()) return
        selectSource(SourceId.ThisDevice)
        _stack.value = listOf(Screen.Library)
        addFiles(files, keepInPlace = false, folderId = null)
    }

    fun retry(id: String) = launchReporting { c.localLibrary.retry(id); null }

    // ---- folders (this device only) ----

    fun createFolder(name: String) = launchReporting {
        val id = c.localLibrary.createFolder(name)
        _filter.value = FolderFilter.InFolder(id)
        null
    }

    fun renameFolder(id: Long, name: String) = launchReporting { c.localLibrary.renameFolder(id, name); null }

    val tags: StateFlow<List<app.stillwater.data.local.TagSummary>> = c.localLibrary.tags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun renameTag(id: Long, name: String) = launchReporting { c.localLibrary.renameTag(id, name); null }
    fun deleteTag(id: Long) = launchReporting {
        c.localLibrary.deleteTag(id)
        if (_filter.value == FolderFilter.Tagged(id)) _filter.value = FolderFilter.All
        null
    }

    fun tagSelected(name: String) = launchReporting {
        val ids = selectedIds()
        c.localLibrary.addTag(ids, name)
        "Tagged ${ids.size} with #${name.trim()}"
    }

    fun deleteFolder(id: Long) = launchReporting {
        c.localLibrary.deleteFolder(id)
        if (_filter.value == FolderFilter.InFolder(id)) _filter.value = FolderFilter.All
        "Folder deleted; its files moved to Unsorted"
    }

    init {
        viewModelScope.launch {
            c.aiOpenFiles.requests.collect { request ->
                val accepted = request.owner.isActive && c.aiClient.enabled
                if (accepted) openFile(request.card)
                request.accepted.complete(accepted)
            }
        }
    }

    private companion object {
        const val PREVIEW_DEBOUNCE_MS = 500L
        const val ALREADY_HERE = "Already on this device"
        /** "1 video", "3 videos". */
        fun videos(n: Int) = if (n == 1) "1 video" else "$n videos"
        /** "1 file", "3 files": counts items of any kind. */
        fun files(n: Int) = if (n == 1) "1 file" else "$n files"
    }

    private fun launchReporting(block: suspend () -> String?) {
        viewModelScope.launch {
            try {
                block()?.let { _messages.send(it) }
            } catch (e: Exception) {
                _messages.send(e.message ?: "Something went wrong")
            }
        }
    }
}
