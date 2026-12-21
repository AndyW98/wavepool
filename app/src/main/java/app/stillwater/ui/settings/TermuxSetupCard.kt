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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.harness.termux.StepState
import app.stillwater.ai.harness.termux.TermuxStep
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
 * #77, #154: Add host → **Termux on this phone**. The one-time bootstrap (Termux's `allow-external-apps`, which only the
 * owner can type in Termux, and Android's "Run commands in Termux" permission), then every other step runs by itself
 * with its progress shown: install, workspace, start OpenCode on its fixed address and check the connection. No
 * address to type: the server is always 127.0.0.1:4096 in Termux. Retry carries on from the step that failed.
 */
@Composable
internal fun TermuxSetupFlow(onDone: () -> Unit) {
    val onboarding = appContainer().termuxOnboarding
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    // Termux and its permission change outside Wave Pool: look again whenever Wave Pool comes back to the front.
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val readiness = remember(refresh) { onboarding.readiness() }
    val progress by onboarding.progress.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    var signInNote by remember { mutableStateOf<String?>(null) }
    var restarting by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            progress.started -> Unit // a run in progress or finished: show it even if Termux changed meanwhile
            readiness == TermuxSetup.Readiness.NOT_INSTALLED -> {
                Text(
                    "Wave Pool sets up OpenCode in Termux for you. Install Termux first (from F-Droid: the Play " +
                        "Store version is out of date), then come back here.",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                )
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, TERMUX_DOWNLOAD.toUri())) }
                }) { Text("Get Termux") }
                return@Column
            }
            readiness == TermuxSetup.Readiness.NEEDS_PERMISSION -> {
                Text(
                    "Two one-time steps, which Android and Termux leave to you:",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "1. Termux only takes commands from other apps when you allow it. Open Termux, paste and run:",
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
                Text(
                    "Then the rest runs by itself.",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                )
                return@Column
            }
        }
        if (!progress.started) {
            Text(
                "Termux is ready. Wave Pool now installs Linux (Debian), Node.js and the latest OpenCode in a Linux of " +
                    "its own (“${TermuxLinux.CONTAINER}”), starts OpenCode on this phone and checks it. This downloads a " +
                    "few hundred megabytes and can take a while.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            )
        }
        TermuxStep.entries.forEach { step -> StepRow(step, progress.steps[step] ?: StepState.PENDING) }
        progress.error?.let {
            Text(it, color = Sw.Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag(TERMUX_ERROR_TAG))
        }
        when {
            progress.done -> {
                Text(
                    "Connected: OpenCode ${progress.version.orEmpty()} runs in Termux. Choose it under Runs on for a " +
                        "sandbox; its terminal opens a shell there.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Last step: sign OpenCode in to a model provider. Termux opens and asks which one. If it doesn't " +
                        "start by itself, run:",
                    style = MaterialTheme.typography.bodySmall,
                )
                CommandToCopy(TermuxScript.SIGN_IN.body)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onboarding.signIn() }) { Text("Sign in") }
                    ProgressButton("I’ve signed in", running = restarting, runningLabel = "Restarting…", onClick = {
                        restarting = true
                        scope.launch {
                            signInNote = onboarding.restartAfterSignIn() ?: "OpenCode restarted with your sign-in."
                            restarting = false
                        }
                    })
                }
                signInNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = {
                    onboarding.reset()
                    onDone()
                }) { Text("Done") }
            }
            progress.failed -> ProgressButton("Retry", running = false, runningLabel = "", onClick = { onboarding.retry() })
            !progress.started -> ProgressButton("Set up Termux", running = false, runningLabel = "", onClick = { onboarding.start() })
            else -> Text(
                "Working… you can close this; it carries on.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            )
        }
    }
}

internal const val TERMUX_ERROR_TAG = "termux-setup-error"

@Composable
private fun StepRow(step: TermuxStep, state: StepState) {
    val (mark, color) = when (state) {
        StepState.PENDING -> "○" to Sw.TextMuted
        StepState.RUNNING -> "…" to Sw.Text
        StepState.DONE -> "✓" to Sw.Accent
        StepState.FAILED -> "✕" to Sw.Danger
    }
    val status = when (state) {
        StepState.PENDING -> "waiting"
        StepState.RUNNING -> "running"
        StepState.DONE -> "done"
        StepState.FAILED -> "failed"
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = "${step.label}: $status" },
    ) {
        Text(mark, color = color, style = MaterialTheme.typography.bodyMedium)
        Text(step.label, style = MaterialTheme.typography.bodySmall, color = if (state == StepState.PENDING) Sw.TextMuted else Sw.Text)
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
