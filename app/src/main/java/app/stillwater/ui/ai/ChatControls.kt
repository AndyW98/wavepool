package app.stillwater.ui.ai

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ui.theme.Sw
import app.stillwater.ai.provider.ContextCut
import androidx.compose.ui.platform.testTag
import app.stillwater.ui.components.formatDuration
import app.stillwater.ui.appContainer
import app.stillwater.data.local.LocalFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatIconTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

@Composable
internal fun VideoContextControls(
    watching: Boolean,
    onCapture: () -> Unit,
    onWatching: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val colors = IconButtonDefaults.filledIconToggleButtonColors(
        containerColor = Sw.Sidebar, contentColor = Sw.TextDim,
        checkedContainerColor = Sw.AccentDeep, checkedContentColor = Sw.Text,
    )
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ChatIconTooltip("Send frame") {
                FilledIconButton(onClick = onCapture, enabled = enabled, colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Sw.Sidebar, contentColor = Sw.Text,
                )) {
                    Icon(Icons.Rounded.PhotoCamera, "Send frame")
                }
            }
            ChatIconTooltip("Watch together") {
                FilledIconToggleButton(checked = watching, onCheckedChange = onWatching, colors = colors, enabled = enabled) {
                    Icon(Icons.Rounded.Videocam, "Watch together")
                }
            }
        }
        if (watching) Text("Watch together adds recent frames to the tray.", color = Sw.TextDim, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ComposerAttachments(
    page: Int?, pageImage: ByteArray?, pageFailed: Boolean, frames: List<VideoFrame>, enabled: Boolean,
    onRemovePage: () -> Unit, onRemoveFrame: (Long) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        if (page != null) item(key = "page") {
            AttachmentPreview("Page $page", pageImage, enabled, onRemovePage,
                if (pageFailed) "Preview unavailable" else if (pageImage == null) "Preparing preview…" else null)
        }
        items(frames, key = { it.positionMs }) { frame ->
            AttachmentPreview("Frame ${formatDuration(frame.positionMs) ?: "0:00"}", frame.jpeg, enabled, { onRemoveFrame(frame.positionMs) })
        }
    }
}

@Composable
private fun AttachmentPreview(label: String, jpeg: ByteArray?, enabled: Boolean, onRemove: () -> Unit, status: String? = null) {
    val preview by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, jpeg) {
        value = jpeg?.let { bytes ->
            withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap()
            }
        }
    }
    Column {
        Box(Modifier.size(width = 104.dp, height = 56.dp)) {
            preview?.let {
                Image(it, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            }
            Box(Modifier.align(Alignment.TopEnd)) {
                ChatIconTooltip("Remove $label") {
                    FilledIconButton(onClick = onRemove, enabled = enabled,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Sw.Sidebar, contentColor = Sw.Text)) {
                        Icon(Icons.Rounded.Close, "Remove $label", Modifier.size(16.dp))
                    }
                }
            }
        }
        Text(label, color = Sw.Text, style = MaterialTheme.typography.labelMedium)
        status?.let { Text(it, color = Sw.TextDim, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun ChatHistoryDialog(vm: ChatViewModel, selectedId: String?, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(vm, query.trim()) { vm.searchChats(query) }
    val chats by results.collectAsStateWithLifecycle(emptyList())
    val sandboxes by vm.sandboxList.collectAsStateWithLifecycle(emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chats") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    query, { query = it }, label = { Text("Search chats") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                if (chats.isEmpty()) {
                    Text(if (query.isBlank()) "No chats yet." else "No matching chats.", color = Sw.TextDim)
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(chats, key = { it.id }) { chat ->
                            TextButton(
                                onClick = { vm.select(chat.id); onDismiss() },
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Open chat ${chat.title}" },
                            ) {
                                if (chat.pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(16.dp).padding(end = 3.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(chat.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        color = if (chat.id == selectedId) Sw.Accent else Sw.Text)
                                    // The sandbox only matters to tell chats apart once there is more than one.
                                    if (sandboxRemoved(chat, sandboxes)) {
                                        Text(SANDBOX_REMOVED, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                                    } else if (sandboxes.size > 1) chatSandbox(chat, sandboxes)?.let {
                                        Text(it.name, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.newChat(); onDismiss() }) { Text("New chat") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        containerColor = Sw.Sidebar,
    )
}

@Composable
internal fun ChatCollectionDialog(initial: Set<String>, onDismiss: () -> Unit, onSave: (Set<String>) -> Unit) {
    val container = appContainer()
    val files by produceState<List<LocalFile>>(emptyList(), container) {
        value = container.localLibrary.allReady().sortedBy { it.title.lowercase() }
    }
    var selection by rememberSaveable(initial) { mutableStateOf(ArrayList(initial)) }
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(files, query) { files.filter { it.title.contains(query.trim(), ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Files in context") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Selected file titles go with messages in this chat.", color = Sw.TextDim)
                OutlinedTextField(query, { query = it }, label = { Text("Find a local file") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    items(matches, key = { it.id }) { file ->
                        val checked = file.id in selection
                        Row(
                            Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                                selection = ArrayList(if (it) selection + file.id else selection - file.id)
                            }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            Text(file.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Text("${selection.size} selected", color = Sw.TextDim)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(selection.toSet()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

@Composable
internal fun EditChatTextDialog(
    title: String,
    initial: String,
    field: String,
    action: String,
    singleLine: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var text by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it }, label = { Text(field) }, singleLine = singleLine,
                maxLines = if (singleLine) 1 else 6, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSubmit(text) }) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

/** Tells the owner that the latest request was cut to fit the on-device model's context (#23). */
@Composable
internal fun ContextCutNotice(cut: ContextCut, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 4.dp).testTag(CONTEXT_CUT_NOTICE_TAG),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.ContentCut, contentDescription = null, tint = Sw.TextMuted, modifier = Modifier.size(16.dp))
        Text(cut.describe(), color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
    }
}

internal const val CONTEXT_CUT_NOTICE_TAG = "context-cut-notice"
