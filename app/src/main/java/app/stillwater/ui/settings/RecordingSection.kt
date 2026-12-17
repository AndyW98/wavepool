package app.stillwater.ui.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel

@Composable
fun ColumnScope.RecordingSection() {
    val prefs = appContainer().recordingPrefs
    val keep by prefs.keepRunning.collectAsStateWithLifecycle()
    SectionLabel("Recording", Modifier.padding(top = 12.dp))
    SettingsCard {
        ToggleRow(
            "Keep recording with the screen off",
            "A take continues when the screen turns off, the phone locks or you leave the app, and a notification with Stop shows " +
                "while it records. Off: recording stops when the app leaves the screen.",
            keep, prefs::setKeepRunning,
        )
    }
}
