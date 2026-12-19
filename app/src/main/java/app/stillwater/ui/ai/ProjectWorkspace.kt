package app.stillwater.ui.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.agent.ChatSession
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ui.appContainer
import app.stillwater.ui.sandbox.SandboxFolderScreen
import app.stillwater.ui.settings.SandboxSettingsDialog
import app.stillwater.ui.settings.SandboxSettingsDialog
import app.stillwater.ui.theme.Sw

internal data class ProjectNavigation(
    val openText: (sandboxId: String, path: String) -> Unit,
    val openActivity: (sandboxId: String) -> Unit,
    val showMessage: (String) -> Unit,
)

@Composable
internal fun ProjectModeToggle(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Chat", color = if (checked) Sw.TextDim else Sw.Text, style = MaterialTheme.typography.labelLarge)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "Project mode" },
        )
        Text("Project", color = if (checked) Sw.Text else Sw.TextDim, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun ProjectWorkspace(
    chat: AiChatEntity,
    session: ChatSession,
    sandbox: SandboxEntity?,
    connection: AiConnectionEntity?,
    navigation: ProjectNavigation,
    modifier: Modifier,
    onOpenChat: (String) -> Unit,
) {
    val task by session.task.collectAsStateWithLifecycle()
    val busy by session.busy.collectAsStateWithLifecycle()
    val approval by session.pendingApproval.collectAsStateWithLifecycle()
    val receipt by session.approvalReceipt.collectAsStateWithLifecycle()
    val voiceCalls = appContainer().voiceCalls
    val call by voiceCalls.active.collectAsStateWithLifecycle()
    var path by rememberSaveable(chat.id, sandbox?.id) { mutableStateOf("") }
    var showSandboxSettings by rememberSaveable(chat.id, sandbox?.id) { mutableStateOf(false) }
    val upFolder = { path = path.substringBeforeLast('/', "") }
    BackHandler(enabled = path.isNotEmpty(), onBack = upFolder)

    Column(modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(chat.title, style = MaterialTheme.typography.titleMedium)
        if (sandbox != null) {
            Text(
                listOfNotNull(sandbox.name, connection?.name).joinToString(" · "),
                color = Sw.TextDim, style = MaterialTheme.typography.bodySmall,
            )
            FlowRow {
                TextButton(onClick = { showSandboxSettings = true }) { Text("Sandbox settings") }
                TextButton(onClick = { navigation.openActivity(sandbox.id) }) { Text("Activity") }
            }
        }
        call?.let { active ->
            val phase by active.conversation.phase.collectAsStateWithLifecycle()
            VoiceCallStrip(
                phase, active.startedAt,
                onOpen = if (active.chatId != chat.id) { { onOpenChat(active.chatId) } } else null,
                onEnd = voiceCalls::end,
            )
        }
        task?.takeIf { it.showsCard() }?.let {
            LiveTaskCard(
                it, TaskDensity.COMPACT,
                onRetry = if (!busy && session.canRetry) { { session.retry() } } else null,
                onDismiss = session::dismissTask,
                onTogglePause = session::togglePause,
            )
        }
        val pending = approval
        if (pending != null) {
            ApprovalCard(pending) { session.resolve(pending, it) }
        } else {
            receipt?.let { ApprovalReceiptCard(it) }
        }
        if (sandbox == null && chat.sandboxId != null) {
            Text("This chat’s sandbox is unavailable.", color = Sw.TextDim)
        }
        if (sandbox != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(path.ifEmpty { "Sandbox files" }, style = MaterialTheme.typography.titleSmall)
                if (path.isNotEmpty()) TextButton(onClick = upFolder) { Text("Up one folder") }
            }
            SandboxFolderScreen(
                sandboxId = sandbox.id,
                path = path,
                onBack = upFolder,
                onOpenFolder = { path = it },
                onOpenText = { navigation.openText(sandbox.id, it) },
                onMessage = navigation.showMessage,
                showHeader = false,
                refreshKey = task?.steps,
            )
            if (showSandboxSettings) SandboxSettingsDialog(sandbox.id) { showSandboxSettings = false }
        }
    }
}
