package app.stillwater.ui.files

import app.stillwater.ai.workspace.SandboxEntry
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId

/**
 * #151: one file browser for this device's library, a peer's library and an assistant sandbox. The browser's look,
 * navigation (storage label, breadcrumbs, search, sort, selection, open) is the same for all three; only the data
 * source and what it allows change. This file is the pure model: [FileBrowserSource] says where the browser is and
 * what it may do there, [Crumb]s say where in it. The composables live in `FileBrowser.kt`.
 *
 * Rows from different sources never share a list (locked decision 4): each mount shows one source's rows, and
 * cross-device search stays grouped per device.
 */
internal enum class FileSourceKind {
    /** This device's library (`local_files`). */
    LIBRARY,

    /** An allowlisted peer's library, streamed and read-only (`remote_files`). */
    PEER,

    /** One assistant sandbox's folder on disk (never library rows). */
    SANDBOX,
}

/**
 * What a source lets the owner do. Mounts hide actions whose flag is false, so the browser never implies the same
 * permissions everywhere. The flags describe what each source supports today; they don't add new operations.
 */
internal data class FileCapabilities(
    /** Paths nest (sandbox folders); false for the library's flat folders and filters. */
    val nestedFolders: Boolean,
    /** Create, rename and delete library folders. */
    val manageFolders: Boolean,
    /** "Add files" (links and picked files). */
    val addFiles: Boolean,
    val favourites: Boolean,
    val tags: Boolean,
    /** Long-press multi-select with the selection bar. */
    val multiSelect: Boolean,
    /** Move to folder, mark watched, set PDF type. */
    val organise: Boolean,
    val delete: Boolean,
    val openWith: Boolean,
    val share: Boolean,
    /** Explicit "Download to this device" (peers only: streaming is the default for anything remote). */
    val download: Boolean,
    val copyToLibrary: Boolean,
    val copyToSandbox: Boolean,
    /** "All devices" search, grouped per device. */
    val searchAllDevices: Boolean,
    /** Opens the sandbox's activity log. */
    val activity: Boolean,
) {
    /** Nothing here changes files in this place. */
    val readOnly: Boolean get() = !manageFolders && !addFiles && !organise && !delete

    companion object {
        /** This device's library: everything the library does today. */
        fun library(aiOn: Boolean) = FileCapabilities(
            nestedFolders = false, manageFolders = true, addFiles = true, favourites = true, tags = true,
            multiSelect = true, organise = true, delete = true, openWith = true, share = true, download = false,
            copyToLibrary = false, copyToSandbox = aiOn, searchAllDevices = true, activity = false,
        )

        /** A peer: browse and stream only, with an explicit per-item or multi-select download. */
        val PEER = FileCapabilities(
            nestedFolders = false, manageFolders = false, addFiles = false, favourites = false, tags = false,
            multiSelect = true, organise = false, delete = false, openWith = false, share = false, download = true,
            copyToLibrary = false, copyToSandbox = false, searchAllDevices = true, activity = false,
        )

        /** A sandbox folder: open, open with, share, copy to library (when wired) and delete, one entry at a time. */
        fun sandbox(copyToLibrary: Boolean) = FileCapabilities(
            nestedFolders = true, manageFolders = false, addFiles = false, favourites = false, tags = false,
            multiSelect = false, organise = false, delete = true, openWith = true, share = true, download = false,
            copyToLibrary = copyToLibrary, copyToSandbox = false, searchAllDevices = false, activity = true,
        )
    }
}

/**
 * Where a browser is: the kind of storage, its name (the peer's or sandbox's) and what it allows. [label] is the
 * always-visible storage context, so the owner can tell which place an action would change.
 */
internal data class FileBrowserSource(
    val kind: FileSourceKind,
    val name: String,
    val capabilities: FileCapabilities,
    /** A peer's reachability; null for this device and sandboxes. */
    val online: Boolean? = null,
    /** Narrows a sandbox's label to a parallel task's worktree (#84), e.g. "Worktree: wt-chat". */
    val scope: String? = null,
) {
    val label: String
        get() = when (kind) {
            FileSourceKind.LIBRARY -> "This device · Library"
            FileSourceKind.PEER -> "$name · " + if (online == false) "offline" else "streamed · read-only"
            FileSourceKind.SANDBOX -> "Sandbox: $name · files"
        }

    companion object {
        fun library(aiOn: Boolean) = FileBrowserSource(FileSourceKind.LIBRARY, "This device", FileCapabilities.library(aiOn))

        fun peer(name: String, online: Boolean?) = FileBrowserSource(FileSourceKind.PEER, name, FileCapabilities.PEER, online)

        /** The library source for [entry]: this device, or the peer it names. */
        fun forEntry(entry: SourceEntry?, id: SourceId, aiOn: Boolean): FileBrowserSource =
            if (id == SourceId.ThisDevice) library(aiOn) else peer(entry?.name ?: "Peer", entry?.online)

        fun sandbox(name: String, copyToLibrary: Boolean, scope: String? = null) =
            FileBrowserSource(FileSourceKind.SANDBOX, name, FileCapabilities.sandbox(copyToLibrary), scope = scope)
    }
}

/** One step of the breadcrumb trail. [target] is what tapping it opens: a sandbox path, or a library filter key. */
internal data class Crumb(val label: String, val target: String)

/** Navigation shared by the mounts: breadcrumbs, going up, and arranging a folder's entries. */
internal object FileBrowserNav {
    const val SANDBOX_ROOT = "Sandbox files"
    const val LIBRARY_ROOT = "All files"

    /** Root, then one crumb per folder of [path] ("a/b" → Sandbox files › a › b). */
    fun sandboxCrumbs(path: String): List<Crumb> {
        val parts = path.split('/').filter { it.isNotEmpty() }
        return listOf(Crumb(SANDBOX_ROOT, "")) + parts.indices.map { i -> Crumb(parts[i], parts.take(i + 1).joinToString("/")) }
    }

    /** The library's folders are flat: All files, then the folder, tag or filter being shown (if any). */
    fun libraryCrumbs(title: String, atRoot: Boolean): List<Crumb> =
        if (atRoot) listOf(Crumb(LIBRARY_ROOT, ""))
        else listOf(Crumb(LIBRARY_ROOT, ""), Crumb(title, "current"))

    /** The folder above [path]; "" for the root's children and the root itself. */
    fun parent(path: String): String = path.trimEnd('/').substringBeforeLast('/', "")

    /** Folders first, then by [sort]; [query] keeps names containing it (any case). */
    fun arrange(entries: List<SandboxEntry>, sort: EntrySort, query: String): List<SandboxEntry> {
        val q = query.trim()
        val shown = if (q.isEmpty()) entries else entries.filter { it.name.contains(q, ignoreCase = true) }
        val byName = compareBy<SandboxEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val order = when (sort) {
            EntrySort.NAME -> byName
            EntrySort.LARGEST -> compareByDescending<SandboxEntry> { it.size }.then(byName)
            EntrySort.TYPE -> compareBy<SandboxEntry> { it.name.substringAfterLast('.', "").lowercase() }.then(byName)
        }
        return shown.sortedWith(compareBy<SandboxEntry> { !it.folder }.then(order))
    }
}

/** How a sandbox folder's entries are ordered (folders always come first). */
internal enum class EntrySort(val label: String) { NAME("Name A–Z"), LARGEST("Largest"), TYPE("Type") }
