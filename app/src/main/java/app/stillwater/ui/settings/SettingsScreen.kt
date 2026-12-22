package app.stillwater.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.optimize.Optimizer
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.SwCard
import app.stillwater.ui.theme.Sw

/** The pages Settings is organised into; each holds some of the existing sections, unchanged. */
enum class SettingsPage(val title: String) {
    General("General"),
    Library("Library & playback"),
    Devices("Devices"),
    Downloads("Downloads"),
    Ai("AI"),
    Backup("Backup"),
    About("About");

    companion object {
        fun fromName(name: String?): SettingsPage = entries.firstOrNull { it.name == name } ?: General
    }
}

/**
 * Settings, one page at a time: a scrollable tab row on compact widths, a list of pages beside the
 * page on [WindowWidthSizeClass.Expanded]. [page] opens a specific page (deep links such as "Settings → AI");
 * otherwise the page last viewed is restored.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenStorage: () -> Unit = {},
    widthClass: WindowWidthSizeClass = WindowWidthSizeClass.Compact,
    page: SettingsPage? = null,
    /** Opens a sandbox's activity log (#20) from Settings › AI › Sandboxes. */
    onOpenSandboxActivity: (String) -> Unit = {},
    /** "Try it" after an optimizer run (#174). */
    onOpenChat: () -> Unit = {},
    optimizer: Optimizer? = appOptimizer(),
) {
    val prefs = appContainer().settingsPrefs
    var current by rememberSaveable(page) { mutableStateOf(page ?: prefs.lastPage.value) }
    val select: (SettingsPage) -> Unit = { current = it; prefs.setLastPage(it) }
    val expanded = widthClass == WindowWidthSizeClass.Expanded

    Column(Modifier.fillMaxSize().background(Sw.Content)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
        if (expanded) {
            Row(Modifier.fillMaxSize()) {
                Column(
                    Modifier.width(220.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SettingsPage.entries.forEach { p ->
                        val selected = p == current
                        Text(
                            p.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (selected) Sw.OnAccent else Sw.Text,
                            modifier = Modifier.fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .background(if (selected) Sw.Accent else Color.Transparent)
                                .selectable(selected = selected, role = Role.Tab, onClick = { select(p) })
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
                SettingsPageBody(current, onOpenStorage, onOpenSandboxActivity, onOpenChat, optimizer)
            }
        } else {
            PrimaryScrollableTabRow(
                selectedTabIndex = current.ordinal, containerColor = Color.Transparent, contentColor = Sw.Accent, edgePadding = 8.dp,
            ) {
                SettingsPage.entries.forEach { p ->
                    Tab(
                        selected = p == current, onClick = { select(p) },
                        text = { Text(p.title, maxLines = 1) },
                        selectedContentColor = Sw.Accent, unselectedContentColor = Sw.TextDim,
                    )
                }
            }
            SettingsPageBody(current, onOpenStorage, onOpenSandboxActivity, onOpenChat, optimizer)
        }
    }
}

@Composable
private fun SettingsPageBody(
    page: SettingsPage, onOpenStorage: () -> Unit, onOpenSandboxActivity: (String) -> Unit, onOpenChat: () -> Unit, optimizer: Optimizer?,
) {
    val c = appContainer()
    val assistantEnabled by c.aiSettings.enabled.collectAsStateWithLifecycle()
    val overview by c.localLibrary.folderOverview().collectAsStateWithLifecycle(null)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (page) {
                SettingsPage.General -> {
                    AppearanceSection()
                    AppLockSection()
                }
                SettingsPage.Library -> {
                    PlaybackSection()
                    RecordingSection()
                    PageTurnSection()
                    AnnotationToolbarSection()
                    NotesSection()
                    WatchFoldersSection()
                    SectionLabel("Library storage", Modifier.padding(top = 12.dp))
                    SettingsCard {
                        Text("Library folder", style = MaterialTheme.typography.titleSmall)
                        SelectionContainer {
                            Text(c.libraryRoot.absolutePath, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                        }
                        Text(
                            "App-managed storage on this device. Copied and downloaded files live here, organized by folder; " +
                                "linked files stay where they are. The database index is the source of truth for folders.",
                            style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                        )
                        overview?.let {
                            Text(
                                "${it.total} files · ${it.folders.size} folders",
                                style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim, modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        androidx.compose.material3.FilledTonalButton(
                            onClick = onOpenStorage, shape = MaterialTheme.shapes.medium, modifier = Modifier.padding(top = 4.dp),
                        ) { Text("Manage storage") }
                    }
                }
                SettingsPage.Devices -> PeersSection()
                SettingsPage.Downloads -> {
                    DownloadsSection()
                    LinkDownloaderSection()
                }
                SettingsPage.Ai -> {
                    AiSection(optimizer, onTryIt = onOpenChat)
                    if (assistantEnabled) {
                        PhoneControlSection()
                        SandboxesSection(onOpenActivity = onOpenSandboxActivity)
                        HostsSection()
                        PluginsSection()
                    }
                }
                SettingsPage.Backup -> BackupSection()
                SettingsPage.About -> {
                    AboutSection()
                    DebugSection()
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** A group of settings: the design system's bordered [SwCard]. */
@Composable
fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    SwCard(content = content)
}
