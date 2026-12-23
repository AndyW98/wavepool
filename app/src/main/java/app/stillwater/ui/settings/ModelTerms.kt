package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ui.theme.Sw
import app.stillwater.ui.theme.SwSpace

/** [spec]'s full licence text, which is in the app so that it can be read before anything is downloaded. */
@Composable
internal fun TermsDialog(spec: ModelSpec, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(spec.licence.name, Modifier.semantics { heading() }) },
    text = { Column(Modifier.verticalScroll(rememberScrollState())) { TermsText(spec) } },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    containerColor = Sw.Sidebar,
)

/** Asks for [spec]'s terms to be accepted, with the full text, before it's set up. */
@Composable
internal fun AcceptTermsDialog(spec: ModelSpec, onAccept: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Accept the terms?", Modifier.semantics { heading() }) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SwSpace.md)) {
            Text("${spec.name} has terms of its own (${spec.licence.name}).")
            termsSummary(spec)?.let { Text(it) }
            TermsText(spec)
        }
    },
    confirmButton = { TextButton(onClick = onAccept) { Text("Accept and set up") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    containerColor = Sw.Sidebar,
)

@Composable
private fun TermsText(spec: ModelSpec) {
    val assets = LocalContext.current.assets
    val text = remember(spec) { spec.licence.textAsset?.let { name -> assets.open(name).bufferedReader().use { it.readText() } } }
    Text(text ?: spec.licence.url, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
}
