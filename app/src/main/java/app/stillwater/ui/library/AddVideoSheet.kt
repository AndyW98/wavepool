package app.stillwater.ui.library

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import app.stillwater.data.local.FolderOverview
import app.stillwater.extract.LinkInfo
import app.stillwater.extract.Quality
import app.stillwater.ui.LinkPreview
import app.stillwater.ui.mediaCount
import app.stillwater.ui.components.formatDuration
import coil3.compose.AsyncImage
import app.stillwater.ui.PickedFile
import app.stillwater.ui.theme.Sw

/** One sheet, two entry points (link / files), both feeding the same ingestion pipeline: see [AddFilesPanel]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddVideoSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Sw.Sidebar) { content() }
}

/** What is in the sheet. */
@Composable
fun AddFilesPanel(
    folders: FolderOverview?,
    initialFolderId: Long?,
    preview: LinkPreview,
    initialUrl: String = "",
    onUrlChanged: (String) -> Unit,
    onLookCloser: (String) -> Unit = {},
    onDismiss: () -> Unit,
    onAddLink: (url: String, folderId: Long?, quality: Quality) -> Unit,
    onAddPlaylist: (playlist: LinkInfo.Playlist, folderId: Long?, quality: Quality) -> Unit,
    onSubscribe: (playlist: LinkInfo.Playlist, folderId: Long?, quality: Quality, addExisting: Boolean) -> Unit = { _, _, _, _ -> },
    defaultQuality: Quality = Quality.BEST,
    onAddFiles: (files: List<PickedFile>, keepInPlace: Boolean, folderId: Long?) -> Unit,
) {
    val context = LocalContext.current
    var url by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var keepInPlace by rememberSaveable { mutableStateOf(false) }
    var folderId by rememberSaveable { mutableStateOf(initialFolderId) }
    var quality by rememberSaveable { mutableStateOf(defaultQuality) }
    var subscribe by rememberSaveable { mutableStateOf(false) }
    var addExisting by rememberSaveable { mutableStateOf(false) }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    LaunchedEffect(url) { onUrlChanged(url) }

    val ready = (preview as? LinkPreview.Ready)?.takeIf { it.url == url.trim() }
    val found = (ready?.info as? LinkInfo.Playlist)?.takeIf { it.foundOnPage }
    // Positions in the list, not addresses: those can be long, and this is saved with the screen.
    var chosen by rememberSaveable(url.trim(), ready?.closer, found?.entries?.size) {
        mutableStateOf(found?.let { suggestedItems(it.entries, ready.alreadyHave) }.orEmpty())
    }
    fun submitLink() {
        if (found != null && chosen.isEmpty()) return
        askNotificationsOnce()
        when (val info = ready?.info) {
            is LinkInfo.Playlist -> if (info.foundOnPage) onAddPlaylist(info.copy(entries = chosen.sorted().map(info.entries::get)), folderId, quality)
                else if (subscribe) onSubscribe(info, folderId, quality, addExisting) else onAddPlaylist(info, folderId, quality)
            else -> onAddLink(url.trim(), folderId, quality)
        }
        onDismiss()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        // Persist the read grant: ingestion runs in a background worker, and references need it forever.
        val picked = uris.map { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val (name, size) = nameAndSize(context, uri)
            PickedFile(uri.toString(), name, size)
        }
        askNotificationsOnce()
        onAddFiles(picked, keepInPlace, folderId)
        onDismiss()
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Add files", style = MaterialTheme.typography.titleLarge)

        FolderPicker(folders, folderId) { folderId = it }

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Link") },
            placeholder = { Text("https://…") },
            leadingIcon = { Icon(Icons.Rounded.Link, null) },
            trailingIcon = {
                IconButton(onClick = { clipboardText(context)?.let { url = it.trim() } }) {
                    Icon(Icons.Rounded.ContentPaste, "Paste")
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (url.isNotBlank()) submitLink() }),
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Sw.Content, focusedContainerColor = Sw.Content),
        )
        LinkPreviewPanel(preview.takeIf { previewUrl(it) == url.trim() }, quality) { quality = it }
        if (found != null) FoundOnPage(found.entries, ready.alreadyHave, chosen) { chosen = it }
        val canLookCloser = when (preview) {
            is LinkPreview.Ready -> ready != null && !preview.closer && (found != null || ready.info is LinkInfo.Single)
            is LinkPreview.Failed -> preview.url == url.trim() && !preview.closer
            else -> false
        }
        if (canLookCloser) {
            TextButton(onClick = { onLookCloser(url.trim()) }, modifier = Modifier.testTag("look-closer")) { Text("Look more closely for videos and images") }
        }
        if (url.isBlank()) {
            Text(
                "Paste a link to a video page (YouTube, Vimeo and most video sites), a playlist, " +
                    "a page with videos or images, or a direct link to a video, image, PDF or other file. It's downloaded into this device's library.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            )
        }
        val playlist = (ready?.info as? LinkInfo.Playlist)?.takeUnless { it.foundOnPage }
        if (playlist != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Keep checking for new videos", style = MaterialTheme.typography.bodyLarge)
                    Text("New uploads are added automatically every few hours.", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
                }
                Switch(checked = subscribe, onCheckedChange = { subscribe = it })
            }
            if (subscribe) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Also add the ${playlist.entries.size} current videos", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = addExisting, onCheckedChange = { addExisting = it })
                }
            }
        }
        Button(
            onClick = ::submitLink,
            enabled = url.isNotBlank() && (found == null || chosen.isNotEmpty()),
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
        ) {
            Text(
                when (val info = ready?.info) {
                    is LinkInfo.Playlist -> {
                        val n = info.entries.size - (ready?.alreadyHave?.size ?: 0)
                        when {
                            info.foundOnPage -> if (chosen.isEmpty()) "Choose what to add" else "Add " + mediaCount(chosen.map(info.entries::get))
                            subscribe && addExisting -> "Subscribe & add $n videos"
                            subscribe -> "Subscribe"
                            else -> "Add $n videos"
                        }
                    }
                    is LinkInfo.Single -> when {
                        ready?.existing != null -> "Add again"
                        info.media == LinkInfo.MediaType.IMAGE -> "Add image"
                        else -> "Add video"
                    }
                    null -> "Add link"
                },
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            HorizontalDivider(Modifier.weight(1f), color = Sw.Hairline)
            Text("or", color = Sw.TextMuted, modifier = Modifier.padding(horizontal = 12.dp))
            HorizontalDivider(Modifier.weight(1f), color = Sw.Hairline)
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Keep files where they are", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (keepInPlace) "Only indexed; the original file stays put" else "Files are copied into the library",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                )
            }
            Switch(checked = keepInPlace, onCheckedChange = { keepInPlace = it })
        }
        FilledTonalButton(
            onClick = { picker.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
        ) {
            Icon(Icons.Rounded.FolderOpen, null)
            Spacer(Modifier.width(8.dp))
            Text("Choose videos, PDFs or other files")
        }
        Spacer(Modifier.height(4.dp))
    }
}

private fun previewUrl(p: LinkPreview): String? = when (p) {
    LinkPreview.Idle -> null
    is LinkPreview.Loading -> p.url
    is LinkPreview.Ready -> p.url
    is LinkPreview.Failed -> p.url
}

/** MeTube-style preview of what the link is, with a quality choice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkPreviewPanel(preview: LinkPreview?, quality: Quality, onQuality: (Quality) -> Unit) {
    when (preview) {
        null, LinkPreview.Idle -> Unit
        is LinkPreview.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(if (preview.closer) "Looking more closely at the page…" else "Reading link…", color = Sw.TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 10.dp))
        }
        is LinkPreview.Failed -> Text(
            "Couldn't read this link: ${preview.message} You can still try adding it.",
            color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall,
        )
        is LinkPreview.Ready -> Surface(color = Sw.Content, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val info = preview.info
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.width(112.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small).background(Sw.CardHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        val thumb = (info as? LinkInfo.Single)?.thumbnailUrl
                        if (thumb != null) {
                            AsyncImage(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(
                                if (info is LinkInfo.Playlist) Icons.AutoMirrored.Rounded.PlaylistPlay else Icons.Rounded.Movie,
                                null, tint = Sw.TextMuted,
                            )
                        }
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(
                            info.title ?: "Untitled", style = MaterialTheme.typography.titleSmall, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = Sw.Text,
                        )
                        val meta = when (info) {
                            is LinkInfo.Single -> listOfNotNull(
                                info.uploader, formatDuration(info.durationSec?.let { (it * 1000).toLong() }), info.site?.let { if (it == app.stillwater.ingest.PageScanningExtractor.SITE) "Found on page" else it.takeIf { s -> s != "Generic" } },
                            )
                            is LinkInfo.Playlist ->
                                if (info.foundOnPage) listOf("Found ${mediaCount(info.entries)} on this page")
                                else listOfNotNull("Playlist · ${info.entries.size} videos", info.uploader)
                        }
                        if (meta.isNotEmpty()) {
                            Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (preview.existing != null) {
                    Text(
                        "Already in your library: \u201C${preview.existing.title}\u201D",
                        style = MaterialTheme.typography.bodySmall, color = Sw.Warning,
                    )
                }
                if (info is LinkInfo.Playlist && !info.foundOnPage && preview.alreadyHave.isNotEmpty()) {
                    Text(
                        "${preview.alreadyHave.size} of ${info.entries.size} are already in your library and will be skipped.",
                        style = MaterialTheme.typography.bodySmall, color = Sw.Warning,
                    )
                }
                if (info is LinkInfo.Playlist && !info.foundOnPage && info.entries.isNotEmpty()) {
                    Text(
                        info.entries.take(3).joinToString("\n") { "• " + (it.title ?: it.url) } + if (info.entries.size > 3) "\n…" else "",
                        style = MaterialTheme.typography.bodySmall, color = Sw.TextDim, maxLines = 4,
                    )
                }
                val options = when (info) {
                    is LinkInfo.Single -> Quality.optionsFor(info.heights)
                    is LinkInfo.Playlist -> if (info.entries.none { it.media == LinkInfo.MediaType.VIDEO }) emptyList() else listOf(Quality.BEST, Quality.P1080, Quality.P720, Quality.P480)
                }
                if (options.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        options.forEach { q ->
                            FilterChip(
                                selected = q == quality, onClick = { onQuality(q) }, label = { Text(q.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Sw.Card, labelColor = Sw.TextDim,
                                    selectedContainerColor = Sw.AccentDeep, selectedLabelColor = Sw.Text,
                                ),
                                border = null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FolderPicker(folders: FolderOverview?, selected: Long?, onSelect: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = folders?.folders?.firstOrNull { it.id == selected }?.name ?: "Unsorted"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Folder", color = Sw.TextDim, modifier = Modifier.padding(end = 8.dp))
        Column {
            TextButton(onClick = { open = true }) { Text(name) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("Unsorted") }, onClick = { onSelect(null); open = false })
                folders?.folders?.forEach { f ->
                    DropdownMenuItem(text = { Text(f.name) }, onClick = { onSelect(f.id); open = false })
                }
            }
        }
    }
}

private fun clipboardText(context: Context): String? {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private fun nameAndSize(context: Context, uri: Uri): Pair<String?, Long?> = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) to (if (c.isNull(1)) null else c.getLong(1)) else null
    }
}.getOrNull() ?: (null to null)
