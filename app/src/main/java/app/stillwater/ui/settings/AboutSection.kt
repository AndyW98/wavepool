package app.stillwater.ui.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.theme.Sw

@Composable
fun ColumnScope.AboutSection() {
    val c = appContainer()
    SectionLabel("About", Modifier.padding(top = 12.dp))
    SettingsCard {
        Text("Wave Pool ${c.appVersion}", style = MaterialTheme.typography.titleSmall)
        Text(
            "Release notes and downloads are on the project's GitHub Releases page.",
            style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
        )
        OpenSourceLicences()
    }
}
