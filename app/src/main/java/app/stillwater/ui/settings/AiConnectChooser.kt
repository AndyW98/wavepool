package app.stillwater.ui.settings

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.connect.CloudProvider
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/** What the person chose to add in the connection sheet. */
internal sealed interface ConnectChoice {
    data class Cloud(val provider: CloudProvider) : ConnectChoice
    data object OwnServer : ConnectChoice
    data object OnDevice : ConnectChoice
}

/** The first step of adding a connection: plain-language choices, easiest first. */
@Composable
internal fun ConnectChooser(onChoose: (ConnectChoice) -> Unit) {
    Text(
        "Choose where the assistant's AI runs. New to this? Pick OpenRouter to sign in with one tap, " +
            "or Gemini to start for free.",
        color = Sw.TextMuted, style = MaterialTheme.typography.bodyMedium,
    )
    CloudProvider.entries.forEach { provider ->
        ChoiceRow(provider.label, provider.summary) { onChoose(ConnectChoice.Cloud(provider)) }
    }
    ChoiceRow("On this device", "A smaller model that runs on this phone. No account, works offline.") {
        onChoose(ConnectChoice.OnDevice)
    }
    ChoiceRow("Your own server (advanced)", "Any OpenAI-compatible server, e.g. LM Studio or llama.cpp at home.") {
        onChoose(ConnectChoice.OwnServer)
    }
}

@Composable
private fun ChoiceRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
    }
}

/**
 * Connects one cloud provider: numbered steps, a button that opens the provider's key page, Paste key, and
 * Connect. OpenRouter also offers one-tap sign-in. [onChooseModel] hands over to the full form when no
 * listed model matched the defaults.
 */
@Composable
internal fun CloudConnectPanel(
    vm: AiSettingsViewModel,
    provider: CloudProvider,
    onChooseModel: (AiConnectionDraft, List<String>) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember(provider) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var connected by remember { mutableStateOf<ConnectOutcome.Saved?>(null) }
    val signIn by vm.signIn.collectAsStateWithLifecycle()
    val oneTap = provider == CloudProvider.OPENROUTER

    fun handle(outcome: ConnectOutcome) = when (outcome) {
        is ConnectOutcome.Saved -> connected = outcome
        is ConnectOutcome.ChooseModel -> onChooseModel(outcome.draft, outcome.models)
    }
    LaunchedEffect(signIn) {
        when (val state = signIn) {
            is SignInState.Done -> { vm.cancelSignIn(); handle(state.outcome) }
            is SignInState.Failed -> { vm.cancelSignIn(); error = state.message }
            else -> Unit
        }
    }

    Text("Connect ${provider.label}", style = MaterialTheme.typography.titleMedium)
    connected?.let { done ->
        Text("Connected to ${done.name}. The assistant will use ${done.model}.", color = Sw.Text)
        Text("You can change the model any time by tapping the connection in Settings › AI.", color = Sw.TextDim,
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onClose) { Text("Done") }
        return
    }
    provider.steps.forEachIndexed { i, step ->
        Text("${i + 1}. $step", style = MaterialTheme.typography.bodyMedium)
    }
    if (provider.needsCredit) {
        Text("Requests are billed to your ${provider.label} account, not by Wave Pool.", color = Sw.TextDim,
            style = MaterialTheme.typography.bodySmall)
    }
    if (oneTap) {
        ProgressButton(
            label = "Sign in with OpenRouter",
            running = signIn == SignInState.Waiting,
            runningLabel = "Waiting for OpenRouter…",
            onCancel = vm::cancelSignIn,
            enabled = !busy,
            onClick = {
                error = null
                vm.signInWithOpenRouter { url -> if (!openPage(context, url)) error = NO_BROWSER }
            },
        )
        Text("Or use a key you already have:", color = Sw.TextDim, style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(enabled = !busy, onClick = { if (!openPage(context, provider.keyPage)) error = NO_BROWSER }) {
            Text(if (oneTap) "Open key page" else "Get a key")
        }
        TextButton(enabled = !busy, onClick = {
            val pasted = clipboardText(context)
            if (pasted.isNullOrBlank()) error = "Nothing to paste yet. Copy the key on the provider's page first."
            else { key = pasted.trim(); error = null }
        }) { Text("Paste key") }
    }
    OutlinedTextField(
        key, { key = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
        label = { Text("${provider.label} key") }, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    error?.let { Text(it, color = Sw.Danger) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProgressButton(
            label = "Connect", running = busy, runningLabel = "Checking the key…",
            enabled = key.isNotBlank() && signIn != SignInState.Waiting,
            onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        when (val result = vm.connectWithKey(provider, key)) {
                            is AiSettingsResult.Success -> handle(result.value)
                            is AiSettingsResult.Error -> error = result.message
                        }
                    } finally {
                        busy = false
                    }
                }
            },
        )
        TextButton(enabled = !busy, onClick = { vm.cancelSignIn(); onBack() }) { Text("Back") }
    }
}

private const val NO_BROWSER = "No browser is available to open the page."

private fun openPage(context: Context, url: String): Boolean = runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

private fun clipboardText(context: Context): String? = runCatching {
    context.getSystemService(ClipboardManager::class.java)?.primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}.getOrNull()
