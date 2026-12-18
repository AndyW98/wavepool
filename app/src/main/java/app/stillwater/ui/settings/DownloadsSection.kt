package app.stillwater.ui.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.downloads.DownloadPrefs
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.SwSegmented
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.components.SwSettingRow
import app.stillwater.ui.theme.Sw

@Composable
fun ColumnScope.DownloadsSection(extra: @Composable ColumnScope.() -> Unit = {}) {
    val settings = appContainer().downloadSettings
    val prefs by settings.value.collectAsStateWithLifecycle()

    SectionLabel("Downloads", Modifier.padding(top = 12.dp))
    SettingsCard {
        SwSettingRow("Simultaneous downloads", subtitle = "Others wait in the queue.") {
            SwSegmented(
                DownloadPrefs.CONCURRENCY_RANGE.toList(), prefs.maxConcurrent, { n -> settings.update { it.copy(maxConcurrent = n) } },
                label = { "$it" }, contentDescription = "Simultaneous downloads",
            )
        }
        val context = androidx.compose.ui.platform.LocalContext.current
        ToggleRow("Wi-Fi only", "Downloads from links wait for Wi-Fi. Applies to newly queued items.", prefs.wifiOnly) { on ->
            settings.update { it.copy(wifiOnly = on) }
            runCatching { app.stillwater.subscriptions.SubscriptionWorker.schedule(context, on) }
        }
        ToggleRow(
            "Download subtitles",
            "Save captions in ${app.stillwater.extract.SubtitleFiles.preferredLanguages().joinToString(" and ") { app.stillwater.extract.SubtitleFiles.label(it) }} when a site offers them.",
            prefs.subtitles,
        ) { on -> settings.update { it.copy(subtitles = on) } }
        SwSettingRow("Default quality", subtitle = "Pre-selected when you add a link.") {
            SwSelect(
                app.stillwater.extract.Quality.entries, prefs.defaultQuality, { q -> settings.update { it.copy(defaultQuality = q) } },
                optionLabel = { it.label },
            )
        }
        extra()
    }
}
