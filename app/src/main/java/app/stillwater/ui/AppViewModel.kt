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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface Screen {
    /**
     * The assistant chat as the home screen (#89): the root of the stack while AI is on, so the app opens to it and
     * back from it leaves the app. Never in the stack while AI is off: then the library is the root, as before.
     */
    data object Chat : Screen
    data object Library : Screen
    /** [queue]: ids of the list it was opened from, for "play next". */
    data class Player(val source: SourceId, val videoId: String, val queue: List<String> = emptyList()) : Screen
    /** The in-app PDF reader. */
    data class Reader(val source: SourceId, val fileId: String) : Screen
    /** A Markdown note. */
    data class Note(val source: SourceId, val fileId: String) : Screen
    /** A photo or other image on this device, shown in the app (#7). */
    data class Image(val fileId: String) : Screen
    /** Settings; [page] opens a specific page (null: the one last viewed). */
    data class Settings(val page: app.stillwater.ui.settings.SettingsPage? = null) : Screen
    data object Downloads : Screen
    data object Storage : Screen
    /** A folder ([path], "" for the top) of an assistant sandbox in the file manager; only while AI is on. */
    data class Sandbox(val sandboxId: String, val path: String = "") : Screen
    /** A text file in a sandbox, shown read-only. */
    data class SandboxFile(val sandboxId: String, val path: String) : Screen
    /** A sandbox's activity log (#20). */
    data class SandboxActivity(val sandboxId: String) : Screen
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
 * Asked before sharing files that have recordings: audio is never included silently (owner-confirmed).
 * [fileIds] are the files the person selected; [recordingIds] their linked recordings.
 */
data class SharePrompt(val fileIds: List<String>, val recordingIds: List<String>) {
    val recordingCount get() = recordingIds.size
    val fileOnlyLabel get() = if (fileIds.size == 1) "Share the file only" else "Share the files only"
    val withRecordingsLabel get() = (if (fileIds.size == 1) "File and its " else "Files and their ") +
        (if (recordingCount == 1) "recording" else "$recordingCount recordings")
}

data class PickedFile(val uri: String, val displayName: String?, val size: Long? = null)

/** What a pasted link is, fetched as the user types (MeTube-style preview). */
sealed interface LinkPreview {
    data object Idle : LinkPreview
    data class Loading(val url: String, val closer: Boolean = false) : LinkPreview
    data class Ready(
        val url: String,
        val info: app.stillwater.extract.LinkInfo,
        /** Single video already in the library (from this link or its canonical page). */
        val existing: app.stillwater.data.local.LocalFile? = null,
        /** Playlist entries already in the library; they're skipped when adding. */
        val alreadyHave: Set<String> = emptySet(),
        /** The page was already looked at more closely: there is nothing more to try. */
        val closer: Boolean = false,
    ) : LinkPreview
    data class Failed(val url: String, val message: String, val closer: Boolean = false) : LinkPreview
}

/** "2 videos", "1 image", "2 videos and 5 images". */
internal fun mediaCount(entries: Collection<app.stillwater.extract.LinkInfo.Entry>): String {
    val images = entries.count { it.media == app.stillwater.extract.LinkInfo.MediaType.IMAGE }
    val videos = entries.size - images
    return listOfNotNull(
        "$videos ${if (videos == 1) "video" else "videos"}".takeIf { videos > 0 || images == 0 },
        "$images ${if (images == 1) "image" else "images"}".takeIf { images > 0 },
    ).joinToString(" and ")
}

/** Shell-level state: navigation, selected source/folder/search, and library actions. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(
    private val c: AppContainer,
    /** Its viewModelScope. Tests pass one off Dispatchers.Main: see [mainViewModelScope]. */
    scope: CoroutineScope = mainViewModelScope(),
) : ViewModel(scope) {

    val aiEnabled = c.aiSettings.enabled
    internal val browserSession get() = c.browserSession

    override fun onCleared() {
        browserSession.end()
        super.onCleared()
    }

    private val _stack = MutableStateFlow(homeStack(aiEnabled.value))
    val screen: StateFlow<Screen> = _stack.map { it.last() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, _stack.value.last())

    /** False on the home screen (the chat with AI on, else the library): system back then leaves the app. */
    val canGoBack: StateFlow<Boolean> = _stack.map { it.size > 1 }
        .stateIn(viewModelScope, SharingStarted.Eagerly, _stack.value.size > 1)

    /** The stack's root: the chat while AI is on (#89), otherwise the library. */
    private fun homeStack(aiOn: Boolean): List<Screen> = listOf(if (aiOn) Screen.Chat else Screen.Library)

    /** The library on top of the home screen: where shares, opened files and source picks land. */
    private fun libraryStack(): List<Screen> = if (aiEnabled.value) listOf(Screen.Chat, Screen.Library) else listOf(Screen.Library)

    /** The file library, from the chat home (#89): back returns to the chat. */
    fun openLibrary() { if (_stack.value.last() != Screen.Library) _stack.value = libraryStack() }

    /** Back to the home screen, dropping everything above it. */
    fun goHome() { _stack.value = listOf(_stack.value.first()) }

    fun open(screen: Screen) { _stack.value = _stack.value + screen }

    /**
     * Opens [path] of a sandbox from the file browser's breadcrumbs (#151): back to that folder's screen when it is
     * already under the current one, else a new screen for it.
     */
    fun openSandboxFolder(sandboxId: String, path: String) {
        val stack = _stack.value
        val at = stack.indexOfLast { it == Screen.Sandbox(sandboxId, path) }
        _stack.value = if (at >= 0) stack.take(at + 1) else stack + Screen.Sandbox(sandboxId, path)
    }

    /**
     * The sandboxes the file manager lists (Default first, as `ai_sandboxes` orders them), only while AI is on:
     * empty when it is off. Default is created on first use, like the assistant does.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val sandboxes: StateFlow<List<app.stillwater.ai.sandbox.SandboxEntity>> = aiEnabled
        .flatMapLatest { on ->
            if (!on) flowOf(emptyList())
            else flow {
                c.sandboxes.ensureDefault()
                emitAll(c.sandboxes.observe())
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        // The chat home and sandboxes are AI entry points: turning AI off closes them and the library becomes the
        // root again; turning it on puts the chat under whatever is open, so back ends there.
        viewModelScope.launch {
            aiEnabled.collect { on -> _stack.value = followAiSwitch(_stack.value, on) }
        }
    }
    private fun followAiSwitch(stack: List<Screen>, on: Boolean): List<Screen> = if (on) {
        if (stack.first() == Screen.Chat) stack else listOf(Screen.Chat) + stack
    } else {
        val rest = stack.filterNot { it == Screen.Chat || isSandboxScreen(it) }
        if (rest.firstOrNull() == Screen.Library) rest else listOf(Screen.Library) + rest
    }

    private fun isSandboxScreen(screen: Screen) =
        screen is Screen.Sandbox || screen is Screen.SandboxFile || screen is Screen.SandboxActivity

    /** Swap the current screen (e.g. the next video) without growing the back stack. */
    fun replaceTop(screen: Screen) { _stack.value = _stack.value.dropLast(1) + screen }

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events: Flow<UiEvent> = _events.receiveAsFlow()


    /**
     * Opens a card inside Stillwater: videos in the player ([queue] is its "play next" list), PDFs in the reader,
     * notes in the note view, photos in the image viewer. Tapping never hands a file to another app (catch-all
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
    /** Set when a selected file has recordings: the person chooses whether they go too. Null when not asking. */
    val sharePrompt: StateFlow<SharePrompt?> = _sharePrompt.asStateFlow()

    /**
     * "Share…" for the selected files on this device. A peer's files must be downloaded first (nothing is relayed).
     * Files with recordings ask first ([sharePrompt]); otherwise Android's chooser opens straight away.
     */
    fun shareSelected() {
        val ids = _selection.value.toList().takeIf { it.isNotEmpty() } ?: return
        val source = c.sources.source(selected.value)
        launchReporting {
            if (source == null || source.readOnly) return@launchReporting "Download these files to this device before sharing them"
            clearSelection()
            // Recordings linked to a selected file that aren't already in the selection.
            val recordings = ids.flatMap { c.versionDao.linkedFrom(it, "recording_of") }.distinct()
                .filter { it !in ids && c.localLibrary.get(it)?.status == IngestStatus.READY }
            if (recordings.isEmpty()) share(ids) else { _sharePrompt.value = SharePrompt(ids, recordings); null }
        }
    }

    /** Answers the recordings question: true shares the files and their recordings, false the files only, null cancels. */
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

    private fun selectedIds(): List<String> = _selection.value.toList().also { clearSelection() }

    fun moveSelected(folderId: Long?) = launchReporting {
        val ids = selectedIds()
        ids.forEach { c.localLibrary.moveVideo(it, folderId) }
        "Moved ${ids.size}"
    }

    /**
     * "Copy to sandbox…" (#19): copies each selected file of this device into the top of [sandboxId]'s folder, under
     * that sandbox's lock. Only while AI is on; a file in the Trash, not ready, or over the sandbox's quota is skipped.
     */
    fun copySelectedToSandbox(sandboxId: String) {
        if (!c.aiSettings.enabled.value) return
        val source = c.sources.source(selected.value)
        launchReporting {
            if (source == null || source.readOnly) return@launchReporting "Download these files to this device first"
            val ids = selectedIds()
            val sandbox = c.sandboxes.get(sandboxId) ?: return@launchReporting "That sandbox was deleted"
            val folder = c.sandboxes.folderOf(sandbox)
            val results = ids.map { id ->
                c.sandboxCopy.toSandbox(id, folder).also { result ->
                    val copied = result as? app.stillwater.ai.workspace.SandboxCopyResult.Copied
                    c.sandboxActivity.owner(
                        sandboxId, app.stillwater.ai.sandbox.SandboxActivityLog.OWNER_COPY_TO_SANDBOX, copied?.id ?: id,
                        if (copied != null) app.stillwater.ai.sandbox.ActivityOutcome.DONE else app.stillwater.ai.sandbox.ActivityOutcome.FAILED,
                        result.message,
                    )
                }
            }
            val copied = results.count { it is app.stillwater.ai.workspace.SandboxCopyResult.Copied }
            val refused = results.filterIsInstance<app.stillwater.ai.workspace.SandboxCopyResult.Refused>()
            when {
                refused.isEmpty() -> "Copied ${files(copied)} to ${sandbox.name}"
                copied == 0 && refused.size == 1 -> refused.single().message
                else -> "Copied ${files(copied)} to ${sandbox.name}; ${refused.size} couldn't be copied: ${refused.first().message}"
            }
        }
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
        openLibrary()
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
                ready(url, c.linkExtractor.inspect(url), closer = false)
                    .takeUnless { (it.info as? app.stillwater.extract.LinkInfo.Playlist)?.entries?.isEmpty() == true } ?: closerPreview(url)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: app.stillwater.extract.UnsupportedLinkByExtractorException) {
                // Nothing to show: a page that builds itself with scripts looks like this.
                closerPreview(url)
            } catch (e: Exception) {
                LinkPreview.Failed(url, e.message ?: "Couldn't read this link")
            }
        }
    }

    /** **Look more closely**: also runs the page's scripts and lists its images. */
    fun lookCloser(raw: String) {
        val url = raw.trim()
        previewJob?.cancel()
        previewJob = viewModelScope.launch { _linkPreview.value = closerPreview(url) }
    }

    private suspend fun closerPreview(url: String): LinkPreview {
        _linkPreview.value = LinkPreview.Loading(url, closer = true)
        return try {
            ready(url, c.linkExtractor.lookCloser(url), closer = true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LinkPreview.Failed(url, e.message ?: "Couldn't read this link", closer = true)
        }
    }

    private suspend fun ready(url: String, info: app.stillwater.extract.LinkInfo, closer: Boolean): LinkPreview.Ready = when (info) {
        is app.stillwater.extract.LinkInfo.Single ->
            LinkPreview.Ready(url, info, existing = c.localLibrary.findByUrl(url, info.webpageUrl), closer = closer)
        is app.stillwater.extract.LinkInfo.Playlist ->
            LinkPreview.Ready(url, info, alreadyHave = c.localLibrary.existingUrls(info.entries.map { it.url }), closer = closer)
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
        _stack.value = libraryStack()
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
            "Adding to your library…"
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
            c.localLibrary.ingest(IngestRequest.Link(e.url, folderId, title = e.title, quality = quality.name, pageUrl = e.referer))
        }
        clearPreview()
        when {
            fresh.isEmpty() -> "All ${mediaCount(playlist.entries)} are already in your library"
            have.isNotEmpty() -> "Adding ${mediaCount(fresh)} (${have.size} already in your library)…"
            else -> "Adding ${mediaCount(fresh)}…"
        }
    }

    fun addFiles(files: List<PickedFile>, keepInPlace: Boolean, folderId: Long?) = launchReporting {
        // Likely duplicates: same name and size as something already in the library.
        val (dupes, fresh) = files.partition { f ->
            f.displayName != null && c.localLibrary.findSimilarFile(app.stillwater.ingest.TitleHeuristics.fromFileName(f.displayName), f.size) != null
        }
        val ids = fresh.map { f -> f to c.localLibrary.ingest(IngestRequest.File(f.uri, keepInPlace, folderId, f.displayName)) }
        // A PDF could be a book or anything else: ask once for the batch (#65). Never guessed.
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
        _stack.value = libraryStack()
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
