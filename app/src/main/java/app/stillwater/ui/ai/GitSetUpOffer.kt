package app.stillwater.ui.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.stillwater.ui.theme.Sw

/**
 * #164: **Set up Git** above Code mode's Changes and Tasks, while the sandbox's folder on its host isn't a repository of
 * its own. Shows why the last try failed.
 */
@Composable
internal fun GitSetUpOffer(support: GitSupport, state: GitSetUpState, onSetUp: () -> Unit, modifier: Modifier = Modifier) {
    if (!support.canSetUp && state.message == null) return
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (support.canSetUp) {
            Text(
                "Set up Git in this sandbox’s folder on its host to follow changes and run parallel tasks. " +
                    "The files there now are saved as the first version. Nothing is uploaded.",
                style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
            )
            TextButton(enabled = !state.running, onClick = onSetUp, modifier = Modifier.testTag("git-set-up")) {
                Text(if (state.running) "Setting up Git…" else "Set up Git")
            }
        }
        state.message?.let { Text(it, Modifier.testTag("git-set-up-message"), style = MaterialTheme.typography.bodySmall, color = Sw.Warning) }
    }
}
