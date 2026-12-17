package app.stillwater.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.browser.BrowserCapability
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

@Composable
internal fun AiSection() {
    val c = appContainer()
    val vm: AiSettingsViewModel = viewModel {
        AiSettingsViewModel(c.aiSettings, c.db.ai(), c.aiKeyStore, c.aiClient, c.aiDataWiper, c.aiActions,
            app.stillwater.ai.connect.OpenRouterSignIn(c.http))
    }
    val enabled by vm.enabled.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var disable by remember { mutableStateOf(false) }
    var deleteOnDisable by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<AiSettingsResult.Error?>(null) }

    SectionLabel("AI", Modifier.padding(top = 12.dp))
    SettingsCard {
        AiToggle("AI assistant", enabled, enabled = !working, subtitle = "Off: no AI features anywhere in the app.") { on ->
            if (on) {
                error = null
                vm.turnOn()
            } else {
                deleteOnDisable = false
                disable = true
            }
        }
        error?.let { Text(it.message, color = Sw.Danger) }
    }
    if (enabled) {
        AiUseCases(c.modelStore, c.huggingFaceModels)
        AiOptions(vm, working) { working = it }
    }
    if (disable && enabled) {
        AlertDialog(
            onDismissRequest = { disable = false },
            title = { Text("Turn off the AI assistant?") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = deleteOnDisable, onCheckedChange = { deleteOnDisable = it })
                    Text("Also delete all AI data", Modifier.clickable { deleteOnDisable = !deleteOnDisable })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    disable = false
                    working = true
                    scope.launch {
                        try {
                            error = vm.turnOff(deleteOnDisable) as? AiSettingsResult.Error
                        } finally {
                            working = false
                        }
                    }
                }) { Text("Turn off") }
            },
            dismissButton = { TextButton(onClick = { disable = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

@Composable
private fun AiOptions(vm: AiSettingsViewModel, working: Boolean, onWorking: (Boolean) -> Unit) {
    val container = appContainer()
    val sandbox by container.aiSettings.sandboxEnabled.collectAsStateWithLifecycle()
    val sandboxNetwork by container.aiSettings.sandboxNetworkEnabled.collectAsStateWithLifecycle()
    val plugins by container.assistantPlugins.plugins.collectAsStateWithLifecycle()
    val connections by vm.connections.collectAsStateWithLifecycle(emptyList())
    val instructions by vm.customInstructions.collectAsStateWithLifecycle()
    val approvals by vm.approvals.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val availableActions = remember(sandbox, plugins) { vm.actions }
    var editor by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var showApprovals by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<AiSettingsResult.Error?>(null) }

    SettingsCard {
        Text(
            "Messages, and the file details or pages you attach, are sent to the server you configure.",
            style = MaterialTheme.typography.bodySmall,
            color = Sw.TextMuted,
        )
        connections.forEach { connection ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !working) { editingId = connection.id; editor = true }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(connection.name, style = MaterialTheme.typography.titleSmall)
                    val details = if (connection.providerType == AiProviderType.ON_DEVICE) "On this device" else connection.model
                    Text(details, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                }
                if (connection.isDefault) Badge(containerColor = Sw.AccentDeep, contentColor = Sw.Text) { Text("Default") }
            }
        }
        if (connections.isEmpty()) {
            Text("Get started", style = MaterialTheme.typography.titleSmall)
            Text(
                "The assistant needs an AI model to talk to. Tap Add connection and pick one:\n" +
                    "• OpenRouter: sign in with one tap; one account for ChatGPT, Claude, Gemini and more.\n" +
                    "• Gemini: free to start with a Google account; you copy a key from Google's page.\n" +
                    "• ChatGPT or Claude: copy a key from their site; both need prepaid credit.\n" +
                    "• On this device: no account; a smaller model that runs on this phone.\n" +
                    "Wave Pool shows each step and opens the right page for you.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
            )
        }
        TextButton(enabled = !working, onClick = { editingId = null; editor = true }) { Text("Add connection") }
        OutlinedTextField(
            value = instructions, onValueChange = vm::setInstructions, label = { Text("Custom instructions") },
            enabled = !working, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
        )
        BrowserHomePage(container.aiSettings, enabled = !working)
        TextButton(enabled = !working, onClick = { showApprovals = !showApprovals }) { Text("Approvals") }
        if (showApprovals) {
            BrowserCapability.entries.forEach { capability ->
                val tier = approvals.find { it.actionId == capability.id }?.tier ?: capability.defaultTier
                ApprovalTiers(capability.label(), tier, working) {
                    scope.launch { status = vm.setTier(capability.id, it) as? AiSettingsResult.Error }
                }
            }
            AiSiteRules(vm, working) { status = it }
            availableActions.forEach { action ->
                val tier = approvals.find { it.actionId == action.id }?.tier ?: AiApprovals.defaultTier(action)
                ApprovalTiers(action.description, tier, working) {
                    scope.launch { status = vm.setTier(action.id, it) as? AiSettingsResult.Error }
                }
            }
        }
        TextButton(enabled = !working, onClick = { delete = true }) { Text("Delete all AI data", color = Sw.Danger) }
        status?.let { Text(it.message, color = Sw.Danger) }
    }
    AiSpeechSettings(vm, connections, working)
    SettingsCard {
        AiToggle("Python sandbox", sandbox, enabled = !working,
            subtitle = "Run Python in a separate workspace. Approved actions can read and write its files.") { enabled ->
            container.aiSettings.setSandboxEnabled(enabled)
            if (!enabled) scope.launch { container.aiClient.cancelActive() }
        }
        if (sandbox) {
            AiToggle(
                "Sandbox network access", sandboxNetwork, enabled = !working,
                subtitle = "Let approved Python runs contact websites and send workspace data over the network.",
                onChange = container.aiSettings::setSandboxNetworkEnabled,
            )
        }
    }
    if (editor) {
        val connection = connections.find { it.id == editingId }
        if (editingId == null || connection != null) AiConnectionSheet(vm, connection) { editor = false }
    }
    if (delete) {
        AlertDialog(
            onDismissRequest = { delete = false },
            title = { Text("Delete all AI data?") },
            text = { Text("This removes your conversations, connections, saved keys, approvals and custom instructions.") },
            confirmButton = {
                TextButton(onClick = {
                    delete = false
                    onWorking(true)
                    scope.launch {
                        try {
                            status = vm.deleteAll() as? AiSettingsResult.Error
                        } finally {
                            onWorking(false)
                        }
                    }
                }) { Text("Delete", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { delete = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

@Composable
internal fun AiToggle(
    label: String, checked: Boolean, enabled: Boolean = true, subtitle: String? = null, onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted) }
        }
        Switch(checked, onChange, enabled = enabled, modifier = Modifier.semantics { contentDescription = label })
    }
}

/** Settings → AI → Browser home page: saved on Done or when the field loses focus. */
@Composable
private fun BrowserHomePage(settings: app.stillwater.ai.AiSettings, enabled: Boolean) {
    val saved by settings.browserHomePage.collectAsStateWithLifecycle()
    var text by remember(saved) { mutableStateOf(saved) }
    var bad by remember { mutableStateOf(false) }
    val save = { bad = !settings.setBrowserHomePage(text) }
    OutlinedTextField(
        value = text, onValueChange = { text = it; bad = false }, label = { Text("Browser home page") },
        enabled = enabled, singleLine = true, isError = bad,
        supportingText = { Text(if (bad) "Enter a web address (http or https)" else "Where the browser starts. Leave empty for Google.") },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
        ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { save() }),
        modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused && text != saved) save() },
    )
}
