package app.stillwater.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stillwater.ai.workspace.SandboxEntry
import app.stillwater.ai.workspace.SandboxFiles
import app.stillwater.ui.components.StatusDot
import app.stillwater.ui.library.MenuButton
import app.stillwater.ui.theme.Sw

/** Test tags: every mount of the browser carries [FILE_BROWSER_TAG]; its storage label carries [FILE_CONTEXT_TAG]. */
internal const val FILE_BROWSER_TAG = "file-browser"
internal const val FILE_CONTEXT_TAG = "file-browser-context"
internal const val FILE_CRUMBS_TAG = "file-browser-crumbs"
internal const val FILE_SCOPE_TAG = "file-browser-scope"

/** From this width the search field sits in the header row; below it, a search button opens it on its own row. */
private val INLINE_SEARCH_WIDTH = 560.dp

/**
 * #151: the one file browser frame. Every place that lists files (this device's library, a peer, a sandbox in the
 * file manager, a chat workspace's Files tab) draws its rows inside this, so the storage label, breadcrumbs,
 * search, sort and selection sit in the same places. The source decides the rows and the actions; the frame never
 * mixes sources.
 *
 * - [leading]: a Back or sidebar button before the breadcrumbs.
 * - [subtitle]: counts or usage under the breadcrumbs.
 * - [onQuery]: null hides the browser's own search (the phone library searches from its app bar).
 * - [actions]: the source's header actions (Activity, Refresh …), hidden when the source doesn't support them.
 * - [controls]: sort/filter, or the selection bar while selecting.
 */
@Composable
internal fun FileBrowserFrame(
    source: FileBrowserSource,
    crumbs: List<Crumb>,
    onCrumb: (Crumb) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    query: String = "",
    onQuery: ((String) -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    controls: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.testTag(FILE_BROWSER_TAG)) {
        StorageContextBar(source)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val inlineSearch = maxWidth >= INLINE_SEARCH_WIDTH
            var searchOpen by rememberSaveable { mutableStateOf(false) }
            val showSearchRow = onQuery != null && !inlineSearch && (searchOpen || query.isNotEmpty())
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (leading != null) 4.dp else 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    leading?.invoke()
                    Column(Modifier.weight(1f)) {
                        Breadcrumbs(crumbs, onCrumb)
                        subtitle?.let {
                            Text(
                                it, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (onQuery != null) {
                        if (inlineSearch) {
                            FileSearchField(query, onQuery, Modifier.widthIn(max = 260.dp).weight(1f))
                        } else if (!showSearchRow) {
                            IconButton(onClick = { searchOpen = true }) { Icon(Icons.Rounded.Search, "Search", tint = Sw.TextDim) }
                        }
                    }
                    actions()
                }
                if (showSearchRow && onQuery != null) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        FileSearchField(
                            query, onQuery, Modifier.weight(1f),
                            onClose = { onQuery(""); searchOpen = false },
                        )
                    }
                }
            }
        }
        controls()
        content()
    }
}

/**
 * The always-visible storage label ("This device · Library", "Sandbox: Work · files", "Laptop · streamed ·
 * read-only"), so the owner can tell which place an action would change. A worktree scope shows after it.
 */
@Composable
internal fun StorageContextBar(source: FileBrowserSource, modifier: Modifier = Modifier) {
    val icon: ImageVector = when (source.kind) {
        FileSourceKind.LIBRARY -> Icons.Rounded.PhoneAndroid
        FileSourceKind.PEER -> if (source.online == false) Icons.Rounded.WifiOff else Icons.Rounded.Wifi
        FileSourceKind.SANDBOX -> Icons.Rounded.Inventory2
    }
    Column(modifier.fillMaxWidth().background(Sw.Sidebar).padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 24.dp).testTag(FILE_CONTEXT_TAG)
                .clearAndSetSemantics { contentDescription = "Storage: ${source.label}" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = if (source.kind == FileSourceKind.SANDBOX) Sw.Accent else Sw.TextDim, modifier = Modifier.size(16.dp))
            Text(
                source.label, style = MaterialTheme.typography.labelMedium, color = Sw.TextDim,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            source.online?.let { StatusDot(it, ring = Sw.Sidebar, size = 10.dp) }
        }
        source.scope?.let {
            Text(
                it, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 24.dp).testTag(FILE_SCOPE_TAG),
            )
        }
    }
}

/** Ancestors are buttons; the last crumb is the current place, shown as the heading. */
@Composable
internal fun Breadcrumbs(crumbs: List<Crumb>, onCrumb: (Crumb) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.horizontalScroll(rememberScrollState()).testTag(FILE_CRUMBS_TAG),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        crumbs.forEachIndexed { i, crumb ->
            val last = i == crumbs.lastIndex
            if (i > 0) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Sw.TextMuted, modifier = Modifier.size(18.dp))
            if (last) {
                Text(
                    crumb.label, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = if (crumbs.size > 1) 4.dp else 0.dp).semantics { heading() },
                )
            } else {
                Box(
                    Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).clickable { onCrumb(crumb) }.padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(crumb.label, style = MaterialTheme.typography.titleSmall, color = Sw.TextDim, maxLines = 1)
                }
            }
        }
    }
}

/** The browser's search box (also the phone library's app-bar search). */
@Composable
internal fun FileSearchField(query: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null) {
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = modifier.height(48.dp),
        singleLine = true,
        placeholder = { Text("Search", color = Sw.TextMuted) },
        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Sw.TextMuted) },
        trailingIcon = if (query.isNotEmpty() || onClose != null) ({
            IconButton(onClick = { if (onClose != null) onClose() else onChange("") }) { Icon(Icons.Rounded.Close, "Clear", tint = Sw.TextMuted) }
        }) else null,
        shape = MaterialTheme.shapes.medium,
        textStyle = MaterialTheme.typography.bodyMedium,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Sw.Rail, unfocusedContainerColor = Sw.Rail,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** The sort menu for nested folders, in the same place and style as the library's sort. */
@Composable
internal fun EntrySortControls(sort: EntrySort, onSort: (EntrySort) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        MenuButton(Icons.AutoMirrored.Rounded.Sort, sort.label, EntrySort.entries.map { it.label to { onSort(it) } }, sort.label)
    }
}

/** One folder or file of a nested source. Its menu only offers what [capabilities] allows. */
@Composable
internal fun FileEntryRow(
    entry: SandboxEntry,
    capabilities: FileCapabilities,
    isText: Boolean,
    onClick: () -> Unit,
    onOpenWith: () -> Unit,
    onShare: () -> Unit,
    onCopyToLibrary: () -> Unit,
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
            isText -> Icons.Rounded.Description
            else -> Icons.Rounded.InsertDriveFile
        }
        Icon(icon, null, tint = if (entry.folder) Sw.Accent else Sw.TextMuted, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(
                entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (entry.folder) FontWeight.Medium else null,
            )
            if (!entry.folder) {
                Text(SandboxFiles.formatSize(entry.size), style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
            }
        }
        val items = buildList {
            if (!entry.folder && capabilities.openWith) add(Triple("Open with…", Icons.AutoMirrored.Rounded.OpenInNew, onOpenWith))
            if (!entry.folder && capabilities.share) add(Triple("Share…", Icons.Rounded.Share, onShare))
            if (!entry.folder && capabilities.copyToLibrary) add(Triple("Copy to library", Icons.Rounded.LibraryAdd, onCopyToLibrary))
        }
        if (items.isNotEmpty() || capabilities.delete) Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Rounded.MoreVert, "Options for ${entry.name}", tint = Sw.TextMuted)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = Sw.Elevated) {
                items.forEach { (label, itemIcon, action) ->
                    DropdownMenuItem(
                        text = { Text(label) }, leadingIcon = { Icon(itemIcon, null) },
                        onClick = { menuOpen = false; action() },
                    )
                }
                if (capabilities.delete) DropdownMenuItem(
                    text = { Text("Delete", color = Sw.Danger) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = Sw.Danger) },
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
        Spacer(Modifier.width(4.dp))
    }
}
