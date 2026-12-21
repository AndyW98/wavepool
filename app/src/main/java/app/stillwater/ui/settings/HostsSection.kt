package app.stillwater.ui.settings

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.harness.ExecutionHostEntity
import app.stillwater.ai.harness.ExecutionHosts
import app.stillwater.ai.harness.HarnessRegistry
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.HostProbe
import app.stillwater.ai.harness.opencode.OpenCodeAdapter
import app.stillwater.ai.harness.opencode.OpenCodePermissions
import app.stillwater.ai.harness.termux.TermuxOnboarding
import app.stillwater.ai.harness.termux.TermuxSetup
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/**
 * Settings → AI → Hosts (#78, #77, #130): OpenCode servers a sandbox or chat can run on, besides this phone. Adding
 * one checks the server before saving it; a remote host's certificate is pinned once the owner has compared it.
 */
@Composable
internal fun HostsSection() {
    val c = appContainer()
    val hosts by remember { c.executionHosts.observe() }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var adding by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ExecutionHostEntity?>(null) }
    val checks = remember { mutableStateMapOf<String, String>() }
    val checking = remember { mutableStateMapOf<String, Boolean>() }

    SectionLabel("Hosts", Modifier.padding(top = 12.dp))
    SettingsCard {
        Text(
            "Run a sandbox's chats in OpenCode on another computer you own, or in Termux on this phone, instead of " +
                "with the built-in tools. Wave Pool still asks you before each change OpenCode makes, and a host that " +
                "can't enforce a sandbox's settings isn't used for it.",
            style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
        )
        hosts.forEach { host ->
            HorizontalDivider(color = Sw.Hairline)
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(host.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${kindLabel(host.kind)} · ${host.url}\nFolder: ${host.workspaceRoot}",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
                )
                checks[host.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProgressButton("Check", running = checking[host.id] == true, runningLabel = "Checking…", onClick = {
                        checking[host.id] = true
                        scope.launch {
                            checks[host.id] = describe(c.executionHosts.check(host.id))
                            checking[host.id] = false
                        }
                    })
                    TextButton(onClick = { removing = host }) { Text("Remove", color = Sw.Danger) }
                }
                if (host.kind == HostKind.TERMUX.name) TermuxHostActions(host.id) { checks[host.id] = it }
            }
        }
        // #154: one route. Termux is set up from Add host (preselected when installed); a run in progress shows here.
        val setupProgress by c.termuxOnboarding.progress.collectAsStateWithLifecycle()
        if (setupProgress.running) {
            HorizontalDivider(color = Sw.Hairline)
            Text("Setting up Termux…", style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
        }
        HorizontalDivider(color = Sw.Hairline)
        TextButton(onClick = { adding = true }) { Text("Add host") }
        HostSetupGuide()
    }

    if (adding) {
        val hasTermuxHost = hosts.any { it.kind == HostKind.TERMUX.name }
        AddHostDialog(c.executionHosts, hasTermuxHost) { adding = false }
    }
    removing?.let { host ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${host.name}?") },
            text = {
                Text(
                    "Wave Pool forgets its address and password. Sandboxes and chats that ran there run on this phone " +
                        "again. Nothing on the host is deleted.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch { c.executionHosts.remove(host.id) }
                }) { Text("Remove", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

internal fun kindLabel(kind: String) = when (kind) {
    HostKind.TERMUX.name -> "Termux on this phone"
    HostKind.REMOTE.name -> "Another computer"
    else -> kind
}

/** One line on what a check found. */
internal fun describe(probe: HostProbe): String = when (probe) {
    is HostProbe.Unreachable -> "Can't be reached: ${probe.reason}"
    is HostProbe.Reachable -> {
        val version = probe.capabilities.harnesses[OpenCodeAdapter.ID] ?: "?"
        val supported = if (OpenCodeAdapter.supportsVersion(version)) "" else " (not a supported version)"
        val enforced = probe.capabilities.enforces.sortedBy { it.ordinal }.joinToString { HarnessRegistry.describe(it) }
        "OpenCode $version$supported. Enforces: ${enforced.ifEmpty { "nothing" }}."
    }
}

@Composable
private fun AddHostDialog(hosts: ExecutionHosts, hasTermuxHost: Boolean, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val onboarding = appContainer().termuxOnboarding
    // #154: Termux on this phone first when it's installed and not a host yet; another computer stays selectable.
    var kind by rememberSaveable {
        mutableStateOf(
            TermuxOnboarding.defaultKind(onboarding.readiness() != TermuxSetup.Readiness.NOT_INSTALLED, hasTermuxHost),
        )
    }
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var fingerprint by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var kindOpen by remember { mutableStateOf(false) }
    val setup = ExecutionHosts.Setup(kind, name, url, folder, password, fingerprint.takeIf { confirmed })

    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text("Add host") },
        text = {
            // The Termux steps and a long error can outgrow a phone in landscape: scroll rather than clip.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SwSelect(kindLabel(kind.name), kindOpen, { kindOpen = it }, label = "Where", separator = ": ", enabled = !busy) {
                    listOf(HostKind.REMOTE, HostKind.TERMUX).forEach { option ->
                        SwMenuItem(kindLabel(option.name), selected = option == kind, onClick = {
                            kindOpen = false
                            kind = option
                            fingerprint = null
                            confirmed = false
                        })
                    }
                }
                if (kind == HostKind.TERMUX) {
                    if (hasTermuxHost && !onboarding.progress.collectAsStateWithLifecycle().value.started) {
                        Text(
                            "Termux on this phone is already a host. Use Restart or Update OpenCode under it.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        TermuxSetupFlow(onDone)
                    }
                    return@Column
                }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text("Name") }, placeholder = { Text("Homelab") })
                OutlinedTextField(
                    url, { url = it; fingerprint = null; confirmed = false }, Modifier.fillMaxWidth(), enabled = !busy,
                    singleLine = true, label = { Text("OpenCode address") },
                    placeholder = { Text("https://homelab.local:4096") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(folder, { folder = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text("Workspace folder on the host") }, placeholder = { Text("/home/you/wavepool") })
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text("Server password") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                run {
                    val shown = fingerprint
                    if (shown == null) {
                        TextButton(enabled = !busy && url.startsWith("https://"), onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                fingerprint = runCatching { hosts.presentedFingerprint(url.trim()) }
                                    .onFailure { error = "Couldn't read the certificate: ${it.message}" }.getOrNull()
                                busy = false
                            }
                        }) { Text("Read certificate") }
                    } else {
                        Text("Certificate fingerprint (SHA-256):", style = MaterialTheme.typography.bodySmall)
                        SelectionContainer {
                            Text(shown, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(confirmed, { confirmed = it }, enabled = !busy)
                            Text(
                                "It matches the fingerprint on the host",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                error?.let { Text(it, color = Sw.Danger, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            // The Termux path has its own buttons (Set up, Retry, Done); only another computer is added here.
            if (kind != HostKind.TERMUX) ProgressButton("Add", running = busy, runningLabel = "Checking…", enabled = hosts.problem(setup) == null, onClick = {
                busy = true
                error = null
                scope.launch {
                    when (val result = hosts.add(setup)) {
                        is ExecutionHosts.AddResult.Added -> onDone()
                        is ExecutionHosts.AddResult.Failed -> error = result.message
                    }
                    busy = false
                }
            })
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDone) { Text(if (kind == HostKind.TERMUX) "Close" else "Cancel") }
        },
    )
}

/** #130: how to install, start, update and remove OpenCode for Wave Pool, with the config to copy. */
@Composable
private fun HostSetupGuide() {
    var open by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    TextButton(onClick = { open = !open }) { Text(if (open) "Hide setup steps" else "How to set up a host") }
    if (!open) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HOST_SETUP_STEPS.forEachIndexed { index, step ->
            Text("${index + 1}. $step", style = MaterialTheme.typography.bodySmall)
        }
        SelectionContainer {
            Text(
                OpenCodePermissions.RECOMMENDED_JSON,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = Sw.TextDim,
            )
        }
        TextButton(onClick = {
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("opencode.json", OpenCodePermissions.RECOMMENDED_JSON))) }
        }) { Text("Copy opencode.json") }
    }
}

internal val HOST_SETUP_STEPS = listOf(
    "Install OpenCode with npm: npm install -g opencode-ai. For Termux on this phone, choose Termux on this phone under Add host instead: Wave Pool does these steps for you.",
    "Make a workspace folder, run git init in it and save the opencode.json below there. It lets OpenCode read and ask " +
        "before edits, and turns off its shell, subagents, web tools and anything outside the folder.",
    "Sign OpenCode in to a model provider on the host: opencode auth login.",
    "Start the server from the workspace folder with a long random password: " +
        "OPENCODE_SERVER_PASSWORD=… opencode serve --port 4096. It listens on 127.0.0.1 only.",
    "For another computer, put an HTTPS reverse proxy in front of that port and note its certificate's SHA-256 " +
        "fingerprint (openssl x509 -noout -fingerprint -sha256 -in cert.pem). Compare it when you add the host.",
    "Add the host here, then choose it under Runs on for a sandbox or a chat.",
    "To update, run npm install -g opencode-ai@latest, restart the server and press Check: Wave Pool checks that " +
        "the new version still has everything it uses. To remove, press Remove here, then run npm uninstall -g " +
        "opencode-ai on the host.",
)
