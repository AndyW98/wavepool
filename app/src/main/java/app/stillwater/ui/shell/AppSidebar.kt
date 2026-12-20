package app.stillwater.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import app.stillwater.ui.AppViewModel
import app.stillwater.ui.Screen
import app.stillwater.ui.ai.AddSandboxTile
import app.stillwater.ui.ai.ChatViewModel
import app.stillwater.ui.ai.NEW_SANDBOX
import app.stillwater.ui.ai.SandboxRailWidth
import app.stillwater.ui.ai.SandboxStatus
import app.stillwater.ui.ai.SandboxTile
import app.stillwater.ui.ai.sandboxStatuses
import app.stillwater.ui.components.SourceAvatar
import app.stillwater.ui.settings.SandboxSettingsDialog
import app.stillwater.ui.theme.Sw

/**
 * How the app's one sidebar (#149) is shown at a width: a drawer over the screen on phones (compact: folded Fold,
 * phone portrait), or a rail always at the screen's left edge when there's room (medium and expanded: unfolded Fold,
 * landscape, tablets). There is never a second rail.
 */
internal enum class SidebarMode { DRAWER, PERMANENT }

internal fun sidebarMode(widthClass: WindowWidthSizeClass): SidebarMode =
    if (widthClass == WindowWidthSizeClass.Compact) SidebarMode.DRAWER else SidebarMode.PERMANENT

/** The rail's width: the same at every width, in the drawer and at the screen's edge. */
internal val AppRailWidth: Dp = SandboxRailWidth

/** What TalkBack calls this device's entry (the phone icon, #152): it opens the files on this device. */
internal const val LOCAL_FILES = "Files on this device"

/** A source's accessible name on the rail: the phone icon says what it opens; a peer is named for its device. */
internal fun railSourceLabel(entry: SourceEntry): String = if (entry.id == SourceId.ThisDevice) LOCAL_FILES else entry.name

/**
 * What the host does after a rail action, on top of the navigation the rail does itself. The phone's chat drawer
 * closes on **Chat**; the library's drawer closes when you leave it; picking a sandbox away from the chat opens the
 * chat's sidebar on that sandbox's chats.
 */
internal data class RailHooks(
    val afterChat: () -> Unit = {},
    val afterSource: () -> Unit = {},
    val afterSandbox: () -> Unit = {},
    val afterLeave: () -> Unit = {},
)

/**
 * The app's one navigation rail (#149, #152, #159), top to bottom: **Chat** (the assistant, with AI on), the phone
 * icon (files on this device) and allowlisted peers, the sandbox tiles and **New sandbox** (with AI on), then
 * **Downloads** and **Settings** anchored at the foot. A sandbox tile selects that sandbox (what the session list
 * shows and where new chats go: it never moves a chat, #136); long-press or its TalkBack action opens that sandbox's
 * own settings, separate from the app's **Settings**.
 *
 * [chat] is the chat's view model, null with AI off (then nothing of the assistant shows).
 */
@Composable
internal fun AppRail(
    vm: AppViewModel,
    chat: ChatViewModel?,
    hooks: RailHooks = RailHooks(),
    modifier: Modifier = Modifier,
) {
    val screen by vm.screen.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val selectedSource by vm.selected.collectAsStateWithLifecycle()
    val queued by vm.queueCount.collectAsStateWithLifecycle()
    val sandboxes by vm.sandboxes.collectAsStateWithLifecycle()
    var settingsFor by rememberSaveable { mutableStateOf<String?>(null) }
    var naming by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.width(AppRailWidth).fillMaxHeight().background(Sw.Rail).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (chat != null) {
            RailButton(Icons.Rounded.AutoAwesome, "Chat", active = screen == Screen.Chat) {
                if (screen != Screen.Chat) vm.goHome()
                hooks.afterChat()
            }
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(sources, key = { it.id.toString() }) { entry ->
                RailItem(entry, selected = entry.id == selectedSource && screen == Screen.Library) {
                    vm.selectSource(entry.id)
                    hooks.afterSource()
                }
                if (entry.id == SourceId.ThisDevice && sources.size > 1) RailDivider()
            }
            if (chat != null) {
                item(key = "sandboxes-divider") { RailDivider() }
                item(key = "sandboxes") {
                    SandboxTiles(chat, sandboxes, screen == Screen.Chat, onSelect = { id ->
                        chat.selectSandbox(id)
                        if (screen != Screen.Chat) vm.goHome()
                        hooks.afterSandbox()
                    }, onOpenSettings = { settingsFor = it })
                }
                item(key = "add") { AddSandboxTile { naming = true } }
            }
        }
        Spacer(Modifier.height(8.dp))
        BadgedBox(badge = { if (queued > 0) Badge(containerColor = Sw.Accent, contentColor = Sw.OnAccent) { Text("$queued") } }) {
            RailButton(Icons.Rounded.Download, "Downloads", active = screen == Screen.Downloads) {
                if (screen != Screen.Downloads) vm.open(Screen.Downloads)
                hooks.afterLeave()
            }
        }
        Spacer(Modifier.height(8.dp))
        // #159: the one global Settings, anchored to the rail's foot in every orientation.
        RailButton(Icons.Rounded.Settings, "Settings", active = screen is Screen.Settings) {
            if (screen !is Screen.Settings) vm.open(Screen.Settings())
            hooks.afterLeave()
        }
    }
    settingsFor?.let { id -> SandboxSettingsDialog(id) { settingsFor = null } }
    if (naming && chat != null) NewSandboxDialog(onDismiss = { naming = false }) { name ->
        naming = false
        chat.addSandbox(name)
        if (screen != Screen.Chat) vm.goHome()
        hooks.afterSandbox()
    }
}

@Composable
private fun SandboxTiles(
    chat: ChatViewModel,
    sandboxes: List<app.stillwater.ai.sandbox.SandboxEntity>,
    onChat: Boolean,
    onSelect: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
) {
    val chats by chat.chats.collectAsStateWithLifecycle(emptyList())
    val tasks by chat.liveTasks.collectAsStateWithLifecycle()
    val selectedId by chat.sidebarSandboxId.collectAsStateWithLifecycle()
    val statuses = remember(chats, tasks) { sandboxStatuses(chats, tasks) }
    val shown = app.stillwater.ui.ai.sidebarSandbox(selectedId, sandboxes)?.id
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        sandboxes.forEach { sandbox ->
            SandboxTile(
                sandbox, selected = onChat && sandbox.id == shown, status = statuses[sandbox.id] ?: SandboxStatus(),
                onClick = { onSelect(sandbox.id) }, onOpenSettings = { onOpenSettings(sandbox.id) },
            )
        }
    }
}

@Composable
private fun NewSandboxDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(NEW_SANDBOX) },
        text = { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onCreate(name.trim()) }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

@Composable
private fun RailDivider() {
    HorizontalDivider(Modifier.width(32.dp).padding(vertical = 4.dp), color = Sw.Hairline, thickness = 2.dp)
}

@Composable
private fun RailItem(entry: SourceEntry, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.width(AppRailWidth), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.width(4.dp).height(if (selected) 36.dp else 0.dp)
                .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)).background(Sw.Text),
        )
        Spacer(Modifier.weight(1f))
        SourceButton(entry, selected, size = 48.dp, onClick = onClick)
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.width(4.dp))
    }
}

/** A source avatar you can tap, named for TalkBack (#94; the phone icon says it opens this device's files, #152). */
@Composable
private fun SourceButton(entry: SourceEntry, selected: Boolean, size: Dp, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = railSourceLabel(entry)
                stateDescription = sourceStateDescription(entry, selected)
                this.selected = selected
            },
    ) { Box(Modifier.clearAndSetSemantics { }) { SourceAvatar(entry, selected, size = size) } }
}

@Composable
private fun RailButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(if (active) 16.dp else 24.dp))
            .background(if (active) Sw.Accent else Sw.Card)
            .clickable(role = Role.Button, onClick = onClick)
            // #94: TalkBack hears which rail destination is showing, not only its colour.
            .semantics { selected = active },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = if (active) Sw.OnAccent else Sw.TextDim) }
}
