package app.stillwater.ui.storage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.data.local.LocalFile
import app.stillwater.data.local.LocalLibrary
import app.stillwater.data.local.StorageReport
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.formatBytes
import app.stillwater.ui.settings.SettingsCard
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

private fun size(b: Long) = formatBytes(b) ?: "0 B"

/** Where the space goes, and quick ways to free some. */
@Composable
fun StorageScreen(onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<StorageReport?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    val trash by remember { c.localLibrary.trash() }.collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(refresh, trash.size) { report = c.localLibrary.storageReport() }

    Column(Modifier.fillMaxSize().background(Sw.Content)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Storage", style = MaterialTheme.typography.titleLarge)
        }
        val r = report ?: return@Column
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsCard {
                    Text("${size(r.libraryBytes)} in your library", style = MaterialTheme.typography.titleMedium)
                    if (r.totalBytes > 0) {
                        val used = r.totalBytes - r.freeBytes
                        UsageBar(listOf(r.libraryBytes to Sw.Accent, (used - r.libraryBytes).coerceAtLeast(0) to Sw.TextMuted), r.totalBytes)
                        Text(
                            "Library ${size(r.libraryBytes)} · other apps ${size((used - r.libraryBytes).coerceAtLeast(0))} · free ${size(r.freeBytes)} of ${size(r.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                        )
                    }
                    Text(
                        "Thumbnails ${size(r.thumbnailBytes)}" + if (r.linkedCount > 0) " · ${r.linkedCount} linked files use no library space" else "",
                        style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                    )
                }

                SectionLabel("Clean up", Modifier.padding(top = 8.dp))
                SettingsCard {
                    CleanupRow(
                        "Watched videos", if (r.watchedCount == 0) "Nothing watched yet" else "${r.watchedCount} videos · ${size(r.watchedBytes)}",
                        enabled = r.watchedCount > 0, action = "Delete",
                    ) {
                        confirm = "Delete ${r.watchedCount} watched videos (${size(r.watchedBytes)})? Linked files are kept." to {
                            c.localLibrary.deleteWatched(); refresh++
                        }
                    }
                    CleanupRow("Failed downloads", "${r.failedCount} items", enabled = r.failedCount > 0, action = "Clear") {
                        scope.launch { c.localLibrary.clearFailed(); refresh++ }
                    }
                }

                TrashSection(
                    trash,
                    onRestore = { v -> scope.launch { c.localLibrary.restoreFromTrash(v.id) } },
                    onDelete = { v -> confirm = "Delete “${v.title}” for good? This can't be undone." to { c.localLibrary.deleteFromTrash(v.id) } },
                    onEmpty = { confirm = "Delete all ${trash.size} files in the Trash for good? This can't be undone." to { c.localLibrary.emptyTrash() } },
                )

                if (r.byFolder.isNotEmpty()) {
                    SectionLabel("By folder", Modifier.padding(top = 8.dp))
                    SettingsCard {
                        val max = r.byFolder.maxOf { it.second }.coerceAtLeast(1)
                        r.byFolder.forEach { (name, bytes) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(0.35f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Box(Modifier.weight(0.45f).padding(horizontal = 8.dp)) { UsageBar(listOf(bytes to Sw.Accent), max) }
                                Text(size(bytes), Modifier.weight(0.2f), color = Sw.TextDim, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                if (r.largest.isNotEmpty()) {
                    SectionLabel("Biggest files", Modifier.padding(top = 8.dp))
                    SettingsCard {
                        r.largest.forEach { v -> LargeRow(v) { confirm = "Delete “${v.title}”?" to { c.localLibrary.deleteVideo(v.id); refresh++ } } }
                    }
                }
            }
        }
    }
    confirm?.let { (text, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(text) },
            confirmButton = { TextButton(onClick = { confirm = null; scope.launch { action() } }) { Text("Delete", color = Sw.Danger) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

/** Files moved to the Trash (by the assistant, #18): restore them, or delete them for good. */
@Composable
private fun TrashSection(trash: List<LocalFile>, onRestore: (LocalFile) -> Unit, onDelete: (LocalFile) -> Unit, onEmpty: () -> Unit) {
    SectionLabel("Trash", Modifier.padding(top = 8.dp))
    SettingsCard {
        CleanupRow(
            "Trash",
            if (trash.isEmpty()) "Nothing in the Trash"
            else "${trash.size} ${if (trash.size == 1) "file" else "files"} · deleted for good after ${LocalLibrary.TRASH_DAYS} days",
            enabled = trash.isNotEmpty(), action = "Empty", onClick = onEmpty,
        )
        trash.forEach { v ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(v.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Text(size(v.sizeBytes ?: 0), style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
                }
                IconButton(onClick = { onRestore(v) }) { Icon(Icons.Rounded.RestoreFromTrash, "Restore ${v.title}", tint = Sw.TextMuted) }
                IconButton(onClick = { onDelete(v) }) { Icon(Icons.Rounded.DeleteForever, "Delete ${v.title} for good", tint = Sw.TextMuted) }
            }
        }
    }
}

@Composable
private fun UsageBar(parts: List<Pair<Long, androidx.compose.ui.graphics.Color>>, total: Long) {
    Row(Modifier.fillMaxWidth().height(10.dp).clip(MaterialTheme.shapes.small).background(Sw.CardHigh)) {
        parts.forEach { (bytes, color) ->
            val f = (bytes.toFloat() / total).coerceIn(0f, 1f)
            if (f > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(f).background(color))
        }
    }
}

@Composable
private fun CleanupRow(title: String, subtitle: String, enabled: Boolean, action: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
        }
        FilledTonalButton(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium) { Text(action) }
    }
}

@Composable
private fun LargeRow(v: LocalFile, onDelete: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(v.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(size(v.sizeBytes ?: 0), style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
        }
        IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, "Delete ${v.title}", tint = Sw.TextMuted) }
    }
}
