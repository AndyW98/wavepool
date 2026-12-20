package app.stillwater.ui.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.sandbox.NewSandboxConfig
import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ui.appContainer
import app.stillwater.ui.settings.SandboxSettingFields
import app.stillwater.ui.settings.needsRunCodeFor
import app.stillwater.ui.theme.Sw

/**
 * #157: creating a sandbox. The name and a **Create** button are always in view, so a quick create is two steps with
 * every setting off. **Options** opens every sandbox setting, the same controls as the sandbox settings dialog
 * ([SandboxSettingFields]); what is chosen is saved together with the sandbox. A full-height sheet-like dialog on
 * phones, a centred one on wide windows; the form scrolls and the buttons stay put.
 */
@Composable
internal fun NewSandboxDialog(onDismiss: () -> Unit, onCreate: (name: String, config: NewSandboxConfig) -> Unit) {
    val c = appContainer()
    val connections by c.db.ai().observeConnections().collectAsStateWithLifecycle(emptyList())
    val hosts by remember { c.executionHosts.observe() }.collectAsStateWithLifecycle(emptyList())
    val browserSupported = remember { c.browserSession.supported() }
    NewSandboxDialogContent(
        connections, hosts, browserSupported, onDismiss, onCreate,
    )
}

@Composable
internal fun NewSandboxDialogContent(
    connections: List<app.stillwater.ai.data.AiConnectionEntity>,
    hosts: List<app.stillwater.ai.harness.ExecutionHostEntity>,
    browserSupported: Boolean,
    onDismiss: () -> Unit,
    onCreate: (name: String, config: NewSandboxConfig) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var options by rememberSaveable { mutableStateOf(false) }
    var config by rememberSaveable(stateSaver = ConfigSaver) { mutableStateOf(NewSandboxConfig()) }
    val settings = config.settings
    fun edit(change: SandboxSettings.() -> SandboxSettings) { config = config.copy(settings = settings.change()) }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.92f).dp
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).widthIn(max = 560.dp).heightIn(max = maxHeight)
                .testTag(NEW_SANDBOX_DIALOG_TAG),
            shape = RoundedCornerShape(24.dp), color = Sw.Sidebar,
        ) {
            Column(Modifier.padding(top = 20.dp, start = 20.dp, end = 20.dp, bottom = 8.dp)) {
                Text(NEW_SANDBOX_TITLE, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
                    )
                    Text(
                        "Starts with everything off, runs on this phone and uses the app's default model. " +
                            "Create now, or open Options to choose more.",
                        style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                    )
                    TextButton(
                        onClick = { options = !options },
                        Modifier.semantics { stateDescription = if (options) "Expanded" else "Collapsed" },
                    ) { Text(if (options) "▾ $OPTIONS" else "▸ $OPTIONS") }
                    if (options) {
                        SandboxSettingFields(
                            settings = settings,
                            defaultConnectionId = config.defaultConnectionId,
                            connections = connections,
                            onDefaultConnection = { config = config.copy(defaultConnectionId = it) },
                            onNetwork = { v -> edit { copy(network = v) } },
                            onLibrary = { v -> edit { copy(libraryAccess = v) } },
                            onCode = { v -> edit { copy(codeExecution = v) } },
                            onBrowser = { v -> edit { copy(browser = v) } },
                            onOnDeviceOnly = { v ->
                                val keep = config.defaultConnectionId?.takeIf { id ->
                                    !v || connections.firstOrNull { it.id == id }
                                        ?.let { app.stillwater.ai.sandbox.OnDeviceOnly.allows(true, it) } == true
                                }
                                config = config.copy(settings = settings.copy(onDeviceOnly = v), defaultConnectionId = keep)
                            },
                            onPhoneControl = { v -> edit { copy(phoneControl = v) } },
                            browserSupported = browserSupported,
                            siteRules = {
                                Text(
                                    "Site exceptions can be added in the sandbox's settings once it exists.",
                                    style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
                                )
                            },
                            runsOn = {
                                SandboxRunsOnChoice(
                                    config.target ?: ExecutionTarget.BUILT_IN, hosts,
                                    onPick = { t -> config = config.copy(target = t.takeIf { it != ExecutionTarget.BUILT_IN }) },
                                    explainNoHost = true,
                                )
                                if (needsRunCodeFor(config.target ?: ExecutionTarget.BUILT_IN, settings.codeExecution)) {
                                    Text(
                                        RUN_CODE_NEEDED_HERE, Modifier.padding(start = 12.dp),
                                        style = MaterialTheme.typography.bodySmall, color = Sw.Danger,
                                    )
                                }
                            },
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(enabled = name.isNotBlank(), onClick = { onCreate(name.trim(), config) }) { Text("Create") }
                }
            }
        }
    }
}

internal const val NEW_SANDBOX_TITLE = "New sandbox"
internal const val OPTIONS = "Options"
internal const val NEW_SANDBOX_DIALOG_TAG = "new-sandbox-dialog"
internal const val RUN_CODE_NEEDED_HERE = "Set Run code to On below: OpenCode can’t reply until it is."

/** Survives rotation and folding: the create form's choices as plain strings. */
private val ConfigSaver = Saver<NewSandboxConfig, List<String>>(
    save = {
        val s = it.settings
        listOf(
            s.network.name, s.libraryAccess.name, s.codeExecution.name, s.browser.toString(), s.onDeviceOnly.toString(),
            s.phoneControl.name, it.target?.hostId.orEmpty(), it.target?.harnessId.orEmpty(), it.defaultConnectionId.orEmpty(),
        )
    },
    restore = { v ->
        NewSandboxConfig(
            SandboxSettings(
                SandboxSwitch.valueOf(v[0]), SandboxLibraryAccess.valueOf(v[1]), SandboxSwitch.valueOf(v[2]),
                v[3].toBoolean(), v[4].toBoolean(), PhoneControlGrant.valueOf(v[5]),
            ),
            if (v[6].isEmpty()) null else ExecutionTarget(v[6], v[7]),
            v[8].ifEmpty { null },
        )
    },
)
