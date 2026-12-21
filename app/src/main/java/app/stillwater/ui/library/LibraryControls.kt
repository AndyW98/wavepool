package app.stillwater.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.DriveFolderUpload
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.stillwater.core.model.FileKind
import app.stillwater.data.local.FolderOverview
import app.stillwater.ui.theme.Sw

/** Sort, filter and grid/list toggle above the videos. */
@Composable
fun ListControls(options: ListOptions, showFavorites: Boolean, onChange: ((ListOptions) -> ListOptions) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        MenuButton(Icons.AutoMirrored.Rounded.Sort, options.sort.label, SortOrder.entries.map { it.label to { onChange { o -> o.copy(sort = it) } } }, options.sort.label)
        val filters = QuickFilter.entries.filter { showFavorites || it != QuickFilter.FAVORITES }
        MenuButton(
            Icons.Rounded.FilterList,
            if (options.filter == QuickFilter.ALL) "Filter" else options.filter.label,
            filters.map { it.label to { onChange { o -> o.copy(filter = it) } } },
            options.filter.label,
            highlighted = options.filter != QuickFilter.ALL,
        )
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { onChange { it.copy(view = if (it.view == ViewMode.GRID) ViewMode.LIST else ViewMode.GRID) } }) {
            Icon(
                if (options.view == ViewMode.GRID) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                if (options.view == ViewMode.GRID) "Show as list" else "Show as grid", tint = Sw.TextDim,
            )
        }
    }
}

/** All / Videos / PDFs / Other chips; call only when [showKindChips] says so. */
@Composable
fun KindChips(active: FileKind?, onSelect: (FileKind?) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf<Pair<String, FileKind?>>("All" to null, "Videos" to FileKind.VIDEO, "PDFs" to FileKind.PDF, "Notes" to FileKind.MARKDOWN, "Other" to FileKind.OTHER)
            .forEach { (label, kind) ->
                FilterChip(active == kind, { onSelect(kind) }, { Text(label) })
            }
    }
}

@Composable
internal fun MenuButton(icon: ImageVector, label: String, items: List<Pair<String, () -> Unit>>, current: String, highlighted: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Icon(icon, null, Modifier.size(18.dp), tint = if (highlighted) Sw.Accent else Sw.TextDim)
            Spacer(Modifier.width(6.dp))
            Text(label, color = if (highlighted) Sw.Accent else Sw.TextDim, style = MaterialTheme.typography.labelLarge)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { (text, action) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    trailingIcon = { if (text == current) Icon(Icons.Rounded.Check, null, tint = Sw.Accent) },
                    onClick = { action(); open = false },
                )
            }
        }
    }
}

/** Replaces the header while videos are selected. Actions depend on whose videos they are. */
@Composable
fun SelectionBar(
    count: Int,
    readOnly: Boolean,
    folders: FolderOverview?,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    onMove: (Long?) -> Unit,
    onDelete: () -> Unit,
    onWatched: (Boolean) -> Unit,
    onFavorite: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onTag: (String) -> Unit = {},
    /** "Mark watched" only applies when every selected item is a video. */
    allVideos: Boolean = true,
    /** "Open with" another app, for exactly one of this device's files; null hides it. */
    onOpenWith: (() -> Unit)? = null,
    /** Sets what the selected files are for (#65); null hides it. */
    onSetRole: ((app.stillwater.core.model.ContentRole?) -> Unit)? = null,
    /** "Share…" through Android's chooser (this device's files only); null hides it. */
    onShare: (() -> Unit)? = null,
    /** "Save a copy…" of exactly one of this device's files to Files, Drive, etc.; null hides it. */
    onSaveCopy: (() -> Unit)? = null,
    /** The assistant's sandboxes (id to name) "Copy to sandbox…" offers (#19); empty hides it (AI off). */
    sandboxes: List<Pair<String, String>> = emptyList(),
    /** Copies the selected files into the top of the chosen sandbox's folder; null hides it. */
    onCopyToSandbox: ((String) -> Unit)? = null,
) {
    var choosingSandbox by remember { mutableStateOf(false) }
    var choosingRole by remember { mutableStateOf(false) }
    var tagging by remember { mutableStateOf(false) }
    var moveOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Surface(color = Sw.AccentDeep, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            IconButton(onClick = onClear) { Icon(Icons.Rounded.Close, "Clear selection") }
            Text("$count selected", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            onOpenWith?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open with") } }
            if (readOnly) {
                IconButton(onClick = onDownload) { Icon(Icons.Rounded.Download, "Download to this device") }
            } else {
                Box {
                    IconButton(onClick = { moveOpen = true }) { Icon(Icons.Rounded.DriveFileMove, "Move") }
                    DropdownMenu(expanded = moveOpen, onDismissRequest = { moveOpen = false }) {
                        DropdownMenuItem(text = { Text("Unsorted") }, onClick = { onMove(null); moveOpen = false })
                        folders?.folders?.forEach { f -> DropdownMenuItem(text = { Text(f.name) }, onClick = { onMove(f.id); moveOpen = false }) }
                    }
                }
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Rounded.Delete, "Delete", tint = Sw.Danger) }
            }
            // Less frequent actions live in a menu so the bar fits on phones.
            var more by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, "More actions") }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    DropdownMenuItem(text = { Text("Select all") }, leadingIcon = { Icon(Icons.Rounded.SelectAll, null) }, onClick = { more = false; onSelectAll() })
                    if (onShare != null) {
                        DropdownMenuItem(text = { Text("Share…") }, leadingIcon = { Icon(Icons.Rounded.Share, null) }, onClick = { more = false; onShare() })
                    }
                    if (onSaveCopy != null) {
                        DropdownMenuItem(text = { Text("Save a copy…") }, leadingIcon = { Icon(Icons.Rounded.SaveAlt, null) }, onClick = { more = false; onSaveCopy() })
                    }
                    if (onCopyToSandbox != null && sandboxes.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text("Copy to sandbox…") }, leadingIcon = { Icon(Icons.Rounded.DriveFolderUpload, null) },
                            onClick = { more = false; choosingSandbox = true },
                        )
                    }
                    if (allVideos) {
                        DropdownMenuItem(text = { Text("Mark watched") }, leadingIcon = { Icon(Icons.Rounded.Visibility, null) }, onClick = { more = false; onWatched(true) })
                        DropdownMenuItem(text = { Text("Mark unwatched") }, leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null) }, onClick = { more = false; onWatched(false) })
                    }
                    if (!readOnly) {
                        DropdownMenuItem(text = { Text("Add to favourites") }, leadingIcon = { Icon(Icons.Rounded.Star, null) }, onClick = { more = false; onFavorite(true) })
                        DropdownMenuItem(text = { Text("Remove from favourites") }, leadingIcon = { Icon(Icons.Rounded.StarBorder, null) }, onClick = { more = false; onFavorite(false) })
                        DropdownMenuItem(text = { Text("Add tag…") }, leadingIcon = { Icon(Icons.Rounded.Tag, null) }, onClick = { more = false; tagging = true })
                        if (onSetRole != null) {
                            DropdownMenuItem(text = { Text("File type…") }, leadingIcon = { Icon(Icons.Rounded.Category, null) }, onClick = { more = false; choosingRole = true })
                        }
                    }
                }
            }
        }
    }
    if (choosingSandbox && onCopyToSandbox != null) {
        AlertDialog(
            onDismissRequest = { choosingSandbox = false },
            containerColor = Sw.Sidebar,
            title = { Text("Copy ${if (count == 1) "1 file" else "$count files"} to a sandbox") },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text(
                        "A copy goes into the top of the sandbox's folder, where the assistant can work on it. " +
                            "The library file stays as it is.",
                        style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
                    )
                    sandboxes.forEach { (id, name) ->
                        TextButton(onClick = { choosingSandbox = false; onCopyToSandbox(id) }) { Text(name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosingSandbox = false }) { Text("Cancel") } },
        )
    }
    if (tagging) app.stillwater.ui.shell.NameDialog("Add tag to $count files", "", "Add", { tagging = false }) { onTag(it); tagging = false }
    if (choosingRole && onSetRole != null) {
        RoleDialog(title = "What type of file is this?", allowClear = true, onPick = { choosingRole = false; onSetRole(it) },
            onDismiss = { choosingRole = false })
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${if (count == 1) "1 file" else "$count files"}?") },
            text = { Text("Copied and downloaded files are removed from this device. Linked files are left untouched.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete", color = Sw.Danger) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

/**
 * "What type of file is this?" (#65): book or other. [allowClear] offers "Not set";
 * otherwise "Skip" picks nothing ([onPick] gets null either way).
 */
@Composable
fun RoleDialog(title: String, allowClear: Boolean, onPick: (app.stillwater.core.model.ContentRole?) -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Sw.Sidebar,
        title = { Text(title) },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("Books can be read aloud. Unset files keep every feature. " +
                    "You can change this later.", style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                app.stillwater.core.model.ContentRole.entries.forEach { role ->
                    TextButton(onClick = { onPick(role) }) { Text(if (role == app.stillwater.core.model.ContentRole.OTHER) "Other PDF" else role.label) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(null) }) { Text(if (allowClear) "Not set" else "Skip") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
