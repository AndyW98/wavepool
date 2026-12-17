package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.plugins.AssistantPlugin
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

@Composable
internal fun PluginsSection() {
    val c = appContainer()
    val plugins by c.assistantPlugins.plugins.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var opened by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    SectionLabel("Plugins", Modifier.padding(top = 12.dp))
    SettingsCard {
        error?.let { Text(it, color = Sw.Danger) }
        if (plugins.isEmpty()) {
            Text("Ask the assistant to create a plugin, then review it here.", color = Sw.TextDim)
        }
        plugins.forEach { plugin ->
            Row {
                Column(Modifier.weight(1f)) {
                    Text(plugin.name, style = MaterialTheme.typography.titleSmall)
                    Text(if (plugin.enabled) "Enabled" else "Disabled", color = Sw.TextDim, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { opened = plugin.id; removing = false }) { Text("Review") }
            }
        }
    }

    val plugin = plugins.firstOrNull { it.id == opened } ?: return
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text("Delete ${plugin.name}?") },
            confirmButton = { TextButton(onClick = {
                scope.launch {
                    if (c.aiClient.request { c.assistantPlugins.delete(plugin.id) } == false) error = "Couldn't delete the plugin."
                }
                opened = null
            }) { Text("Delete", color = Sw.Danger) } },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    } else {
        AlertDialog(
            onDismissRequest = { opened = null },
            title = { Text(plugin.name) },
            text = { PluginDetails(plugin) },
            confirmButton = { TextButton(onClick = {
                scope.launch {
                    if (c.aiClient.request { c.assistantPlugins.enable(plugin.id, !plugin.enabled) } == false) error = "Couldn't update the plugin."
                }
                opened = null
            }) { Text(if (plugin.enabled) "Disable" else "Approve and enable") } },
            dismissButton = { TextButton(onClick = { removing = true }) { Text("Delete", color = Sw.Danger) } },
            containerColor = Sw.Sidebar,
        )
    }
}

@Composable
private fun PluginDetails(plugin: AssistantPlugin) {
    SelectionContainer {
        Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
            Text(plugin.description)
            Text("Permissions", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
            Text(plugin.permissions.joinToString("\n") { it.replace('_', ' ') }, color = Sw.TextDim)
            if (plugin.steps.isNotEmpty()) {
                Text("Action steps", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                plugin.steps.forEach { step ->
                    Text("${step.action}\n${step.arguments}", style = MaterialTheme.typography.bodySmall)
                }
            }
            plugin.python?.let { code ->
                Text("Python source", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                Text(code, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
