package app.stillwater.ui.settings

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.stillwater.ai.harness.ExecutionHosts
import app.stillwater.ai.harness.termux.TermuxBridge
import app.stillwater.ai.harness.termux.TermuxLinux
import app.stillwater.ai.harness.termux.TermuxScript
import app.stillwater.ai.harness.termux.TermuxSetup
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/** Where the owner gets Termux: F-Droid's build (the Play Store one is out of date). */
private const val TERMUX_DOWNLOAD = "https://f-droid.org/packages/com.termux/"

/**
 * #77: **Set up Termux**. Checks Termux is installed and Wave Pool may run commands in it, installs Linux and
 * OpenCode there, opens Termux for the provider sign-in, then starts OpenCode and adds it as a host.
 */
@Composable
internal fun TermuxSetupCard() {
    val termux = appContainer().termux
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    // Termux and its permission change outside Wave Pool: look again whenever Settings comes back to the front.
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val readiness = remember(refresh) { termux.readiness() }
    var installed by rememberSaveable { mutableStateOf(false) }
    var running by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Termux on this phone", style = MaterialTheme.typography.titleSmall)
        when (readiness) {
            TermuxSetup.Readiness.NOT_INSTALLED -> {
                Text(
                    "Wave Pool can install OpenCode in Termux for you. Install Termux first (from F-Droid: the Play " +
                        "Store version is out of date), then come back here.",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                )
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, TERMUX_DOWNLOAD.toUri())) }
                }) { Text("Get Termux") }
            }
            TermuxSetup.Readiness.NEEDS_PERMISSION -> {
                Text(
                    "1. Termux only takes commands from other apps when you allow it. Open Termux and run:",
                    style = MaterialTheme.typography.bodySmall,
                )
                CommandToCopy(TermuxLinux.ALLOW_EXTERNAL_APPS)
                Text(
                    "2. Let Wave Pool run commands in Termux. It only ever runs its own setup steps there, never " +
                        "anything the assistant asks for.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { permission.launch(TermuxBridge.PERMISSION) }) { Text("Allow") }
                    TextButton(onClick = {
                        // Android stops asking after a refusal: the permission is then under App info → Permissions.
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                            )
                        }
                    }) { Text("App info") }
                }
            }
            TermuxSetup.Readiness.READY -> if (!installed) {
                Text(
                    "Installs Linux (Debian), Node.js and the latest OpenCode in Termux, in a Linux of its own " +
                        "(“${TermuxLinux.CONTAINER}”). This downloads a few hundred megabytes and can take a while; keep " +
                        "Wave Pool open.",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                )
                ProgressButton("Set up Termux", running = running != null, runningLabel = running ?: "", onClick = {
                    error = null
                    running = termux.installSteps.first().label + "…"
                    scope.launch {
                        error = termux.install { step -> running = step.label + "…" }
                        installed = error == null
                        running = null
                    }
                })
            } else {
                Text(
                    "Sign OpenCode in to a model provider. Termux opens and asks which one; when it's done, come back " +
                        "and start OpenCode. If Termux doesn't start the sign-in by itself, run:",
                    style = MaterialTheme.typography.bodySmall,
                )
                CommandToCopy(TermuxScript.SIGN_IN.body)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = running == null, onClick = { termux.signIn() }) { Text("Sign in") }
                    ProgressButton("Start OpenCode", running = running != null, runningLabel = "Starting…", onClick = {
                        error = null
                        running = "Starting…"
                        scope.launch {
                            when (val result = termux.finish()) {
                                is ExecutionHosts.AddResult.Added -> installed = false
                                is ExecutionHosts.AddResult.Failed -> error = result.message
                            }
                            running = null
                        }
                    })
                }
            }
        }
        error?.let { Text(it, color = Sw.Danger, style = MaterialTheme.typography.bodySmall) }
    }
}

/** Restart and Update for a host that runs in Termux. [report] shows what happened under the host. */
@Composable
internal fun TermuxHostActions(hostId: String, report: (String) -> Unit) {
    val termux = appContainer().termux
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        ProgressButton("Restart", running = running == "restart", runningLabel = "Restarting…", enabled = running == null, onClick = {
            running = "restart"
            scope.launch {
                report(termux.restart(hostId) ?: "OpenCode is running again.")
                running = null
            }
        })
        ProgressButton("Update OpenCode", running = running == "update", runningLabel = "Updating…", enabled = running == null, onClick = {
            running = "update"
            scope.launch {
                report(termux.update(hostId) ?: "OpenCode is up to date and running. Press Check to see its version.")
                running = null
            }
        })
    }
}

@Composable
private fun CommandToCopy(command: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    SelectionContainer {
        Text(command, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = Sw.TextDim)
    }
    TextButton(onClick = {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Termux command", command))) }
    }) { Text("Copy command") }
}
