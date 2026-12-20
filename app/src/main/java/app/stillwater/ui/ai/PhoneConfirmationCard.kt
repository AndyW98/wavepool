package app.stillwater.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stillwater.ai.phone.PhoneConfirmation
import app.stillwater.ui.theme.Sw

/**
 * #88: what a phone act will do, in plain words: the act and its target, the app, the text to type and each sensitive
 * category. Wave Pool writes every line from the pending act; the target's label is shown quoted, as data.
 */
@Composable
internal fun PhoneConfirmationDetails(confirmation: PhoneConfirmation) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(confirmation.summary, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        Text("App · ${confirmation.app}", color = Sw.TextDim)
        confirmation.typedText?.let {
            Column(Modifier.heightIn(max = 96.dp).verticalScroll(rememberScrollState())) {
                Text("Text · $it", color = Sw.TextDim)
            }
        }
        if (confirmation.sensitive) {
            confirmation.categories.forEach { Text("⚠ ${it.label}", color = Sw.Warning, fontWeight = FontWeight.Medium) }
            Text("Wave Pool always asks before this, every time.", color = Sw.TextDim, style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Nothing sensitive was found, but each tap, text and app opened is still checked with you.",
                color = Sw.TextDim, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * #88: the confirmation shown over the app in front (Wave Pool's accessibility overlay), so the owner can answer
 * without leaving the app the assistant is working in. The chat's own card asks the same question.
 */
@Composable
internal fun PhoneConfirmationOverlay(confirmation: PhoneConfirmation, onAnswer: (Boolean) -> Unit) {
    var answered by remember(confirmation) { mutableStateOf(false) }
    Surface(
        color = Sw.Sidebar,
        contentColor = Sw.Text,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(2.dp, Sw.Warning),
        modifier = Modifier.fillMaxWidth().padding(12.dp).semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Wave Pool · Confirm this step", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            PhoneConfirmationDetails(confirmation)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !answered, onClick = { answered = true; onAnswer(true) }) { Text("Allow once") }
                OutlinedButton(enabled = !answered, onClick = { answered = true; onAnswer(false) }) { Text("Deny") }
            }
        }
    }
}
