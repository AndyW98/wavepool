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
import app.stillwater.ui.openExternally
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/**
 * One folder of an assistant sandbox in the file manager: its folders and files (never library rows), opened,
 * shared or deleted from here. [onOpenFolder] and [onOpenText] push the next screen; system Back goes up a folder.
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
    showHeader: Boolean = true,
    refreshKey: Any? = null,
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
    val scope = rememberCoroutineScope()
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

    Column(Modifier.fillMaxSize().background(Sw.Content)) {
        val ready = state as? SandboxFolderState.Ready
        if (showHeader) Header(
            title = ready?.sandbox?.name ?: "Sandbox",
            subtitle = buildString {
                append(if (path.isEmpty()) "Sandbox folder" else path.replace("/", " / "))
                ready?.let { append(" · ${SandboxFiles.formatSize(it.usedBytes)} of ${SandboxFiles.formatSize(SandboxLimits.QUOTA_BYTES)} used") }
            },
            onBack = onBack,
            actions = {
                IconButton(onClick = onOpenActivity) { Icon(Icons.Rounded.History, "Activity", tint = Sw.TextDim) }
                IconButton(onClick = vm::refresh) { Icon(Icons.Rounded.Refresh, "Refresh", tint = Sw.TextDim) }
            },
        )
        when (val s = state) {
            SandboxFolderState.Loading -> Unit
            is SandboxFolderState.Missing -> EmptyState(Icons.Rounded.FolderOff, "Not found", s.message)
            is SandboxFolderState.Ready -> if (s.entries.isEmpty()) {
                EmptyState(
                    Icons.Rounded.Folder, if (path.isEmpty()) "This sandbox is empty" else "This folder is empty",
                    "Files the assistant saves in this sandbox show up here. They stay separate from your library.",
                )
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                    items(s.entries, key = { it.path }) { entry ->
                        EntryRow(
                            entry,
                            onClick = {
                                if (entry.folder) onOpenFolder(entry.path)
                                else scope.launch {
                                    when (val open = vm.open(entry)) {
                                        is SandboxOpen.Text -> onOpenText(open.path)
                                        is SandboxOpen.External -> openWith(open.target)
                                        null -> Unit
                                    }
                                }
                            },
                            onOpenWith = if (entry.folder) null else ({ scope.launch { vm.target(entry)?.let(openWith) } }),
                            onShare = if (entry.folder) null else ({ scope.launch { vm.target(entry)?.let(share) } }),
                            onCopyToLibrary = if (entry.folder || !vm.canCopyToLibrary) null else ({ vm.copyToLibrary(entry) }),
                            onDelete = { vm.askDelete(entry) },
                        )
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

@Composable
private fun EntryRow(
    entry: SandboxEntry,
    onClick: () -> Unit,
    onOpenWith: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onCopyToLibrary: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick).padding(start = 12.dp).height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = when {
            entry.folder -> Icons.Rounded.Folder
            SandboxBrowserViewModel.isText(entry.name) -> Icons.Rounded.Description
            else -> Icons.Rounded.InsertDriveFile
        }
        Icon(icon, null, tint = if (entry.folder) Sw.Accent else Sw.TextMuted, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!entry.folder) {
                Text(SandboxFiles.formatSize(entry.size), style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
            }
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Rounded.MoreVert, "Options for ${entry.name}", tint = Sw.TextMuted)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                onOpenWith?.let { open ->
                    DropdownMenuItem(
                        text = { Text("Open with…") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                        onClick = { menuOpen = false; open() },
                    )
                }
                onShare?.let { share ->
                    DropdownMenuItem(
                        text = { Text("Share…") }, leadingIcon = { Icon(Icons.Rounded.Share, null) },
                        onClick = { menuOpen = false; share() },
                    )
                }
                onCopyToLibrary?.let { copy ->
                    DropdownMenuItem(
                        text = { Text("Copy to library") }, leadingIcon = { Icon(Icons.Rounded.LibraryAdd, null) },
                        onClick = { menuOpen = false; copy() },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Delete", color = Sw.Danger) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = Sw.Danger) },
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
        Spacer(Modifier.width(4.dp))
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
