package app.stillwater.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.stillwater.backup.BackupTarget
import app.stillwater.backup.BackupWorker
import app.stillwater.backup.ZipBackupSource
import app.stillwater.backup.DocumentTreeTarget
import app.stillwater.backup.RestorePlan
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.formatBytes
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Back up the library to one .zip file you choose, and restore from a .zip (or an old backup folder). */
@Composable
fun ColumnScope.BackupSection() {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val last by c.backupInfo.last.collectAsStateWithLifecycle()
    val work by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(BackupWorker.UNIQUE) }
        .collectAsStateWithLifecycle(emptyList())
    val info = work.firstOrNull()
    val running = info?.state == WorkInfo.State.RUNNING || info?.state == WorkInfo.State.ENQUEUED

    var askExport by remember { mutableStateOf(false) }
    var includeFiles by remember { mutableStateOf(true) }
    var filesSize by remember { mutableStateOf<Long?>(null) }
    var askRestore by remember { mutableStateOf(false) }
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    var restoreIsZip by remember { mutableStateOf(true) }
    var restorePlan by remember { mutableStateOf<RestorePlan?>(null) }
    var redownload by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(askExport) { if (askExport) filesSize = c.backupExporter.filesSize() }

    fun persist(uri: Uri) = runCatching {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    fun openBackup(uri: Uri, zip: Boolean): BackupTarget =
        if (zip) ZipBackupSource.open(context, uri) else DocumentTreeTarget.open(context, uri)

    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) { persist(uri); BackupWorker.export(context, uri, includeFiles) }
    }
    fun pickedBackup(uri: Uri?, zip: Boolean) {
        if (uri == null) return
        persist(uri)
        scope.launch {
            try {
                restorePlan = withContext(Dispatchers.IO) { openBackup(uri, zip).use { c.planRestore(it, redownload) } }
                restoreIsZip = zip
                restoreUri = uri
            } catch (e: Exception) {
                error = (if (zip) "That file isn't a Wave Pool backup" else "That folder isn't a Wave Pool backup") +
                    " (${e.message ?: "no stillwater-backup.json"})."
            }
        }
    }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pickedBackup(it, zip = true) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { pickedBackup(it, zip = false) }

    SectionLabel("Backup & restore", Modifier.padding(top = 12.dp))
    SettingsCard {
        Text(
            last?.let { (at, where) -> "Last backup: ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))} · $where" }
                ?: "No backup yet",
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            "Saves your folders, titles, links, watch progress and devices, and optionally the files, " +
                "as one .zip file you can keep on an SD card, in cloud storage or send anywhere. Uninstalling Wave Pool deletes " +
                "its library, so back up first.",
            style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
        )
        if (!running) {
            info?.outputData?.getString(BackupWorker.KEY_SUMMARY)?.let {
                Text(it, color = if (info.state == WorkInfo.State.FAILED) Sw.Danger else Sw.TextDim, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (running) {
            val done = info?.progress?.getInt(BackupWorker.KEY_DONE, 0) ?: 0
            val total = info?.progress?.getInt(BackupWorker.KEY_TOTAL, 0) ?: 0
            val current = info?.progress?.getString(BackupWorker.KEY_CURRENT)
            ProgressButton(
                label = "Back up now", onClick = {}, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), running = true,
                progress = if (total > 0) done / total.toFloat() else null,
                runningLabel = if (total > 0) "Working… $done of $total" + (current?.let { " · $it" } ?: "") else "Working…",
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                ProgressButton(label = "Back up now", onClick = { askExport = true })
                OutlinedButton(onClick = { askRestore = true }, shape = MaterialTheme.shapes.medium) { Text("Restore…") }
            }
        }
    }

    if (askExport) {
        AlertDialog(
            onDismissRequest = { askExport = false },
            title = { Text("Back up library") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Next you choose where to save one .zip file (wave-pool-backup-<date>.zip).")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Include files", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                (filesSize?.let { formatBytes(it) ?: "0 B" } ?: "…") + " · without them, files with a link are re-downloaded on restore",
                                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                            )
                        }
                        Switch(checked = includeFiles, onCheckedChange = { includeFiles = it })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    askExport = false
                    exportPicker.launch(BackupWorker.backupFileName(java.time.LocalDate.now().toString()))
                }) { Text("Choose where to save") }
            },
            dismissButton = { TextButton(onClick = { askExport = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }

    if (askRestore) {
        AlertDialog(
            onDismissRequest = { askRestore = false },
            title = { Text("Restore from…") },
            text = { Text("Pick a backup .zip file. Backups made by older versions are folders: choose “Old backup folder” for those.") },
            confirmButton = { TextButton(onClick = { askRestore = false; zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Text("Backup .zip") } },
            dismissButton = { TextButton(onClick = { askRestore = false; folderPicker.launch(null) }) { Text("Old backup folder") } },
            containerColor = Sw.Sidebar,
        )
    }

    val plan = restorePlan
    if (plan != null && restoreUri != null) {
        AlertDialog(
            onDismissRequest = { restorePlan = null },
            title = { Text("Restore ${plan.items.size} files?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("From a backup of “${plan.manifest.device}”, ${DateFormat.getDateInstance().format(Date(plan.manifest.exportedAt))}.")
                    Text("• ${plan.copies} copied from the backup")
                    Text("• ${plan.redownloads} downloaded again from their links")
                    if (plan.relinks > 0) Text("• ${plan.relinks} linked files reconnected")
                    if (plan.skipped.isNotEmpty()) {
                        Text("• ${plan.skipped.size} skipped", color = Sw.TextDim)
                        plan.skipped.groupBy { (it.action as app.stillwater.backup.RestoreAction.Skip).reason }.forEach { (reason, items) ->
                            Text("   ${items.size} × $reason", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Re-download videos without a file", Modifier.weight(1f))
                        Switch(checked = redownload, onCheckedChange = { on ->
                            redownload = on
                            val uri = restoreUri ?: return@Switch
                            scope.launch { restorePlan = withContext(Dispatchers.IO) { openBackup(uri, restoreIsZip).use { c.planRestore(it, on) } } }
                        })
                    }
                    Text("Folders, watch progress and devices are restored too. Nothing already in your library is replaced.",
                        style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    restoreUri?.let { BackupWorker.restore(context, it, redownload, restoreIsZip) }
                    restorePlan = null
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { restorePlan = null }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
    error?.let {
        AlertDialog(
            onDismissRequest = { error = null }, title = { Text("Can't restore") }, text = { Text(it) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } }, containerColor = Sw.Sidebar,
        )
    }
}
