package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.peer.PeerState
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.SourceAvatar
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/**
 * Allowlist management. Nearby, not-yet-added devices are only looked for while this
 * screen is open; everywhere else discovery is filtered to the allowlist.
 */
@Composable
fun ColumnScope.PeersSection() {
    val c = appContainer()
    val pm = c.peerManager
    val peers by pm.peers.collectAsStateWithLifecycle()
    val candidates by pm.candidates.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var confirmRemove by remember { mutableStateOf<PeerState?>(null) }

    DisposableEffect(pm) {
        pm.setScanningForNew(true)
        onDispose { pm.setScanningForNew(false) }
    }

    SectionLabel("Your devices", Modifier.padding(top = 12.dp))
    SettingsCard {
        if (peers.isEmpty()) {
            Text("No devices added yet", style = MaterialTheme.typography.titleSmall)
            Text(
                "Open Wave Pool on another of your devices on the same Wi-Fi and add it below. " +
                    "Once added, it connects automatically whenever both are on the network.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            )
        }
        peers.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                SourceAvatar(SourceEntry(SourceId.Peer(p.installId), p.name, p.online), selected = false, size = 40.dp)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (p.online) "Online · streams on demand" else "Not on the network right now",
                        style = MaterialTheme.typography.bodySmall, color = if (p.online) Sw.Online else Sw.TextMuted,
                    )
                }
                IconButton(onClick = { confirmRemove = p }) {
                    Icon(Icons.Rounded.RemoveCircleOutline, "Remove ${p.name}", tint = Sw.TextMuted)
                }
            }
        }
    }

    val background by c.sharingPrefs.background.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    SettingsCard {
        ToggleRow(
            "Keep sharing in the background",
            "Your other devices can stream from this one even when Wave Pool isn't open. Shows a notification " +
                "and keeps Wi-Fi awake, which uses more battery. Good for an old tablet that stays plugged in.",
            background,
        ) { on ->
            c.sharingPrefs.setBackground(on)
            if (on) app.stillwater.peer.SharingService.start(context) else app.stillwater.peer.SharingService.stop(context)
        }
        if (background) {
            androidx.compose.material3.TextButton(onClick = {
                runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }) { Text("Battery optimisation settings…") }
            Text(
                "If sharing stops after a while, set Wave Pool to \u201CUnrestricted\u201D / \u201CNot optimised\u201D there.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            )
        }
    }

    SectionLabel("Add a device", Modifier.padding(top = 12.dp))
    SettingsCard {
        if (candidates.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Looking for Wave Pool on your network…", style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim)
            }
        }
        candidates.forEach { d ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                SourceAvatar(SourceEntry(SourceId.Peer(d.installId), d.name, null), selected = false, size = 40.dp)
                Text(d.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                FilledTonalButton(onClick = { scope.launch { pm.add(d) } }, shape = MaterialTheme.shapes.medium) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Text("Add", Modifier.padding(start = 6.dp))
                }
            }
        }
        Text(
            "This device appears to your other devices as “${c.deviceName}” while Wave Pool is open.",
            style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted, modifier = Modifier.padding(top = 6.dp),
        )
    }

    confirmRemove?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove ${p.name}?") },
            text = { Text("It disappears from your sources. Anything you downloaded from it stays on this device.") },
            confirmButton = {
                TextButton(onClick = { scope.launch { pm.remove(p.installId) }; confirmRemove = null }) { Text("Remove", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}
