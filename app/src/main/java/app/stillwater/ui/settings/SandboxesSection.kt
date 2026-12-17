package app.stillwater.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/**
 * Settings → AI → Sandboxes: every sandbox with its four settings. Shown only while AI is on.
 * Tap a sandbox to open its settings; one is open at a time (Default at first).
 */
@Composable
internal fun SandboxesSection() {
    val c = appContainer()
    val sandboxes by c.sandboxes.observe().collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf<String?>(Sandboxes.DEFAULT_ID) }
    LaunchedEffect(Unit) { c.sandboxes.ensureDefault() }

    SectionLabel("Sandboxes", Modifier.padding(top = 12.dp))
    SettingsCard {
        Text(
            "Each chat belongs to a sandbox: a folder of its own and what the assistant may do there. " +
                "New sandboxes start with everything off. Approvals still apply on top.",
            style = MaterialTheme.typography.bodySmall,
            color = Sw.TextMuted,
        )
        sandboxes.forEachIndexed { index, sandbox ->
            if (index > 0) HorizontalDivider(color = Sw.Hairline)
            val expanded = open == sandbox.id
            Row(
                Modifier.fillMaxWidth().clickable { open = if (expanded) null else sandbox.id }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(sandbox.name, style = MaterialTheme.typography.titleSmall)
                    Text(sandboxSummary(sandbox), style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                }
                Text(if (expanded) "▾" else "▸", color = Sw.TextDim)
            }
            if (expanded) {
                SandboxControls(
                    sandbox,
                    onNetwork = { scope.launch { c.sandboxes.setNetwork(sandbox.id, it) } },
                    onLibrary = { scope.launch { c.sandboxes.setLibraryAccess(sandbox.id, it) } },
                    onCode = { scope.launch { c.sandboxes.setCodeExecution(sandbox.id, it) } },
                    onBrowser = { scope.launch { c.sandboxes.setBrowser(sandbox.id, it) } },
                )
            }
        }
    }
}

@Composable
private fun SandboxControls(
    sandbox: SandboxEntity,
    onNetwork: (SandboxSwitch) -> Unit,
    onLibrary: (SandboxLibraryAccess) -> Unit,
    onCode: (SandboxSwitch) -> Unit,
    onBrowser: (Boolean) -> Unit,
) {
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SandboxChoice(
            "Network", "Whether code in this sandbox can reach the internet.",
            SandboxSwitch.entries, sandbox.network, ::switchLabel, onNetwork,
        )
        SandboxChoice(
            "Your library", "Whether the assistant can search and open your files, or also add to your library.",
            SandboxLibraryAccess.entries, sandbox.libraryAccess, ::libraryLabel, onLibrary,
        )
        SandboxChoice(
            "Run code", "Whether the assistant can run Python on this sandbox's files.",
            SandboxSwitch.entries, sandbox.codeExecution, ::switchLabel, onCode,
        )
        AiToggle(
            "Browser", sandbox.browser,
            subtitle = "Whether the assistant can open web pages in its own browser.",
            onChange = onBrowser,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> SandboxChoice(
    label: String, explanation: String, options: List<T>, selected: T, name: (T) -> String, select: (T) -> Unit,
) {
    Column {
        Text(label, style = MaterialTheme.typography.titleSmall)
        Text(explanation, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
                FilterChip(selected = option == selected, onClick = { select(option) }, label = { Text(name(option)) })
            }
        }
    }
}

internal fun switchLabel(value: SandboxSwitch) = when (value) {
    SandboxSwitch.OFF -> "Off"
    SandboxSwitch.ASK -> "Ask each time"
    SandboxSwitch.ON -> "On"
}

internal fun libraryLabel(value: SandboxLibraryAccess) = when (value) {
    SandboxLibraryAccess.NONE -> "No access"
    SandboxLibraryAccess.READ_ONLY -> "Read only"
    SandboxLibraryAccess.READ_WRITE -> "Read and write"
}

/** One line under the sandbox's name, e.g. "Network off · Library read only · Code ask each time · Browser on". */
internal fun sandboxSummary(sandbox: SandboxEntity): String = listOf(
    "Network ${switchLabel(sandbox.network).lowercase()}",
    "Library ${libraryLabel(sandbox.libraryAccess).lowercase()}",
    "Code ${switchLabel(sandbox.codeExecution).lowercase()}",
    "Browser ${if (sandbox.browser) "on" else "off"}",
).joinToString(" · ")
