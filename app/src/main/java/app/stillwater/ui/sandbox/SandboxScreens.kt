package app.stillwater.ui.sandbox

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stillwater.ai.workspace.SandboxEntry
import app.stillwater.ai.workspace.SandboxFiles
import app.stillwater.ai.workspace.SandboxLimits
import app.stillwater.source.OpenTarget
import app.stillwater.ui.ShareFiles
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.EmptyState
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.files.EntrySort
import app.stillwater.ui.files.EntrySortControls
import app.stillwater.ui.files.FileBrowserFrame
import app.stillwater.ui.files.FileBrowserNav
import app.stillwater.ui.files.FileBrowserSource
import app.stillwater.ui.files.FileEntryRow
import app.stillwater.ui.openExternally
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/**
 * One folder of an assistant sandbox: its folders and files (never library rows), opened, shared or deleted from
 * here. Drawn in the shared file browser (#151), the same frame as the library, labelled with the sandbox so the
 * owner can tell where an action lands. [onOpenFolder] opens a child folder and [onOpenCrumb] an ancestor from the
 * breadcrumbs; system Back goes up a folder.
 *
 * Both the file manager's sandbox screen ([showBack] true: a Back button before the breadcrumbs) and the chat
 * workspace's Files tabs mount this, so they look and behave the same.
 */
@Composable
internal fun SandboxFolderScreen(
    sandboxId: String,
    path: String,
    onBack: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenText: (String) -> Unit,
    onMessage: (String) -> Unit,
    /** Opens the sandbox's activity log (#20). */
    onOpenActivity: () -> Unit = {},
    /** Shows the Back button (the file manager's screen); the chat workspace has its own way back. */
    showBack: Boolean = true,
    refreshKey: Any? = null,
    /** Opens an ancestor folder from the breadcrumbs; defaults to [onOpenFolder]. */
    onOpenCrumb: (String) -> Unit = onOpenFolder,
    /** A parallel task's worktree note shown under the storage label (#84). */
    scope: String? = null,
    /** The name shown until the sandbox loads. */
    initialName: String = "Sandbox",
) {
    val c = appContainer()
    val context = LocalContext.current
    val vm: SandboxBrowserViewModel = viewModel(key = "sandbox-$sandboxId-$path") {
        SandboxBrowserViewModel(
            c.sandboxes, c.sandboxLocks, sandboxId, path,
            contentUri = { file -> runCatching { FileProvider.getUriForFile(context, c.fileProviderAuthority, file).toString() }.getOrNull() },
            copy = c.sandboxCopy,
            activity = c.sandboxActivity,
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val pendingDelete by vm.pendingDelete.collectAsStateWithLifecycle()
    val deleting by vm.deleting.collectAsStateWithLifecycle()
    val launcher = rememberCoroutineScope()
    var query by rememberSaveable(sandboxId, path) { mutableStateOf("") }
    var sortName by rememberSaveable(sandboxId) { mutableStateOf(EntrySort.NAME.name) }
    val sort = EntrySort.entries.firstOrNull { it.name == sortName } ?: EntrySort.NAME
    LaunchedEffect(vm) { vm.messages.collect(onMessage) }
    LaunchedEffect(vm, refreshKey) { if (refreshKey != null) vm.refresh() }
    // The assistant may have changed the folder while another screen was showing.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    val openWith: (OpenTarget.External) -> Unit = { target ->
        if (!openExternally(context, target)) onMessage("No app on this device can open this file")
    }
    val share: (OpenTarget.External) -> Unit = { target ->
        if (!ShareFiles.start(context, listOf(target))) onMessage("No app on this device can take this file")
    }

    val ready = state as? SandboxFolderState.Ready
    val source = FileBrowserSource.sandbox(ready?.sandbox?.name ?: initialName, copyToLibrary = vm.canCopyToLibrary, scope = scope)
    FileBrowserFrame(
        source = source,
        crumbs = FileBrowserNav.sandboxCrumbs(path),
        onCrumb = { onOpenCrumb(it.target) },
        modifier = Modifier.fillMaxSize().background(Sw.Content),
        subtitle = ready?.let { "${SandboxFiles.formatSize(it.usedBytes)} of ${SandboxFiles.formatSize(SandboxLimits.QUOTA_BYTES)} used" },
        query = query,
        onQuery = { query = it },
        leading = if (showBack) ({ IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } }) else null,
        actions = {
            if (source.capabilities.activity) {
                if (showBack) IconButton(onClick = onOpenActivity) { Icon(Icons.Rounded.History, "Activity", tint = Sw.TextDim) }
                else TextButton(onClick = onOpenActivity) { Text("Activity") }
            }
            IconButton(onClick = vm::refresh) { Icon(Icons.Rounded.Refresh, "Refresh", tint = Sw.TextDim) }
        },
        controls = { if (ready != null && ready.entries.isNotEmpty()) EntrySortControls(sort, { sortName = it.name }) },
    ) {
        when (val s = state) {
            SandboxFolderState.Loading -> Unit
            is SandboxFolderState.Missing -> EmptyState(Icons.Rounded.FolderOff, "Not found", s.message)
            is SandboxFolderState.Ready -> {
                val shown = FileBrowserNav.arrange(s.entries, sort, query)
                when {
                    s.entries.isEmpty() -> EmptyState(
                        Icons.Rounded.Folder, if (path.isEmpty()) "This sandbox is empty" else "This folder is empty",
                        "Files the assistant saves in this sandbox show up here. They stay separate from your library.",
                    )
                    shown.isEmpty() -> EmptyState(Icons.Rounded.Search, "No matches", "Nothing named \"$query\" in this folder.")
                    else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                        items(shown, key = { it.path }) { entry ->
                            FileEntryRow(
                                entry,
                                capabilities = source.capabilities,
                                isText = SandboxBrowserViewModel.isText(entry.name),
                                onClick = {
                                    if (entry.folder) onOpenFolder(entry.path)
                                    else launcher.launch {
                                        when (val open = vm.open(entry)) {
                                            is SandboxOpen.Text -> onOpenText(open.path)
                                            is SandboxOpen.External -> openWith(open.target)
                                            null -> Unit
                                        }
                                    }
                                },
                                onOpenWith = { launcher.launch { vm.target(entry)?.let(openWith) } },
                                onShare = { launcher.launch { vm.target(entry)?.let(share) } },
                                onCopyToLibrary = { vm.copyToLibrary(entry) },
                                onDelete = { vm.askDelete(entry) },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            containerColor = Sw.Sidebar,
            title = { Text("Delete \"${entry.name}\"?") },
            text = {
                Text(
                    if (entry.folder) "The folder and everything in it are deleted from this sandbox. This can't be undone."
                    else "The file is deleted from this sandbox. This can't be undone.",
                    style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim,
                )
            },
            confirmButton = {
                ProgressButton("Delete", onClick = vm::confirmDelete, running = deleting, runningLabel = "Deleting…")
            },
            dismissButton = { TextButton(onClick = vm::cancelDelete, enabled = !deleting) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun Header(title: String, subtitle: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

/** A text file in a sandbox, read-only (the assistant's files are changed by the assistant, not edited here). */
@Composable
internal fun SandboxTextScreen(sandboxId: String, path: String, onBack: () -> Unit, onMessage: (String) -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val vm: SandboxTextViewModel = viewModel(key = "sandbox-text-$sandboxId-$path") { SandboxTextViewModel(c.sandboxes, sandboxId, path) }
    val browser: SandboxBrowserViewModel = viewModel(key = "sandbox-text-actions-$sandboxId-$path") {
        SandboxBrowserViewModel(
            c.sandboxes, c.sandboxLocks, sandboxId, path.substringBeforeLast('/', ""),
            contentUri = { file -> runCatching { FileProvider.getUriForFile(context, c.fileProviderAuthority, file).toString() }.getOrNull() },
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(browser) { browser.messages.collect(onMessage) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.reload() }
    val entry = SandboxEntry(path, folder = false, size = (state as? SandboxTextState.Ready)?.size ?: 0)
    val openWith = {
        scope.launch {
            browser.target(entry)?.let { if (!openExternally(context, it)) onMessage("No app on this device can open this file") }
        }
        Unit
    }

    Column(Modifier.fillMaxSize().background(Sw.Content)) {
        Header(
            title = entry.name,
            subtitle = buildString {
                append("Sandbox file · read-only")
                (state as? SandboxTextState.Ready)?.let { append(" · ${SandboxFiles.formatSize(it.size)}") }
            },
            onBack = onBack,
            actions = {
                IconButton(onClick = openWith) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open with", tint = Sw.TextDim) }
                IconButton(onClick = {
                    scope.launch {
                        browser.target(entry)?.let { if (!ShareFiles.start(context, listOf(it))) onMessage("No app on this device can take this file") }
                    }
                }) { Icon(Icons.Rounded.Share, "Share", tint = Sw.TextDim) }
            },
        )
        when (val s = state) {
            SandboxTextState.Loading -> Unit
            is SandboxTextState.Missing -> EmptyState(Icons.Rounded.FolderOff, "Not found", s.message)
            SandboxTextState.NotText -> EmptyState(
                Icons.Rounded.InsertDriveFile, "Not a text file", "Wave Pool can't show this file. Open it in another app instead.",
            ) { TextButton(onClick = openWith) { Text("Open with…") } }
            is SandboxTextState.Ready -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                if (s.truncated) {
                    Text(
                        "Showing the first ${SandboxFiles.formatSize(SandboxText.MAX_BYTES.toLong())}. Open it in another app to see all of it.",
                        style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                SelectionContainer {
                    Text(
                        s.text, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}
