package app.stillwater.ui.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ai.speech.VoiceCalls
import app.stillwater.ui.ai.VoiceCallStrip
import app.stillwater.ui.ai.rememberElapsed
import app.stillwater.ui.ai.taskSummary
import app.stillwater.ui.theme.Sw

/**
 * What the assistant is doing while its chat is out of sight (#93): the voice call under way, and the reply running
 * (or waiting for an approval) in a chat. Subtle lines at the top of the shell; **Open chat** goes to that chat.
 */
@Composable
internal fun AssistantStrip(
    call: VoiceCalls.Call?,
    task: LiveTask?,
    onOpen: (chatId: String) -> Unit,
    onEndCall: () -> Unit,
) {
    if (call == null && task == null) return
    Column(Modifier.fillMaxWidth()) {
        call?.let {
            val phase by it.conversation.phase.collectAsStateWithLifecycle()
            VoiceCallStrip(phase, it.startedAt, onOpen = { onOpen(it.chatId) }, onEnd = onEndCall)
        }
        // In a call, its own chat's reply is the call's business: only another chat's task gets a line of its own.
        task?.takeUnless { call != null && it.chatId == call.chatId && it.phase != TaskPhase.WAITING_FOR_APPROVAL }?.let {
            TaskStrip(it) { onOpen(it.chatId) }
        }
    }
}

@Composable
private fun TaskStrip(task: LiveTask, onOpen: () -> Unit) {
    val elapsed = rememberElapsed(task.startedAt, task.active)
    val waiting = task.phase == TaskPhase.WAITING_FOR_APPROVAL
    Surface(color = Sw.Sidebar, contentColor = Sw.Text, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 12.dp).heightIn(min = 36.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp), tint = if (waiting) Sw.Warning else Sw.Accent)
            Text(
                "Assistant · ${taskSummary(task, elapsed)}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = if (waiting) Sw.Warning else Sw.TextDim,
            )
            TextButton(onClick = onOpen) { Text(if (waiting) "Review" else "Open chat") }
        }
    }
}

/**
 * Where the strip's **Open chat** goes (#93). Pure, so the rules are tested without the UI:
 * on the chat home with the browser showing, hide the browser; on a screen with a companion chat, open it (except the
 * library on phones and medium widths, where the chat home is the one way to the chat, as for the sparkle, #90);
 * anywhere else, go back to the chat home.
 */
internal enum class StripTarget { HIDE_BROWSER, COMPANION, HOME }

internal fun stripTarget(onChatHome: Boolean, companionScreen: Boolean, libraryOnNarrow: Boolean): StripTarget = when {
    onChatHome -> StripTarget.HIDE_BROWSER
    companionScreen && !libraryOnNarrow -> StripTarget.COMPANION
    else -> StripTarget.HOME
}
