package app.stillwater.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.agent.ChatSession
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ui.appContainer
import app.stillwater.ui.theme.Sw

private data class WorkspaceApproval(val session: ChatSession, val request: PendingApproval)

/** The sheet and chat card read the same request. Only its originating session can resolve it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceApprovals(visible: Boolean, onOpenChat: (String) -> Unit) {
    val container = appContainer()
    val tasks by container.assistantStatus.tasks.collectAsStateWithLifecycle()
    var reviewing by rememberSaveable { mutableStateOf<String?>(null) }
    var dismissed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val pending = mutableListOf<WorkspaceApproval>()
    for (task in tasks.values.sortedBy { it.startedAt }) {
        if (task.phase != TaskPhase.WAITING_FOR_APPROVAL) continue
        key(task.chatId) {
            val session = container.chatSessions[task.chatId]
            if (session != null) {
                val request by session.pendingApproval.collectAsStateWithLifecycle()
                request?.let { pending.add(WorkspaceApproval(session, it)) }
            }
        }
    }
    val ids = pending.map { it.request.requestId }
    LaunchedEffect(visible, ids, reviewing, dismissed) {
        if (visible && reviewing !in ids) {
            reviewing = ids.firstOrNull { it !in dismissed }
        }
    }
    if (!visible || pending.isEmpty()) return
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = Sw.Sidebar,
        border = BorderStroke(1.dp, Sw.Warning),
    ) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (pending.size == 1) "1 approval waiting" else "${pending.size} approvals waiting",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = { reviewing = ids.first() }) { Text("Review") }
        }
    }

    val current = pending.firstOrNull { it.request.requestId == reviewing } ?: return
    val chatFlow = remember(container) { container.db.ai().observeChats() }
    val chats by chatFlow.collectAsStateWithLifecycle(emptyList())
    val title = chats.firstOrNull { it.id == current.session.chatId }?.title
    val dismiss = {
        dismissed = dismissed.filter { it in ids } + current.request.requestId
        reviewing = null
    }
    key(current.request.requestId) {
        ModalBottomSheet(
            onDismissRequest = dismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Sw.Sidebar, contentColor = Sw.Text,
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp)) {
                title?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                if (pending.size > 1) {
                    Text("Approval ${pending.indexOf(current) + 1} of ${pending.size}", color = Sw.TextDim)
                }
                ApprovalCard(current.request, decisionDelayMs = 400) { decision ->
                    current.session.resolve(current.request, decision)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = dismiss) { Text("Later") }
                    TextButton(onClick = { dismiss(); onOpenChat(current.session.chatId) }) { Text("Open chat") }
                }
            }
        }
    }
}
