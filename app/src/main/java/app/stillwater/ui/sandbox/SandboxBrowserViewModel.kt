package app.stillwater.ui.sandbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.workspace.SandboxEntry
import app.stillwater.ai.workspace.SandboxCopyResult
import app.stillwater.ai.workspace.SandboxFiles
import app.stillwater.ai.workspace.SandboxLibraryCopy
import app.stillwater.ai.workspace.SandboxLocks
import app.stillwater.ai.workspace.SandboxPath
import app.stillwater.ai.workspace.SandboxPathException
import app.stillwater.source.OpenTarget
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URLConnection

/** What one folder of a sandbox shows. */
internal sealed interface SandboxFolderState {
    data object Loading : SandboxFolderState
    /** The sandbox or the folder is gone (deleted by the owner or the assistant). */
    data class Missing(val message: String) : SandboxFolderState
    data class Ready(val sandbox: SandboxEntity, val entries: List<SandboxEntry>, val usedBytes: Long) : SandboxFolderState
}

/** What tapping a sandbox file does: the in-app text view, or Android's "Open with" chooser. */
internal sealed interface SandboxOpen {
    data class Text(val path: String) : SandboxOpen
    data class External(val target: OpenTarget.External) : SandboxOpen
}

/**
 * One folder ([path], "" for the top) of the sandbox [sandboxId] in the file manager. Sandbox files are not library
 * rows: they are read from the sandbox folder on disk ([SandboxFiles], so hidden names and links stay out) and never
 * inserted into `local_files`. Deleting takes the sandbox's lock in [SandboxLocks], the one the assistant's tools
 * hold, so the owner's delete never interleaves with a tool call or a Python run (it waits for it).
 *
 * The listing is a snapshot: [refresh] reloads it (the screen does on resume and after each change here).
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SandboxBrowserViewModel(
    private val sandboxes: Sandboxes,
    private val locks: SandboxLocks,
    val sandboxId: String,
    val path: String,
    /** A content:// URI another app can read [File] through (the FileProvider), or null if it can't be shared. */
    private val contentUri: (File) -> String?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Copies a file into the library ("Copy to library", #19); null hides the action. */
    private val copy: SandboxLibraryCopy? = null,
    /** The sandbox's activity log (#20): the owner's deletes and copies here are recorded as "you". */
    private val activity: SandboxActivityLog? = null,
    /** Its viewModelScope. Tests pass one off Dispatchers.Main: see [app.stillwater.ui.mainViewModelScope]. */
    scope: kotlinx.coroutines.CoroutineScope = app.stillwater.ui.mainViewModelScope(),
) : ViewModel(scope) {
    private val refreshes = MutableStateFlow(0)

    val state: StateFlow<SandboxFolderState> = combine(sandboxes.observe(sandboxId), refreshes) { sandbox, _ -> sandbox }
        .mapLatest(::load)
        .stateIn(viewModelScope, SharingStarted.Eagerly, SandboxFolderState.Loading)

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _pendingDelete = MutableStateFlow<SandboxEntry?>(null)
    /** The entry the owner asked to delete, waiting for them to confirm; null when not asking. */
    val pendingDelete: StateFlow<SandboxEntry?> = _pendingDelete.asStateFlow()

    private val _deleting = MutableStateFlow(false)
    /** True from confirming until the delete is done (it may wait for the assistant to finish in this sandbox). */
    val deleting: StateFlow<Boolean> = _deleting.asStateFlow()

    fun refresh() { refreshes.value++ }

    fun askDelete(entry: SandboxEntry) { if (!_deleting.value) _pendingDelete.value = entry }

    fun cancelDelete() { if (!_deleting.value) _pendingDelete.value = null }

    /** Deletes the entry being asked about (a folder with everything in it), under the sandbox's lock. */
    fun confirmDelete() {
        val entry = _pendingDelete.value ?: return
        if (_deleting.value) return
        _deleting.value = true
        viewModelScope.launch {
            var outcome = ActivityOutcome.FAILED
            val message = try {
                val folder = folder() ?: return@launch report("This sandbox was deleted")
                locks.withLock(folder) {
                    withContext(io) { SandboxFiles(folder).delete(entry.path, recursive = true) }
                }.also { if (it.startsWith("Deleted ")) outcome = ActivityOutcome.DONE }
            } catch (e: SandboxPathException) {
                e.message.orEmpty()
            } catch (_: IOException) {
                "Couldn't delete ${entry.name}"
            } finally {
                _deleting.value = false
                _pendingDelete.value = null
                refresh()
            }
            activity?.owner(sandboxId, SandboxActivityLog.OWNER_DELETE, entry.path, outcome, message)
            report(message)
        }
    }

    /** Whether "Copy to library" is offered. */
    val canCopyToLibrary: Boolean get() = copy != null

    /**
     * Copies the file at [entry] into the library (Unsorted) through the ingest pipeline, under the sandbox's lock; the
     * sandbox file stays. Reports how it went.
     */
    fun copyToLibrary(entry: SandboxEntry) {
        val copy = copy ?: return
        if (entry.folder) return
        viewModelScope.launch {
            val folder = folder() ?: return@launch report("This sandbox was deleted")
            val result = copy.toLibrary(folder, entry.path)
            activity?.owner(
                sandboxId, SandboxActivityLog.OWNER_COPY_TO_LIBRARY, entry.path,
                if (result is SandboxCopyResult.Copied) ActivityOutcome.DONE else ActivityOutcome.FAILED, result.message,
            )
            when (result) {
                is SandboxCopyResult.Copied -> report("Copied ${entry.name} to your library (Unsorted)")
                is SandboxCopyResult.Refused -> { refresh(); report(result.message) }
            }
        }
    }

    /** What tapping the file at [entry] does; null (with a message) when it can't be opened. */
    suspend fun open(entry: SandboxEntry): SandboxOpen? {
        if (isText(entry.name)) return SandboxOpen.Text(entry.path)
        return target(entry)?.let(SandboxOpen::External)
    }

    /** The file as a read-only content URI for "Open with" or "Share"; null (with a message) when it isn't there. */
    suspend fun target(entry: SandboxEntry): OpenTarget.External? {
        val file = try {
            val folder = folder() ?: return null.also { report("This sandbox was deleted") }
            withContext(io) { SandboxFiles(folder).resolve(SandboxPath.normalize(entry.path)).takeIf { it.isFile } }
        } catch (e: SandboxPathException) {
            return null.also { report(e.message.orEmpty()) }
        }
        if (file == null) {
            refresh()
            return null.also { report("${entry.name} isn't there any more") }
        }
        val uri = contentUri(file) ?: return null.also { report("Couldn't share ${entry.name}") }
        return OpenTarget.External(uri, mimeType(entry.name), entry.name)
    }

    private suspend fun folder(): File? = sandboxes.get(sandboxId)?.let(sandboxes::folderOf)

    private suspend fun load(sandbox: SandboxEntity?): SandboxFolderState {
        sandbox ?: return SandboxFolderState.Missing("This sandbox was deleted.")
        return try {
            withContext(io) {
                val files = SandboxFiles(sandboxes.folderOf(sandbox))
                val entries = files.children(SandboxPath.normalize(path, allowRoot = true))
                when {
                    entries != null -> SandboxFolderState.Ready(sandbox, entries, files.usage())
                    path.isEmpty() -> SandboxFolderState.Ready(sandbox, emptyList(), 0) // the folder is made on first use
                    else -> SandboxFolderState.Missing("This folder isn't there any more.")
                }
            }
        } catch (e: SandboxPathException) {
            SandboxFolderState.Missing(e.message.orEmpty())
        } catch (_: IOException) {
            SandboxFolderState.Missing("Couldn't read this sandbox folder.")
        }
    }

    private suspend fun report(message: String) { if (message.isNotEmpty()) _messages.send(message) }

    companion object {
        /** Extensions shown in the in-app text view (besides any `text/` type). */
        private val textExtensions = setOf(
            "txt", "md", "markdown", "csv", "tsv", "json", "jsonl", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf",
            "log", "py", "js", "ts", "kt", "kts", "java", "c", "h", "cpp", "hpp", "rs", "go", "rb", "sh", "sql", "css",
            "html", "htm", "tex", "rst", "srt", "vtt",
        )

        fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

        /** Whether the file is shown in the app as text (by its name; [SandboxText] still checks the bytes). */
        fun isText(name: String): Boolean =
            extension(name) in textExtensions || URLConnection.guessContentTypeFromName(name)?.startsWith("text/") == true

        /** The type other apps are offered the file as; null lets them decide. */
        fun mimeType(name: String): String? {
            val ext = extension(name)
            return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: URLConnection.guessContentTypeFromName(name)
                ?: app.stillwater.ingest.MediaTypes.mimeForExtension(ext)
                ?: if (ext in textExtensions) "text/plain" else null
        }
    }
}
